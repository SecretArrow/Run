package com.advancedvirtualspace.core.storage

import java.io.File

/**
 * Instance storage contract.
 *
 * All durable instance data lives under the app-private directory
 * `files/instances/<uuid>/` with this layout:
 *
 * ```
 * instances/<uuid>/
 *   apk/          base.apk (+ splits)
 *   native/<abi>/ extracted .so libraries
 *   data/         the virtual app's dataDir (files/, databases/, ...)
 *   odex/         dexopt output directory
 *   meta.json     immutable instance metadata (InstanceMeta)
 *   ops/          transaction journals for in-flight operations
 * ```
 *
 * Backups live under `files/backups/`, trashed instances under
 * `files/trash/`, and staging under `files/staging/`.
 *
 * Implementations must be path-safe: every path derived from a caller-supplied
 * UUID must resolve inside the managed root (see
 * [com.advancedvirtualspace.core.util.PathGuard]).
 */
interface InstanceStorage {

    val instancesRoot: File
    val backupsRoot: File
    val trashRoot: File
    val stagingRoot: File

    fun instanceDir(uuid: String): File
    fun apkDir(uuid: String): File
    fun dataDir(uuid: String): File
    fun nativeDir(uuid: String): File
    fun odexDir(uuid: String): File
    fun opsDir(uuid: String): File

    /** Creates the skeleton directory tree and writes initial meta. */
    fun createInstanceSkeleton(uuid: String, meta: InstanceMeta)

    /**
     * Copies apk/ + data/ + meta from [srcUuid] to [dstUuid]. [dstUuid] must
     * not exist yet — duplicate never overwrites destination data.
     */
    fun duplicateInstance(srcUuid: String, dstUuid: String)

    /** Moves the instance into trash (soft delete, recoverable). */
    fun moveToTrash(uuid: String)

    /** Restores a trashed instance back under its original UUID. */
    fun restoreFromTrash(uuid: String): Boolean

    /** Lists UUIDs currently in trash. */
    fun listTrashed(): List<String>

    /** Permanently deletes a trashed instance. Refuses to delete live data. */
    fun purgeFromTrash(uuid: String)

    /** Whether an instance directory (not trashed) exists for [uuid]. */
    fun exists(uuid: String): Boolean

    /** Hard delete of an instance directory (anywhere) — final operation. */
    fun deleteInstanceTree(uuid: String)

    /** Directory usage for one instance. */
    fun usedBytes(uuid: String): Long

    /** Total bytes used by all live instances. */
    fun totalUsedBytes(): Long

    /** Free bytes on the storage volume holding instance data. */
    fun availableBytes(): Long

    /** Deep integrity check for one instance. */
    /**
     * Checks the instance tree's health. [ongoingOperation] names a journal
     * that is legitimately open RIGHT NOW (the caller's own transaction) and
     * must not be reported as an interrupted operation.
     */
    fun verifyIntegrity(uuid: String, ongoingOperation: String? = null): IntegrityResult

    fun writeInstanceMeta(uuid: String, meta: InstanceMeta)

    fun readInstanceMeta(uuid: String): InstanceMeta?

    /** Lists all live instance UUIDs that have a meta.json. */
    fun listInstanceUuids(): List<String>

    /** Opens (or creates) a transaction journal for an operation. */
    fun journalFor(uuid: String, operation: String): TransactionJournal

    /** Reads all journal records of an instance (committed, aborted, torn). */
    fun readJournals(uuid: String): List<JournalRecord>

    /** Deletes committed/aborted journals — call only after recovery. */
    fun cleanupJournals(uuid: String)

    /**
     * Scans the whole storage tree for inconsistent state: torn journals,
     * orphan directories without DB rows, missing meta.json, trash entries.
     */
    fun scanStorage(): StorageScan
}

/** Immutable per-instance metadata persisted as meta.json. */
data class InstanceMeta(
    val uuid: String,
    val packageName: String,
    val displayName: String,
    val versionName: String?,
    val versionCode: Long?,
    val backendId: String,
    val abi: String,
    val createdAtMs: Long,
    val lastLaunchAtMs: Long = 0L,
    val launchCount: Int = 0,
    val schemaVersion: Int = SCHEMA_VERSION
) {
    companion object {
        const val SCHEMA_VERSION = 2

        fun fromJson(s: String): InstanceMeta? = try {
            val o = org.json.JSONObject(s)
            InstanceMeta(
                uuid = o.getString("uuid"),
                packageName = o.getString("packageName"),
                displayName = o.getString("displayName"),
                versionName = o.optString("versionName").ifEmpty { null },
                versionCode = if (o.isNull("versionCode")) null else o.optLong("versionCode"),
                backendId = o.getString("backendId"),
                abi = o.getString("abi"),
                createdAtMs = o.getLong("createdAtMs"),
                lastLaunchAtMs = o.optLong("lastLaunchAtMs", 0L),
                launchCount = o.optInt("launchCount", 0),
                schemaVersion = o.optInt("schemaVersion", SCHEMA_VERSION)
            )
        } catch (t: Throwable) {
            null
        }

        fun toJson(meta: InstanceMeta): String {
            val o = org.json.JSONObject()
            o.put("uuid", meta.uuid)
            o.put("packageName", meta.packageName)
            o.put("displayName", meta.displayName)
            o.put("versionName", meta.versionName ?: "")
            o.put("versionCode", meta.versionCode ?: org.json.JSONObject.NULL)
            o.put("backendId", meta.backendId)
            o.put("abi", meta.abi)
            o.put("createdAtMs", meta.createdAtMs)
            o.put("lastLaunchAtMs", meta.lastLaunchAtMs)
            o.put("launchCount", meta.launchCount)
            o.put("schemaVersion", meta.schemaVersion)
            return o.toString()
        }
    }
}

/** Result of an integrity verification pass. */
data class IntegrityResult(
    val healthy: Boolean,
    val problems: List<String>,
    val apkBytes: Long,
    val dataBytes: Long,
    val fileCount: Int
)

/**
 * A crash-safe operation journal. Steps are recorded before they run and the
 * journal is committed (atomically renamed away) only after the operation
 * completed. Any journal found on disk after a crash marks the operation as
 * interrupted and lets the recovery engine roll it back or forward safely.
 */
interface TransactionJournal {

    val opId: String
    val operation: String
    val uuid: String

    /** Records the full step list; journal is durable from here on. */
    fun begin(steps: List<String>)

    /** Marks a single step as completed (durable). */
    fun stepDone(step: String)

    /** Finishes the operation; the journal file is removed atomically. */
    fun commit()

    /** Marks the operation as cleanly aborted (rolled back by caller). */
    fun abort()
}

/** Frozen journal state as seen by the recovery engine. */
data class JournalRecord(
    val opId: String,
    val uuid: String,
    val operation: String,
    val steps: List<String>,
    val completedSteps: List<String>,
    val committed: Boolean,
    val aborted: Boolean,
    val updatedAtMs: Long
)

/** Whole-tree storage scan for the recovery engine. */
data class StorageScan(
    val liveUuids: List<String>,
    val trashedUuids: List<String>,
    val tornJournals: List<JournalRecord>,
    val orphanDirs: List<String>,
    val problems: List<String>
)

/** Per-instance storage usage breakdown for the storage inspector UI. */
data class StorageInspection(
    val uuid: String,
    val apkBytes: Long,
    val dataBytes: Long,
    val nativeBytes: Long,
    val otherBytes: Long,
    val totalBytes: Long,
    val fileCount: Int,
    val healthy: Boolean,
    val problems: List<String>
)
