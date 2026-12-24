package com.advancedvirtualspace

import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.dao.RecoveryDao
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.CompatLevel
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import javax.inject.Inject

/**
 * End-to-end instrumented proof that the container virtualization engine
 * REALLY executes apps — not just moves files around.
 *
 * The probe app (`:probeapp`, bundled as the "probe.apk" androidTest asset
 * by the `copyProbeApk` gradle task) is imported through the real
 * [AppImporter], installed into a real instance by the real
 * [InstanceManager] + ContainerEngine, and launched through the full stub
 * activity pipeline. When the probe's activity executes, it writes a marker
 * file into ITS OWN filesDir — which the container engine redirected into
 * `files/instances/<uuid>/data/files`. Every assertion in this suite reads
 * the marker from the instance storage tree, so a green test run means the
 * probe APK was really loaded, its activity really ran, its resources were
 * resolved from its own APK, and its data directory was really redirected.
 *
 * Robustness rules for slow TCG emulators: every wait is a bounded poll
 * (500 ms interval, generous timeout), never a fixed sleep, and every
 * assertion carries the actual observed values in its message.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ContainerEngineE2eTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var appImporter: AppImporter
    @Inject lateinit var instanceManager: InstanceManager
    @Inject lateinit var storage: InstanceStorage
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var instanceDao: InstanceDao
    @Inject lateinit var recoveryDao: RecoveryDao

    /** Instances created by the running test; cleaned up best-effort in [tearDown]. */
    private val createdUuids = mutableListOf<String>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @After
    fun tearDown() {
        // Best-effort cleanup ONLY of instances this very test created.
        // (RestartPersistenceTest deliberately has NO such cleanup.)
        val snapshot = createdUuids.toList()
        if (snapshot.isEmpty()) return
        runBlocking {
            for (uuid in snapshot) {
                runCatching { instanceManager.deleteInstance(uuid) }
                runCatching { instanceManager.purgeInstance(uuid) }
                runCatching { instanceDao.deleteInstanceById(uuid) }
                runCatching { storage.deleteInstanceTree(uuid) }
            }
        }
    }

    // ------------------------------------------------------------------
    // 1. Import / parse / analyze honesty
    // ------------------------------------------------------------------

    @Test
    fun probeApk_imports_parses_and_analyzes() = runBlocking {
        val app = importProbe()

        assertEquals(
            "imported package name mismatch",
            "com.advancedvirtualspace.probe",
            app.packageName
        )
        assertTrue(
            "imported AppEntity has no metadata JSON (createInstance would refuse it)",
            !app.metadata.isNullOrBlank()
        )
        val launchers = parseJsonArray(app.launcherActivities)
        assertTrue(
            "probe launcher activity not reported by ApkInspector; found: $launchers",
            launchers.contains(PROBE_ACTIVITY)
        )

        // The container backend must resolve as available on this device.
        val container = instanceManager.capabilities()
            .firstOrNull { it.backendId == BackendIds.CONTAINER }
            ?: throw AssertionError(
                "container backend (BackendIds.CONTAINER) missing from capabilities()"
            )
        assertTrue(
            "container backend reported unavailable: ${container.availabilityNote}",
            container.available
        )

        // The DI graph must serve a live SettingsRepository.
        val preferred = settings.current().preferredBackend
        assertTrue(
            "preferredBackend must be a known backend id, was: $preferred",
            preferred == BackendIds.CONTAINER || preferred == BackendIds.ROOT_MULTIUSER
        )

        val report = instanceManager.compatReportForApp(app.id).getOrElse {
            throw AssertionError("compatReportForApp failed for app ${app.id}: ${it.message}")
        }
        assertTrue(
            "probe app compat overall=${report.overall} (must not be UNSUPPORTED); " +
                "summary: ${report.summary}",
            report.overall != CompatLevel.UNSUPPORTED
        )
    }

    // ------------------------------------------------------------------
    // 2. THE critical marker test: the engine really executes the app
    // ------------------------------------------------------------------

    @Test
    fun containerEngine_reallyExecutesApp() = runBlocking {
        val uuid = createLaunchedInstance("e2e-exec")

        val marker = markerFile(uuid, "e2e-exec")
        assertTrue(
            "engine reported a successful launch but the marker file never " +
                "appeared at ${marker.absolutePath} — the probe did not really execute",
            marker.isFile
        )
        val lines = parseMarker(marker.readText())

        assertEquals(
            "probe package identity inside the container",
            "com.advancedvirtualspace.probe",
            lines["package"]
        )
        assertEquals(
            "probe label must resolve from the probe APK's own resources",
            "AVS Engine Probe",
            lines["label"]
        )
        assertEquals(
            "probe identity token must resolve from the probe APK's own resources",
            "probe-resource-ok",
            lines["identity"]
        )
        val filesDir = lines["filesDir"]
        assertTrue(
            "probe filesDir must be redirected into the instance tree, was: $filesDir",
            filesDir != null && filesDir.endsWith("instances/$uuid/data/files")
        )
    }

    // ------------------------------------------------------------------
    // 3. Data persists across launches of the same instance
    // ------------------------------------------------------------------

    @Test
    fun dataPersistsAcrossLaunches() = runBlocking {
        val uuid = createLaunchedInstance("persist")

        val marker = markerFile(uuid, "persist")
        val counter = counterFile(uuid, "persist")
        assertTrue(
            "counter missing after first launch: ${counter.absolutePath}",
            counter.isFile
        )
        assertEquals("counter after first launch", "1", counter.readText().trim())

        // The identity lines are stable across launches (startedAtMs/uptimeMs
        // legitimately change per launch, so they are excluded).
        val stableBefore = stableLines(marker)

        launchProbe(uuid, "persist")

        assertEquals(
            "counter must increment to 2 when the same instance is relaunched; " +
                "content was '${counter.readText().trim()}'",
            "2",
            counter.readText().trim()
        )
        assertTrue("marker vanished after relaunch: ${marker.absolutePath}", marker.isFile)
        val stableAfter = stableLines(marker)
        assertEquals(
            "identity lines of the marker changed between launches " +
                "(before=$stableBefore, after=$stableAfter)",
            stableBefore,
            stableAfter
        )
    }

    // ------------------------------------------------------------------
    // 4. Two clones of the same app are isolated
    // ------------------------------------------------------------------

    @Test
    fun instanceIsolation_twoClones() = runBlocking {
        val uuidA = createLaunchedInstance("iso-a")
        val markerA = markerFile(uuidA, "iso-a")
        val contentA = markerA.readText()

        val uuidB = createLaunchedInstance("iso-b")
        val markerB = markerFile(uuidB, "iso-b")

        assertTrue("marker of clone A missing: ${markerA.absolutePath}", markerA.isFile)
        assertTrue("marker of clone B missing: ${markerB.absolutePath}", markerB.isFile)

        assertFalse(
            "marker-a leaked into clone B's data dir: ${markerFile(uuidB, "iso-a").absolutePath}",
            markerFile(uuidB, "iso-a").isFile
        )
        assertFalse(
            "marker-b leaked into clone A's data dir: ${markerFile(uuidA, "iso-b").absolutePath}",
            markerFile(uuidA, "iso-b").isFile
        )

        val filesDirA = parseMarker(contentA)["filesDir"]
        val filesDirB = parseMarker(markerB.readText())["filesDir"]
        assertTrue("clone A's marker has no filesDir line", filesDirA != null)
        assertTrue(
            "clones must not share a data dir: A=$filesDirA B=$filesDirB",
            filesDirA != filesDirB
        )

        assertEquals(
            "clone A's marker was modified while clone B ran",
            contentA,
            markerA.readText()
        )
    }

    // ------------------------------------------------------------------
    // 5. Backup → delete data → restore round trip (original + new uuid)
    // ------------------------------------------------------------------

    @Test
    fun backupAndRestore_roundTrip() = runBlocking {
        val uuid = createLaunchedInstance("backup-src")
        val marker = markerFile(uuid, "backup-src")
        val original = marker.readText()

        val handle = instanceManager.backupInstance(uuid, BackupKind.MANUAL).getOrElse {
            throw AssertionError("backupInstance failed: ${it.message}")
        }
        assertTrue("backup handle is not verified: $handle", handle.verified)
        assertTrue("backup handle has no entity id: $handle", handle.entityId > 0)

        // Destroy the marker on disk, then restore over the original instance.
        assertTrue("marker vanished before the restore step", marker.delete())
        instanceManager.restoreBackup(handle.entityId, newUuid = null).getOrThrow()
        assertTrue("marker not restored into the original instance", marker.isFile)
        assertEquals("restored marker content differs", original, marker.readText())

        // Restore into a NEW uuid: an independent second instance tree.
        val newUuid = UUID.randomUUID().toString()
        createdUuids.add(newUuid)
        val restored = instanceManager.restoreBackup(handle.entityId, newUuid = newUuid).getOrThrow()
        assertEquals("restore handle reports the wrong uuid", newUuid, restored.uuid)
        val markerInClone = markerFile(newUuid, "backup-src")
        assertTrue(
            "restored clone tree misses the marker: ${markerInClone.absolutePath}",
            markerInClone.isFile
        )
        assertEquals("restored clone marker content differs", original, markerInClone.readText())
        assertTrue("restored clone has no instance tree", storage.exists(newUuid))
    }

    // ------------------------------------------------------------------
    // 6. Crash recovery preserves data (torn journal + lying RUNNING state)
    // ------------------------------------------------------------------

    @Test
    fun crashRecovery_preservesData() = runBlocking {
        val uuid = createLaunchedInstance("recovery-crash")
        val marker = markerFile(uuid, "recovery-crash")
        val original = marker.readText()

        // Simulate an interrupted upgrade: a journal whose steps were all
        // recorded durably but whose commit() never happened (the process
        // died between the last stepDone and the atomic commit rename).
        // NOTE: with an INCOMPLETE step list the recovery engine keeps the
        // journal on disk on purpose (usable tree, manual repair advised),
        // which would leave verifyIntegrity() reporting a torn-journal
        // problem forever. All-steps-done-but-uncommitted is the variant
        // recovery legitimately resolves as ROLLED_FORWARD + journal
        // cleanup, so the test uses that.
        val journal = storage.journalFor(uuid, "upgrade")
        journal.begin(listOf("replace-apk", "verify"))
        journal.stepDone("replace-apk")
        journal.stepDone("verify")
        // no commit() — this is the torn transaction

        // The DB row lies about liveness exactly like a hard-killed process.
        val row = instanceDao.getInstanceById(uuid)
            ?: throw AssertionError("instance row missing before recovery")
        instanceDao.updateInstance(row.copy(state = InstanceState.RUNNING))

        instanceManager.startupRecovery()

        assertTrue("marker file was destroyed by recovery", marker.isFile)
        assertEquals("marker content changed during recovery", original, marker.readText())
        assertTrue("instance tree vanished after recovery: ${storage.instanceDir(uuid)}", storage.exists(uuid))

        val after = instanceDao.getInstanceById(uuid)
            ?: throw AssertionError("DB row vanished after recovery")
        assertTrue(
            "state should be resynced away from RUNNING, was: ${after.state}",
            after.state != InstanceState.RUNNING
        )

        val records = recoveryDao.recordsForInstanceOnce(uuid)
        assertTrue("no RecoveryRecordEntity rows for $uuid", records.isNotEmpty())

        val integrity = storage.verifyIntegrity(uuid)
        assertTrue(
            "integrity problems after recovery: ${integrity.problems}",
            integrity.healthy
        )
    }

    // ------------------------------------------------------------------
    // 7. Delete → trash → restore → purge
    // ------------------------------------------------------------------

    @Test
    fun delete_purgeAndTrash() = runBlocking {
        val uuid = createLaunchedInstance("trash")
        val marker = markerFile(uuid, "trash")
        val content = marker.readText()

        instanceManager.deleteInstance(uuid).getOrElse {
            throw AssertionError("deleteInstance failed: ${it.message}")
        }
        assertFalse("instance tree still live after delete", storage.exists(uuid))
        assertTrue(
            "uuid not in trash after delete; trash=${storage.listTrashed()}",
            storage.listTrashed().contains(uuid)
        )

        val restored = instanceManager.restoreTrashedInstance(uuid).getOrElse {
            throw AssertionError("restoreTrashedInstance failed: ${it.message}")
        }
        assertEquals("restored uuid mismatch", uuid, restored.instanceId)
        assertTrue("restored tree missing", storage.exists(uuid))
        assertTrue("marker not back after trash restore", marker.isFile)
        assertEquals("marker content changed across the trash round trip", content, marker.readText())

        // Purge is only legal for TRASHED data (purgeFromTrash refuses live
        // trees), so trash it again before the final purge.
        instanceManager.deleteInstance(uuid).getOrThrow()
        assertTrue("uuid not re-trashed; trash=${storage.listTrashed()}", storage.listTrashed().contains(uuid))
        instanceManager.purgeInstance(uuid).getOrElse {
            throw AssertionError("purgeInstance failed: ${it.message}")
        }
        assertFalse("uuid still in trash after purge", storage.listTrashed().contains(uuid))
        assertFalse("live tree reappeared after purge", storage.exists(uuid))
    }

    // ------------------------------------------------------------------
    // 8. Import is honest about non-APK input
    // ------------------------------------------------------------------

    @Test
    fun unsupportedApp_isHonest() = runBlocking {
        // The instrumentation package's data dir is not reliably created on
        // all images — use the TARGET app's cache dir (guaranteed: the app
        // is running under test).
        val bogus = File(
            InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
            "bogus-${System.currentTimeMillis()}.apk"
        )
        val rng = java.util.Random(0xC0FFEE)
        val bytes = ByteArray(8192)
        rng.nextBytes(bytes)
        bogus.writeBytes(bytes)

        val result = appImporter.importApk(Uri.fromFile(bogus))
        assertTrue(
            "importApk must fail for a non-APK file; it returned " +
                "${result.getOrNull()?.packageName}",
            result.isFailure
        )
        val error = result.exceptionOrNull()
        assertTrue(
            "import failure must carry a reason, was: $error",
            error != null && !error.message.isNullOrBlank()
        )
    }

    // ------------------------------------------------------------------
    // 9. Dashboard / instance state reflects engine reality
    // ------------------------------------------------------------------

    @Test
    fun dashboard_and_state_reflectEngines() = runBlocking {
        val uuid = createLaunchedInstance("dash")

        instanceManager.refreshRunningStates()
        val observed = instanceDao.getInstanceById(uuid)
            ?: throw AssertionError("instance row missing for $uuid")
        assertTrue(
            "state must be RUNNING or STOPPED right after refresh, was ${observed.state}",
            observed.state == InstanceState.RUNNING || observed.state == InstanceState.STOPPED
        )

        // The probe activity finishes immediately; the refresh must converge
        // to the engine's truth (STOPPED) within a bounded poll.
        val converged = waitUntil(timeoutMs = 30_000, what = "state STOPPED for $uuid") {
            instanceManager.refreshRunningStates()
            instanceDao.getInstanceById(uuid)?.state == InstanceState.STOPPED
        }
        assertTrue(
            "instance state did not converge to STOPPED; row=" +
                "${instanceDao.getInstanceById(uuid)}",
            converged
        )

        val row = instanceManager.instancesFlow().first()
            .firstOrNull { it.instanceId == uuid }
            ?: throw AssertionError("instance $uuid missing from instancesFlow()")
        assertEquals(
            "instancesFlow state disagrees with engine reality",
            InstanceState.STOPPED,
            row.state
        )
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Bounded poll: 500 ms interval, generous timeout, final check after timeout. */
    private suspend fun waitUntil(
        timeoutMs: Long = 60_000L,
        what: String,
        cond: suspend () -> Boolean
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            delay(500)
        }
        return cond()
    }

    /** Copies the androidTest asset "probe.apk" into a cache file and returns it. */
    private fun copyProbeApk(): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Target context cache: the test package's own data dir is not
        // reliably created on all images (mkdirs failed too — ENOENT).
        val dest = File(instrumentation.targetContext.cacheDir, "probe.apk")
        dest.parentFile?.mkdirs()
        instrumentation.context.assets.open(PROBE_ASSET).use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        assertTrue(
            "copied probe.apk is empty — is the copyProbeApk gradle task wired " +
                "into merge*AndroidTestAssets?",
            dest.length() > 0
        )
        return dest
    }

    /** Imports the probe APK through the real importer; import failure is a bug. */
    private suspend fun importProbe(): AppEntity =
        appImporter.importApk(Uri.fromFile(copyProbeApk())).getOrElse {
            throw AssertionError("probe.apk import failed — the importer is broken: ${it.message}")
        }

    /** Creates a container instance of the probe app and launches it with [tag]. */
    private suspend fun createLaunchedInstance(tag: String): String {
        val app = importProbe()
        val entity = instanceManager
            .createInstance(app.id, "E2E $tag", BackendIds.CONTAINER)
            .getOrElse {
                throw AssertionError("createInstance('E2E $tag') failed: ${it.message}")
            }
        val uuid = entity.instanceId
        createdUuids.add(uuid)
        launchProbe(uuid, tag)
        return uuid
    }

    /**
     * Launches the probe of an existing instance and proves execution:
     * launch success alone is not trusted — the marker file must appear.
     * Also waits (bounded) until the probe activity really finished,
     * because the engine refuses a second live clone of the same package.
     */
    private suspend fun launchProbe(uuid: String, tag: String) {
        val extras = Bundle().apply { putString(EXTRA_TAG, tag) }
        instanceManager.launchInstance(uuid, extras).getOrElse {
            throw AssertionError("launchInstance($uuid, tag='$tag') failed: ${it.message}")
        }
        val marker = markerFile(uuid, tag)
        assertTrue(
            "engine claimed launch success but the marker for '$tag' never appeared " +
                "under ${marker.parentFile}",
            waitUntil(what = "marker for '$tag'") { marker.isFile }
        )
        val settled = waitUntil(timeoutMs = 20_000, what = "probe of $uuid finished") {
            !instanceManager.isInstanceRunning(uuid)
        }
        if (!settled) {
            // Still live after the bounded wait: stop it gracefully so the
            // next launch of this package is not refused.
            instanceManager.stopInstance(uuid, force = false).getOrThrow()
        }
    }

    /** The probe's redirected filesDir inside the instance tree. */
    private fun probeFilesDir(uuid: String): File = File(storage.dataDir(uuid), "files")

    private fun markerFile(uuid: String, tag: String): File =
        File(probeFilesDir(uuid), "marker-$tag.txt")

    private fun counterFile(uuid: String, tag: String): File =
        File(probeFilesDir(uuid), "counter-$tag.txt")

    private fun parseMarker(content: String): Map<String, String> =
        content.lineSequence()
            .filter { it.contains('=') }
            .associate { line ->
                val idx = line.indexOf('=')
                line.substring(0, idx) to line.substring(idx + 1)
            }

    /** Marker lines that must NOT change between launches of one instance. */
    private fun stableLines(marker: File): Map<String, String> =
        parseMarker(marker.readText()).filterKeys { it in STABLE_KEYS }

    private fun parseJsonArray(json: String): List<String> {
        val array = JSONArray(json)
        return List(array.length()) { array.getString(it) }
    }

    companion object {
        private const val PROBE_ASSET = "probe.apk"
        /** ProbeActivity.EXTRA_TAG — the probeapp module is NOT on the androidTest classpath. */
        private const val EXTRA_TAG = "com.advancedvirtualspace.probe.extra.TAG"
        private const val PROBE_ACTIVITY = "com.advancedvirtualspace.probe.ProbeActivity"
        private val STABLE_KEYS = setOf("tag", "package", "label", "identity", "filesDir")
    }
}
