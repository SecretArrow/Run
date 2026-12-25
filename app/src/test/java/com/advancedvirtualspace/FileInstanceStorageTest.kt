package com.advancedvirtualspace

import androidx.test.core.app.ApplicationProvider
import com.advancedvirtualspace.core.storage.FileInstanceStorage
import com.advancedvirtualspace.core.storage.InstanceMeta
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Unit tests for [FileInstanceStorage]: skeleton/meta round-trip, journal
 * lifecycle and its state-machine guards, integrity verification, duplicate /
 * trash / delete semantics, storage scan and usage, plus PathGuard interplay.
 *
 * Robolectric is required because the implementation uses android.os.StatFs
 * and org.json (JSON journal + meta persistence).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FileInstanceStorageTest {

    private lateinit var storage: FileInstanceStorage

    @Before
    fun setUp() {
        storage = FileInstanceStorage(ApplicationProvider.getApplicationContext())
    }

    private fun metaFor(uuid: String) = InstanceMeta(
        uuid = uuid,
        packageName = "com.probe.app",
        displayName = "Probe",
        versionName = "1.2.3",
        versionCode = 7L,
        backendId = "container",
        abi = "arm64-v8a",
        createdAtMs = 1_700_000_000_000L,
        lastLaunchAtMs = 1_700_000_100_000L,
        launchCount = 3
    )

    private fun assertThrowsIllegalState(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalStateException")
        } catch (expected: IllegalStateException) {
        }
    }

    private fun assertThrowsIllegalArgument(block: () -> Unit) {
        try {
            block()
            fail("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
        }
    }

    // ------------------------------------------------------------------
    // Skeleton / metadata
    // ------------------------------------------------------------------

    @Test
    fun createInstanceSkeletonCreatesDirectoryTreeAndMeta() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        val meta = metaFor(uuid)
        storage.createInstanceSkeleton(uuid, meta)

        assertTrue(storage.instanceDir(uuid).isDirectory)
        assertTrue(storage.apkDir(uuid).isDirectory)
        assertTrue(storage.dataDir(uuid).isDirectory)
        assertTrue(File(storage.dataDir(uuid), "files").isDirectory)
        assertTrue(storage.nativeDir(uuid).isDirectory)
        assertTrue(storage.odexDir(uuid).isDirectory)
        assertTrue(storage.opsDir(uuid).isDirectory)
        assertTrue(File(storage.instanceDir(uuid), "meta.json").isFile)
        assertTrue(storage.exists(uuid))
        assertEquals(listOf(uuid), storage.listInstanceUuids())
    }

    @Test
    fun instanceMetaRoundTripsWithAllFields() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        val meta = metaFor(uuid)
        storage.createInstanceSkeleton(uuid, meta)
        assertEquals(meta, storage.readInstanceMeta(uuid))

        // nulls preserved across the JSON round-trip ("" -> null, NULL -> null)
        val sparse = InstanceMeta(
            uuid = uuid,
            packageName = "com.probe.app",
            displayName = "Probe",
            versionName = null,
            versionCode = null,
            backendId = "root_multiuser",
            abi = "armeabi-v7a",
            createdAtMs = 42L
        )
        storage.writeInstanceMeta(uuid, sparse)
        assertEquals(sparse, storage.readInstanceMeta(uuid))
    }

    @Test
    fun readInstanceMetaReturnsNullWhenMetaMissingOrUnreadable() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        assertNull(storage.readInstanceMeta(uuid))
        storage.instanceDir(uuid).mkdirs()
        assertNull(storage.readInstanceMeta(uuid))
        File(storage.instanceDir(uuid), "meta.json").writeText("not json")
        assertNull(storage.readInstanceMeta(uuid))
        // exists() is presence-based: the tree and the meta.json FILE are
        // there even though the content is unreadable.
        assertTrue(storage.exists(uuid))
    }

    // ------------------------------------------------------------------
    // Journal lifecycle
    // ------------------------------------------------------------------

    @Test
    fun committedJournalReadsBackAsCommitted() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        assertEquals("install", journal.operation)
        assertEquals(uuid, journal.uuid)

        journal.begin(listOf("a", "b"))
        journal.stepDone("a")
        journal.commit()

        val records = storage.readJournals(uuid)
        // commit() renames the .journal file to .done, but readJournals still
        // parses it — the record must be visible as committed.
        assertEquals(1, records.size)
        val record = records.first()
        assertEquals(journal.opId, record.opId)
        assertEquals(listOf("a", "b"), record.steps)
        assertEquals(listOf("a"), record.completedSteps)
        assertTrue(record.committed)
        assertFalse(record.aborted)
    }

    @Test
    fun uncommittedJournalReadsAsTorn() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("skeleton", "install-apk", "verify"))
        journal.stepDone("skeleton")

        val records = storage.readJournals(uuid)
        assertEquals(1, records.size)
        val record = records.first()
        assertFalse(record.committed)
        assertFalse(record.aborted)
        assertEquals(listOf("skeleton"), record.completedSteps)
        assertEquals(3, record.steps.size)
    }

    @Test
    fun abortMarksJournalAbortedAndEmptyAbortDeletesFile() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))

        val aborted = storage.journalFor(uuid, "upgrade")
        aborted.begin(listOf("s"))
        aborted.stepDone("s")
        aborted.abort()
        val abortedRecord = storage.readJournals(uuid).first { it.opId == aborted.opId }
        assertTrue(abortedRecord.aborted)
        assertFalse(abortedRecord.committed)

        // abort() on a journal that never began removes the file entirely
        val noop = storage.journalFor(uuid, "cleanup")
        noop.abort()
        assertNull(storage.readJournals(uuid).firstOrNull { it.opId == noop.opId })
    }

    @Test
    fun cleanupJournalsRemovesAllJournalFiles() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val committed = storage.journalFor(uuid, "install")
        committed.begin(listOf("a"))
        committed.stepDone("a")
        committed.commit()
        val torn = storage.journalFor(uuid, "upgrade")
        torn.begin(listOf("b"))
        torn.stepDone("b")

        assertTrue(storage.readJournals(uuid).isNotEmpty())
        storage.cleanupJournals(uuid)
        assertTrue(storage.readJournals(uuid).isEmpty())
        assertTrue(storage.opsDir(uuid).listFiles().isNullOrEmpty())
    }

    // ------------------------------------------------------------------
    // Journal state machine guards
    // ------------------------------------------------------------------

    @Test
    fun stepDoneOfUnknownStepThrows() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("a", "b"))
        assertThrowsIllegalState { journal.stepDone("zzz") }
    }

    @Test
    fun stepDoneTwiceThrows() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("a", "b"))
        journal.stepDone("a")
        assertThrowsIllegalState { journal.stepDone("a") }
    }

    @Test
    fun beginTwiceThrows() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("a"))
        assertThrowsIllegalState { journal.begin(listOf("a")) }
    }

    @Test
    fun stepDoneBeforeBeginThrows() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        assertThrowsIllegalState { journal.stepDone("a") }
    }

    @Test
    fun journalForRejectsIllegalOperationNames() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        assertThrowsIllegalArgument { storage.journalFor(uuid, "Install") }  // uppercase
        assertThrowsIllegalArgument { storage.journalFor(uuid, "with space") }
        assertThrowsIllegalArgument { storage.journalFor(uuid, "way-too-long-operation-name-over-32-chars") }
    }

    // ------------------------------------------------------------------
    // Integrity
    // ------------------------------------------------------------------

    @Test
    fun verifyIntegrityHealthyTree() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val base = File(storage.apkDir(uuid), "base.apk")
        base.writeText("fake-base-apk-content")

        val result = storage.verifyIntegrity(uuid)
        assertTrue(result.healthy)
        assertTrue(result.problems.isEmpty())
        assertEquals(base.length(), result.apkBytes)
        assertEquals(0L, result.dataBytes)
        assertTrue(result.fileCount >= 2)
    }

    @Test
    fun verifyIntegrityListsMissingBaseApk() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid)) // apk/ stays empty
        val result = storage.verifyIntegrity(uuid)
        assertFalse(result.healthy)
        assertTrue(result.problems.any { it == "no APK files in apk/" })
    }

    @Test
    fun verifyIntegrityListsTornJournal() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        File(storage.apkDir(uuid), "base.apk").writeText("apk")
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("skeleton", "install-apk", "verify"))
        journal.stepDone("skeleton")

        val result = storage.verifyIntegrity(uuid)
        assertFalse(result.healthy)
        assertTrue(result.problems.any { it.startsWith("interrupted operation: install") })

        // The caller's own open transaction must NOT be reported as torn —
        // InstanceManager verifies the tree mid-install before committing.
        val whileInstalling = storage.verifyIntegrity(uuid, ongoingOperation = "install")
        assertFalse(
            "own open journal must not count as interrupted",
            whileInstalling.problems.any { it.startsWith("interrupted operation") }
        )
    }

    @Test
    fun verifyIntegrityListsEmptyBaseApk() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        File(storage.apkDir(uuid), "base.apk").writeText("")
        val result = storage.verifyIntegrity(uuid)
        assertFalse(result.healthy)
        assertTrue(result.problems.any { it == "base.apk is empty" })
    }

    // ------------------------------------------------------------------
    // Duplicate
    // ------------------------------------------------------------------

    @Test
    fun duplicateInstanceCopiesFilesRewritesMetaAndKeepsSource() {
        val src = "11111111-2222-3333-4444-555555555555"
        val dst = "66666666-6666-6666-6666-666666666666"
        storage.createInstanceSkeleton(src, metaFor(src))
        File(storage.apkDir(src), "base.apk").writeText("apk-bytes")
        val dataFile = File(storage.dataDir(src), "files/note.txt")
        dataFile.parentFile!!.mkdirs()
        dataFile.writeText("data-bytes")

        storage.duplicateInstance(src, dst)

        assertEquals("apk-bytes", File(storage.apkDir(dst), "base.apk").readText())
        assertEquals("data-bytes", File(storage.dataDir(dst), "files/note.txt").readText())
        val dstMeta = storage.readInstanceMeta(dst)
        assertNotNull(dstMeta)
        assertEquals(dst, dstMeta!!.uuid)
        assertEquals("com.probe.app", dstMeta.packageName)
        assertEquals("Probe", dstMeta.displayName)
        assertEquals("container", dstMeta.backendId)
        assertEquals("arm64-v8a", dstMeta.abi)

        // the source is copied, never damaged or deleted
        assertTrue(storage.exists(src))
        assertEquals("apk-bytes", File(storage.apkDir(src), "base.apk").readText())
        assertEquals("data-bytes", File(storage.dataDir(src), "files/note.txt").readText())
    }

    @Test
    fun duplicateInstanceRefusesExistingDestination() {
        val src = "11111111-2222-3333-4444-555555555555"
        val dst = "66666666-6666-6666-6666-666666666666"
        storage.createInstanceSkeleton(src, metaFor(src))
        storage.createInstanceSkeleton(dst, metaFor(dst))
        try {
            storage.duplicateInstance(src, dst)
            fail("duplicate must never overwrite a destination")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("already exists"))
        }
    }

    @Test
    fun duplicateInstanceRefusesMissingSource() {
        val missing = "abcdefab-cdef-abcd-efab-cdefabcdef" // hex-safe but absent
        val dst = "66666666-6666-6666-6666-666666666666"
        try {
            storage.duplicateInstance(missing, dst)
            fail("duplicate must refuse a missing source")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("Source instance missing"))
        }
        assertFalse(storage.exists(dst))
    }

    // ------------------------------------------------------------------
    // Trash / delete
    // ------------------------------------------------------------------

    @Test
    fun trashRoundTripAndPurge() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        File(storage.dataDir(uuid), "files/note.txt").apply {
            parentFile!!.mkdirs(); writeText("note")
        }

        storage.moveToTrash(uuid)
        assertFalse(storage.exists(uuid))
        assertFalse(storage.instanceDir(uuid).exists())
        assertEquals(listOf(uuid), storage.listTrashed())
        assertTrue(File(storage.trashRoot, uuid).isDirectory)
        assertTrue(File(File(storage.trashRoot, uuid), "meta.json").isFile)

        assertTrue(storage.restoreFromTrash(uuid))
        assertTrue(storage.exists(uuid))
        assertEquals("note", File(storage.dataDir(uuid), "files/note.txt").readText())
        assertTrue(storage.listTrashed().isEmpty())

        // purge works on trashed data
        storage.moveToTrash(uuid)
        storage.purgeFromTrash(uuid)
        assertFalse(File(storage.trashRoot, uuid).exists())
        assertTrue(storage.listTrashed().isEmpty())
    }

    @Test
    fun restoreFromTrashRefusesWhenTargetIsLiveAgain() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        storage.moveToTrash(uuid)
        // the uuid becomes live again while the trash copy still exists
        storage.createInstanceSkeleton(uuid, metaFor(uuid))

        assertFalse(storage.restoreFromTrash(uuid))
        assertTrue(storage.listTrashed().contains(uuid))
        assertTrue(storage.exists(uuid))
    }

    @Test
    fun purgeFromTrashRefusesLiveData() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        storage.moveToTrash(uuid)
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        try {
            storage.purgeFromTrash(uuid)
            fail("purge must refuse live data")
        } catch (expected: IllegalStateException) {
            assertTrue(expected.message!!.contains("live data"))
        }
    }

    @Test
    fun deleteInstanceTreeRemovesLiveAndTrashedCopies() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        storage.moveToTrash(uuid)
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        assertTrue(storage.exists(uuid))
        assertTrue(storage.listTrashed().contains(uuid))

        storage.deleteInstanceTree(uuid)
        assertFalse(storage.instanceDir(uuid).exists())
        assertFalse(File(storage.trashRoot, uuid).exists())
        assertTrue(storage.listTrashed().isEmpty())
    }

    // ------------------------------------------------------------------
    // Scan
    // ------------------------------------------------------------------

    @Test
    fun scanStorageDetectsOrphanDirectoryWithoutMeta() {
        val live = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(live, metaFor(live))
        val orphan = "abcdefab-cdef-abcd-efab-cdefabcdef"
        File(storage.instancesRoot, orphan).mkdirs() // no meta.json

        val scan = storage.scanStorage()
        assertEquals(listOf(live), scan.liveUuids)
        assertTrue(scan.orphanDirs.contains(orphan))
        assertTrue(scan.tornJournals.isEmpty())
    }

    @Test
    fun scanStorageIgnoresFreshStagingLeftovers() {
        val staging = File(storage.stagingRoot, "fresh-staging")
        staging.mkdirs()
        val scan = storage.scanStorage()
        assertTrue(scan.problems.none { it.contains("staging") })
    }

    @Test
    fun scanStorageFlagsStaleStagingEntries() {
        val stale = File(storage.stagingRoot, "stale-staging")
        stale.mkdirs()
        stale.setLastModified(System.currentTimeMillis() - 25L * 3600_000L)
        val scan = storage.scanStorage()
        assertTrue(scan.problems.any { it == "stale staging entry: stale-staging" })
    }

    @Test
    fun scanStorageCollectsTornJournalsOfLiveInstances() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        val journal = storage.journalFor(uuid, "install")
        journal.begin(listOf("skeleton", "install-apk", "verify"))
        journal.stepDone("skeleton")

        val scan = storage.scanStorage()
        assertTrue(scan.tornJournals.any { it.uuid == uuid && !it.committed && !it.aborted })
    }

    // ------------------------------------------------------------------
    // Usage + path safety
    // ------------------------------------------------------------------

    @Test
    fun usedBytesCountsFilesAndAvailableBytesNonNegative() {
        val uuid = "11111111-2222-3333-4444-555555555555"
        storage.createInstanceSkeleton(uuid, metaFor(uuid))
        File(storage.apkDir(uuid), "base.apk").writeText("fake-base-apk")

        assertTrue(storage.usedBytes(uuid) > 0)
        assertTrue(storage.totalUsedBytes() > 0)
        assertTrue(storage.availableBytes() >= 0)
    }

    @Test
    fun instanceDirRejectsUnsafeUuidsViaPathGuard() {
        assertThrowsIllegalArgument { storage.instanceDir("../evil") }
        assertThrowsIllegalArgument { storage.instanceDir("a/b") }
        assertThrowsIllegalArgument { storage.instanceDir("") }
        assertThrowsIllegalArgument { storage.instanceDir("short") } // < 8 chars
    }
}
