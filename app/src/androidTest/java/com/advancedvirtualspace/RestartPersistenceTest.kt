package com.advancedvirtualspace

import android.net.Uri
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.virtualization.model.BackendIds
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.inject.Inject

/**
 * Two-phase process-restart persistence proof.
 *
 * The CI instrumented job runs the two phases in SEPARATE `am instrument`
 * invocations with `adb shell am force-stop com.advancedvirtualspace` in
 * between, so phase two really executes in a fresh process after a hard
 * kill. The hand-off contract between the phases is a small JSON state file
 * in the target app's filesDir ("restart-e2e-state.json").
 *
 * The suite must ALSO pass when run as a whole in ONE process (plain
 * `connectedDebugAndroidTest`): if phase two happens to run before phase one
 * in such a run, it cleanly skips via [Assume] — the ONLY permitted assume
 * in this code base. If phase one runs first (single process), phase two
 * simply verifies without a real restart, which is still a valid
 * persistence check.
 *
 * NOTE: there is deliberately NO @After in this class. Phase one's
 * instance, its data and the state file must survive into phase two.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class RestartPersistenceTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Inject lateinit var appImporter: AppImporter
    @Inject lateinit var instanceManager: InstanceManager
    @Inject lateinit var storage: InstanceStorage
    @Inject lateinit var instanceDao: InstanceDao

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    // ------------------------------------------------------------------
    // Phase 1: create state, launch, persist the hand-off file
    // ------------------------------------------------------------------

    @Test
    fun phaseOne_writeState() = runBlocking {
        // A previous failed run may have left a stale state file behind;
        // phase one is authoritative and overwrites it.
        stateFile().delete()

        val uuid = createLaunchedInstance(TAG)
        val marker = markerFile(uuid, TAG)
        assertTrue(
            "marker missing after launch: ${marker.absolutePath}",
            marker.isFile
        )
        val content = marker.readText()

        val state = JSONObject()
            .put("uuid", uuid)
            .put("tag", TAG)
            .put("markerPath", marker.absolutePath)
            .put("markerContent", content)
        stateFile().writeText(state.toString())
        assertTrue(
            "state file not written: ${stateFile().absolutePath}",
            stateFile().isFile && stateFile().length() > 0
        )
        // Deliberately leave the instance, its data and the state file in
        // place — phase two (possibly in another process) consumes them.
    }

    // ------------------------------------------------------------------
    // Phase 2: after a REAL process restart, verify byte-identical data
    // ------------------------------------------------------------------

    @Test
    fun phaseTwo_verifyAfterRestart() = runBlocking {
        val stateFile = stateFile()
        if (!stateFile.isFile) {
            // Documented phase-skip: in a single-process suite run this phase
            // may execute before phase one. The CI contract runs phase one
            // first (separate instrument invocation + force-stop).
            Assume.assumeTrue(
                "restart state file ${stateFile.absolutePath} missing — " +
                    "phaseOne_writeState has not produced state yet",
                false
            )
            // Assume.assumeTrue(false) throws AssumptionSkippedException —
            // no explicit return is possible or needed in this lambda.
        }

        val state = JSONObject(stateFile.readText())
        val uuid = state.getString("uuid")
        val marker = markerFile(uuid, TAG)
        val expectedContent = state.getString("markerContent")

        assertTrue(
            "instance tree lost across process restart: ${storage.instanceDir(uuid)}",
            storage.exists(uuid)
        )
        assertTrue(
            "marker file lost across process restart: ${marker.absolutePath}",
            marker.isFile
        )
        assertEquals(
            "marker content changed across process restart (byte-for-byte compare)",
            expectedContent,
            marker.readText()
        )
        val row = instanceDao.getInstanceById(uuid)
        assertTrue(
            "DB row for $uuid lost across the restart; the storage tree is " +
                "there but Room has no row",
            row != null
        )
        val integrity = storage.verifyIntegrity(uuid)
        assertTrue(
            "integrity broken after restart: ${integrity.problems}",
            integrity.healthy
        )

        // Phase two owns the destruction of the shared state.
        instanceManager.deleteInstance(uuid).getOrElse {
            throw AssertionError("cleanup deleteInstance failed: ${it.message}")
        }
        instanceManager.purgeInstance(uuid).getOrElse {
            throw AssertionError("cleanup purgeInstance failed: ${it.message}")
        }
        assertTrue("state file not removed after cleanup", stateFile.delete())
    }

    // ------------------------------------------------------------------
    // Helpers (mirror ContainerEngineE2eTest, kept self-contained)
    // ------------------------------------------------------------------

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

    private fun stateFile(): File =
        InstrumentationRegistry.getInstrumentation().targetContext
            .getFileStreamPath(STATE_FILE_NAME)

    private fun copyProbeApk(): File {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val dest = File(instrumentation.context.cacheDir, "probe.apk")
        // getCacheDir() does not guarantee the directory exists.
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

    private suspend fun createLaunchedInstance(tag: String): String {
        val app = appImporter
            .importApk(Uri.fromFile(copyProbeApk()))
            .getOrElse {
                throw AssertionError("probe.apk import failed — the importer is broken: ${it.message}")
            }
        val entity = instanceManager
            .createInstance(app.id, "E2E $tag", BackendIds.CONTAINER)
            .getOrElse {
                throw AssertionError("createInstance('E2E $tag') failed: ${it.message}")
            }
        val uuid = entity.instanceId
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
        // No @After and no cleanup here: the instance must survive.
        return uuid
    }

    private fun markerFile(uuid: String, tag: String): File =
        File(File(storage.dataDir(uuid), "files"), "marker-$tag.txt")

    companion object {
        private const val STATE_FILE_NAME = "restart-e2e-state.json"
        private const val TAG = "restart-persist"
        private const val PROBE_ASSET = "probe.apk"
        /** ProbeActivity.EXTRA_TAG — the probeapp module is NOT on the androidTest classpath. */
        private const val EXTRA_TAG = "com.advancedvirtualspace.probe.extra.TAG"
    }
}
