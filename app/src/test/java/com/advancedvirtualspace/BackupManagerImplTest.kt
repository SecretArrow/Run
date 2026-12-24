package com.advancedvirtualspace

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.backup.BackupManagerImpl
import com.advancedvirtualspace.core.notify.NotificationHelper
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

/**
 * Unit tests for the real [BackupManagerImpl] on top of a real
 * [FileInstanceStorage] (Robolectric per-test files dir) and an in-memory
 * Room database.
 *
 * DataStore note: SettingsRepository is process-singleton per file; the ONLY
 * test that touches DataStore in this class is enforceRetention (it writes and
 * reads within the same test method).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupManagerImplTest {

    private val uuid = "aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee"

    private lateinit var context: Context
    private lateinit var storage: FileInstanceStorage
    private lateinit var db: VirtualSpaceDatabase
    private lateinit var settings: SettingsRepository
    private lateinit var manager: BackupManagerImpl

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        storage = FileInstanceStorage(context)
        db = Room.inMemoryDatabaseBuilder(context, VirtualSpaceDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        settings = SettingsRepository(context)
        manager = BackupManagerImpl(
            context, storage, db.backupDao(), db.instanceDao(), settings,
            NotificationHelper(context)
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun seedInstance() {
        db.instanceDao().insertInstance(
            InstanceEntity(
                instanceId = uuid,
                appId = "com.probe",
                appName = "Probe",
                displayName = "Probe",
                state = InstanceState.STOPPED,
                backendId = "container",
                appVersionName = "1.0",
                appVersionCode = 1L
            )
        )
        storage.createInstanceSkeleton(
            uuid,
            InstanceMeta(
                uuid = uuid,
                packageName = "com.probe",
                displayName = "Probe",
                versionName = "1.0",
                versionCode = 1L,
                backendId = "container",
                abi = "arm64-v8a",
                createdAtMs = 1_700_000_000_000L
            )
        )
        File(storage.apkDir(uuid), "base.apk").writeText("fake-apk-content")
        File(storage.dataDir(uuid), "files/note.txt").writeText("probe-data-v1")
    }

    /** Bounded spin until the wall clock advances (no sleeps, no flakiness). */
    private fun ensureNextMillisecond() {
        val start = System.currentTimeMillis()
        var spins = 0
        while (System.currentTimeMillis() == start && spins < 1_000_000) spins++
    }

    // ------------------------------------------------------------------
    // create
    // ------------------------------------------------------------------

    @Test
    fun createBackupProducesVerifiedArchiveAndDbRow() = runTest {
        seedInstance()

        val result = manager.createBackup(uuid, BackupKind.MANUAL)

        assertTrue(result.isSuccess)
        val handle = result.getOrThrow()
        assertTrue(handle.verified)
        // 2 instance files (apk/base.apk + data/files/note.txt) + meta.json + backup.json
        assertEquals(4, handle.entryCount)
        assertTrue(handle.sha256.matches(Regex("[0-9a-f]{64}")))

        val archive = File(handle.path)
        assertTrue(archive.isFile)
        assertTrue(archive.toPath().startsWith(storage.backupsRoot.toPath()))
        assertTrue(archive.name.startsWith(uuid))
        assertTrue(archive.name.endsWith(".avsbackup"))

        val row = db.backupDao().getBackupById(handle.entityId)
        assertNotNull(row)
        assertEquals(handle.sha256, row!!.sha256)
        assertTrue(row.verified)
        assertTrue(row.integrityCheckPassed)
        assertEquals(archive.length(), row.size)
    }

    @Test
    fun createBackupFailsForUnknownInstance() = runTest {
        seedInstance()
        val result = manager.createBackup("12345678-1234-5678-1234-567812345678", BackupKind.MANUAL)
        assertTrue(result.isFailure)
    }

    // ------------------------------------------------------------------
    // verify
    // ------------------------------------------------------------------

    @Test
    fun verifyBackupFailsAndUnverifiesRowAfterArchiveCorruption() = runTest {
        seedInstance()
        val handle = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()

        // corrupt the archive on disk (append garbage -> SHA-256 mismatch)
        FileOutputStream(File(handle.path), true).use { it.write("GARBAGE".toByteArray()) }

        val verify = manager.verifyBackup(handle.entityId)
        assertTrue(verify.isFailure)

        val row = db.backupDao().getBackupById(handle.entityId)!!
        assertFalse(row.verified)
        assertFalse(row.integrityCheckPassed)
    }

    @Test
    fun verifyBackupSucceedsOnIntactArchive() = runTest {
        seedInstance()
        val handle = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()
        val verify = manager.verifyBackup(handle.entityId)
        assertTrue(verify.isSuccess)
        assertTrue(verify.getOrThrow().verified)
    }

    // ------------------------------------------------------------------
    // restore
    // ------------------------------------------------------------------

    @Test
    fun restoreBackupToNewUuidCreatesTreeAndDbRow() = runTest {
        seedInstance()
        val handle = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()
        val target = "11111111-2222-3333-4444-555555555555"

        val restore = manager.restoreBackup(handle.entityId, target)

        assertTrue(restore.isSuccess)
        val rh = restore.getOrThrow()
        assertEquals(target, rh.uuid)
        assertTrue(rh.dataPreserved)
        assertEquals(4, rh.filesRestored) // meta.json + base.apk + note.txt + backup.json

        assertEquals("fake-apk-content", File(storage.apkDir(target), "base.apk").readText())
        assertEquals("probe-data-v1", File(storage.dataDir(target), "files/note.txt").readText())
        assertEquals(target, storage.readInstanceMeta(target)?.uuid)

        val row = db.instanceDao().getInstanceById(target)
        assertNotNull(row)
        assertEquals(InstanceState.IDLE, row!!.state)
        assertEquals("Probe (restored)", row.displayName)

        // the source instance is untouched
        assertTrue(storage.exists(uuid))
        assertEquals("probe-data-v1", File(storage.dataDir(uuid), "files/note.txt").readText())
    }

    @Test
    fun restoreOverOriginalReplacesTreeWithBackupContentAndStopsRow() = runTest {
        seedInstance()
        val handle = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()

        // data drifts after the backup, and the instance is marked RUNNING
        File(storage.dataDir(uuid), "files/note.txt").writeText("probe-data-v2")
        val running = db.instanceDao().getInstanceById(uuid)!!.copy(state = InstanceState.RUNNING)
        db.instanceDao().updateInstance(running)

        val restore = manager.restoreBackup(handle.entityId, null)

        assertTrue(restore.isSuccess)
        val rh = restore.getOrThrow()
        assertEquals(uuid, rh.uuid)
        assertTrue(rh.dataPreserved)
        // a RUNNING instance gets the "data replaced while possibly in use" warning
        assertTrue(rh.warnings.any { it.contains("possibly in use") })

        // the live tree is back to the backed-up content
        assertEquals("probe-data-v1", File(storage.dataDir(uuid), "files/note.txt").readText())
        val after = db.instanceDao().getInstanceById(uuid)!!
        assertEquals(InstanceState.STOPPED, after.state)
        assertEquals("OK", after.healthState)

        // the moved-aside copy is cleaned up only after the successful swap
        val leftovers = storage.stagingRoot.listFiles()
            ?.filter { it.name.startsWith("restore-") }
            .orEmpty()
        assertTrue(leftovers.isEmpty())
    }

    // ------------------------------------------------------------------
    // retention / delete
    // ------------------------------------------------------------------

    @Test
    fun enforceRetentionKeepsOnlyNewestBackupPerInstance() = runTest {
        seedInstance()
        settings.setBackupRetentionCount(1) // only this test touches DataStore

        val first = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()
        ensureNextMillisecond() // distinct createdAt timestamps -> deterministic order
        val second = manager.createBackup(uuid, BackupKind.SCHEDULED).getOrThrow()

        manager.enforceRetention()

        assertEquals(1, db.backupDao().getBackupCountByInstanceId(uuid))
        assertNull(db.backupDao().getBackupById(first.entityId))
        assertNotNull(db.backupDao().getBackupById(second.entityId))
        assertFalse(File(first.path).exists())
        assertTrue(File(second.path).exists())
    }

    @Test
    fun deleteBackupRemovesRowAndFile() = runTest {
        seedInstance()
        val handle = manager.createBackup(uuid, BackupKind.MANUAL).getOrThrow()
        assertTrue(File(handle.path).isFile)

        val delete = manager.deleteBackup(handle.entityId)

        assertTrue(delete.isSuccess)
        assertNull(db.backupDao().getBackupById(handle.entityId))
        assertFalse(File(handle.path).exists())
    }
}
