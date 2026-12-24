package com.advancedvirtualspace

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.advancedvirtualspace.core.backup.BackupManagerImpl
import com.advancedvirtualspace.core.notify.NotificationHelper
import com.advancedvirtualspace.core.recovery.RecoveryAction
import com.advancedvirtualspace.core.recovery.RecoveryEngineImpl
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.storage.FileInstanceStorage
import com.advancedvirtualspace.core.storage.InstanceMeta
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.database.VirtualSpaceDatabase
import com.advancedvirtualspace.data.entity.InstanceEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Unit tests for the real [RecoveryEngineImpl] on top of a real
 * [FileInstanceStorage] (Robolectric per-test files dir) and an in-memory
 * Room database.
 *
 * Behaviors asserted (per implementation):
 *  - a torn 'install' journal with no DB row and no base.apk means the
 *    operation never finished -> the partial tree is MOVED aside into
 *    staging/orphan-<uuid> (never deleted, never left in instances/);
 *  - a torn 'install' journal WITH a DB row rolls forward and the journals
 *    are cleaned (cleanup runs only when every torn op rolled forward);
 *  - DB rows in transient states (RUNNING, ...) are reset to STOPPED with
 *    data untouched;
 *  - recoverInstance on a healthy instance reports NONE and deletes nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RecoveryEngineImplTest {

    private val uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private lateinit var context: Context
    private lateinit var storage: FileInstanceStorage
    private lateinit var db: VirtualSpaceDatabase
    private lateinit var engine: RecoveryEngineImpl

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        storage = FileInstanceStorage(context)
        db = Room.inMemoryDatabaseBuilder(context, VirtualSpaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val backupManager = BackupManagerImpl(
            context, storage, db.backupDao(), db.instanceDao(),
            SettingsRepository(context), NotificationHelper(context)
        )
        engine = RecoveryEngineImpl(
            context, storage, db.instanceDao(), db.recoveryDao(),
            db.backupDao(), backupManager
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun metaFor(u: String) = InstanceMeta(
        uuid = u,
        packageName = "com.probe",
        displayName = "Probe",
        versionName = "1.0",
        versionCode = 1L,
        backendId = "container",
        abi = "arm64-v8a",
        createdAtMs = 1_700_000_000_000L
    )

    private suspend fun insertRow(u: String, state: InstanceState) {
        db.instanceDao().insertInstance(
            InstanceEntity(
                instanceId = u,
                appId = "com.probe",
                appName = "Probe",
                displayName = "Probe",
                state = state,
                backendId = "container"
            )
        )
    }

    /** Skeleton + non-empty base.apk + a data file. */
    private fun makeCompleteTree(u: String) {
        storage.createInstanceSkeleton(u, metaFor(u))
        File(storage.apkDir(u), "base.apk").writeText("fake-apk-content")
        File(storage.dataDir(u), "files/keep.txt").apply {
            parentFile!!.mkdirs(); writeText("keep")
        }
    }

    // ------------------------------------------------------------------
    // Startup recovery
    // ------------------------------------------------------------------

    @Test
    fun tornInstallWithoutDbRowMovesPartialTreeAsideAndRecordsRecovery() = runTest {
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        File(storage.dataDir(uuid), "files/partial.txt").apply {
            parentFile!!.mkdirs(); writeText("partial")
        }
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("skeleton", "install-apk", "verify"))
        journal.stepDone("skeleton")

        assertTrue(engine.isInterrupted(uuid))

        val summary = engine.runStartupRecovery()

        assertTrue(summary.repaired >= 1)
        // the partial tree is gone from instances/...
        assertFalse(storage.instanceDir(uuid).exists())
        // ...and preserved (moved aside, not deleted) in staging/orphan-<uuid>
        val aside = File(storage.stagingRoot, "orphan-$uuid")
        assertTrue(aside.isDirectory)
        assertTrue(File(aside, "meta.json").isFile)
        assertEquals("partial", File(aside, "data/files/partial.txt").readText())
        // a recovery record was written
        assertTrue(db.recoveryDao().count() >= 1)
        assertFalse(engine.isInterrupted(uuid))
    }

    @Test
    fun startupRecoveryResetsRunningRowToStoppedAndPreservesData() = runTest {
        makeCompleteTree(uuid)
        insertRow(uuid, InstanceState.RUNNING)

        val summary = engine.runStartupRecovery()

        val row = db.instanceDao().getInstanceById(uuid)
        assertNotNull(row)
        assertEquals(InstanceState.STOPPED, row!!.state)
        assertEquals("keep", File(storage.dataDir(uuid), "files/keep.txt").readText())
        assertTrue(File(storage.apkDir(uuid), "base.apk").isFile)
        assertTrue(summary.repaired >= 1)
        assertTrue(db.recoveryDao().count() >= 1)
    }

    @Test
    fun tornInstallWithDbRowRollsForwardAndCleansJournals() = runTest {
        makeCompleteTree(uuid)
        insertRow(uuid, InstanceState.IDLE)
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("skeleton", "install-apk", "verify"))
        journal.stepDone("skeleton")
        assertTrue(engine.isInterrupted(uuid))

        engine.runStartupRecovery()

        // rolled forward: the tree is kept in place...
        assertTrue(storage.exists(uuid))
        assertTrue(File(storage.dataDir(uuid), "files/keep.txt").isFile)
        // ...and the torn journals are cleaned (all ops rolled forward)
        assertTrue(storage.readJournals(uuid).isEmpty())
        assertFalse(engine.isInterrupted(uuid))
    }

    // ------------------------------------------------------------------
    // Manual repair
    // ------------------------------------------------------------------

    @Test
    fun recoverInstanceOnHealthyInstanceReportsNoneAndDeletesNothing() = runTest {
        makeCompleteTree(uuid)
        insertRow(uuid, InstanceState.STOPPED)

        val result = engine.recoverInstance(uuid)

        assertEquals(RecoveryAction.NONE, result.action)
        assertTrue(result.dataPreserved)
        assertTrue(result.problems.isEmpty())
        assertTrue(result.detail.contains("no repairs needed"))
        assertTrue(File(storage.dataDir(uuid), "files/keep.txt").isFile)
        assertTrue(File(storage.apkDir(uuid), "base.apk").isFile)
        assertNotNull(db.instanceDao().getInstanceById(uuid))
    }

    @Test
    fun recoverInstanceRebuildsMissingDbRowFromMeta() = runTest {
        makeCompleteTree(uuid) // meta.json present, no DB row

        val result = engine.recoverInstance(uuid)

        assertEquals(RecoveryAction.ROLLED_FORWARD, result.action)
        assertTrue(result.dataPreserved)
        val row = db.instanceDao().getInstanceById(uuid)
        assertNotNull(row)
        assertEquals("com.probe", row!!.appId)
        // files are untouched by the row rebuild
        assertEquals("keep", File(storage.dataDir(uuid), "files/keep.txt").readText())
    }
}
