package com.advancedvirtualspace.core.storage

import android.content.Context
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.PathGuard
import dagger.hilt.android.qualifiers.ApplicationContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * File-based [InstanceStorage] under `files/instances/`.
 *
 * Every mutation of an instance tree is journaled via [FileTransactionJournal]
 * so an interrupted operation (process death, reboot) can be detected and
 * repaired by the recovery engine without destroying valid data.
 */
@Singleton
class FileInstanceStorage @Inject constructor(
    @ApplicationContext context: Context
) : InstanceStorage {

    private val filesRoot: File = context.filesDir
    override val instancesRoot: File = File(filesRoot, "instances")
    override val backupsRoot: File = File(filesRoot, "backups")
    override val trashRoot: File = File(filesRoot, "trash")
    override val stagingRoot: File = File(filesRoot, "staging")

    init {
        instancesRoot.mkdirs()
        backupsRoot.mkdirs()
        trashRoot.mkdirs()
        stagingRoot.mkdirs()
    }

    // ------------------------------------------------------------------
    // Directories
    // ------------------------------------------------------------------

    override fun instanceDir(uuid: String): File =
        PathGuard.resolveInside(instancesRoot, PathGuard.requireSafeUuid(uuid))

    override fun apkDir(uuid: String): File = File(instanceDir(uuid), "apk")

    override fun dataDir(uuid: String): File = File(instanceDir(uuid), "data")

    override fun nativeDir(uuid: String): File = File(instanceDir(uuid), "native")

    override fun odexDir(uuid: String): File = File(instanceDir(uuid), "odex")

    override fun opsDir(uuid: String): File = File(instanceDir(uuid), "ops")

    // ------------------------------------------------------------------
    // Skeleton / metadata
    // ------------------------------------------------------------------

    override fun createInstanceSkeleton(uuid: String, meta: InstanceMeta) {
        val dir = instanceDir(uuid)
        check(dir.exists() || dir.mkdirs()) { "Cannot create instance dir: $dir" }
        apkDir(uuid).mkdirs()
        dataDir(uuid).mkdirs()
        File(dataDir(uuid), "files").mkdirs()
        nativeDir(uuid).mkdirs()
        odexDir(uuid).mkdirs()
        opsDir(uuid).mkdirs()
        writeInstanceMeta(uuid, meta)
    }

    override fun writeInstanceMeta(uuid: String, meta: InstanceMeta) {
        val dir = instanceDir(uuid)
        if (!dir.exists()) dir.mkdirs()
        writeAtomic(File(dir, META_FILE), InstanceMeta.toJson(meta))
    }

    override fun readInstanceMeta(uuid: String): InstanceMeta? {
        val f = File(instanceDir(uuid), META_FILE)
        if (!f.isFile) return null
        // Storage can blip on loaded/overlay filesystems (observed on CI
        // runners and flaky devices): retry once before declaring the
        // identity unreadable — marking a healthy instance degraded over a
        // transient read error would be worse.
        repeat(2) { attempt ->
            try {
                return InstanceMeta.fromJson(f.readText())
            } catch (t: Throwable) {
                if (attempt == 0) {
                    EngineLog.w(TAG, "meta.json read failed for $uuid (retrying)", t)
                    try {
                        Thread.sleep(100)
                    } catch (ignored: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                } else {
                    EngineLog.w(TAG, "meta.json unreadable for $uuid", t)
                }
            }
        }
        return null
    }

    override fun listInstanceUuids(): List<String> =
        instancesRoot.listFiles()
            ?.filter { it.isDirectory && File(it, META_FILE).isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()

    override fun exists(uuid: String): Boolean =
        instanceDir(uuid).isDirectory && File(instanceDir(uuid), META_FILE).isFile

    // ------------------------------------------------------------------
    // Duplicate / trash / delete
    // ------------------------------------------------------------------

    override fun duplicateInstance(srcUuid: String, dstUuid: String) {
        val src = instanceDir(srcUuid)
        val dst = instanceDir(dstUuid)
        check(src.isDirectory) { "Source instance missing: $srcUuid" }
        check(!dst.exists()) { "Destination already exists — duplicate never overwrites: $dstUuid" }
        // copyTree creates the destination tree itself (its walk visits the
        // source root first as a directory); pre-creating it here would trip
        // copyTree's own "destination exists" safety check.
        copyTree(src, dst)
        // The duplicate gets its own identity in meta.json; journals of the
        // source are never copied (they belong to the source's history).
        dst.resolve("ops").takeIf { it.exists() }?.deleteRecursively()
        // Root-engine bookkeeping (root/user.json -> an OS user profile) must
        // NEVER be inherited: a duplicate of a root instance has no user of
        // its own until its engine install() creates one.
        dst.resolve("root").takeIf { it.exists() }?.deleteRecursively()
        // Odex output is per-instance and regenerable; stale artifacts from
        // the source would just waste space and could confuse verification.
        dst.resolve("odex").takeIf { it.exists() }?.deleteRecursively()
        readInstanceMeta(dstUuid)?.let {
            writeInstanceMeta(dstUuid, it.copy(uuid = dstUuid))
        }
    }

    override fun moveToTrash(uuid: String) {
        val dir = instanceDir(uuid)
        check(dir.isDirectory) { "Instance not found: $uuid" }
        val target = File(trashRoot, PathGuard.requireSafeUuid(uuid))
        check(!target.exists()) { "Already in trash: $uuid" }
        if (!trashRoot.isDirectory) trashRoot.mkdirs()
        if (!dir.renameTo(target)) {
            // Cross-device fallback: copy then delete.
            copyTree(dir, target)
            dir.deleteRecursively()
        }
    }

    override fun restoreFromTrash(uuid: String): Boolean {
        val trashed = File(trashRoot, PathGuard.requireSafeUuid(uuid))
        if (!trashed.isDirectory) return false
        val target = instanceDir(uuid)
        if (target.exists()) {
            EngineLog.w(TAG, "restoreFromTrash: $uuid already live; leaving trash intact")
            return false
        }
        return if (trashed.renameTo(target)) {
            true
        } else {
            runCatching {
                copyTree(trashed, target)
                trashed.deleteRecursively()
                true
            }.getOrDefault(false)
        }
    }

    override fun listTrashed(): List<String> =
        trashRoot.listFiles()
            ?.filter { it.isDirectory && File(it, META_FILE).isFile }
            ?.map { it.name }
            ?.sorted()
            ?: emptyList()

    override fun purgeFromTrash(uuid: String) {
        val trashed = File(trashRoot, PathGuard.requireSafeUuid(uuid))
        // Only trashed data may be purged; live instances are never touched.
        check(!exists(uuid)) { "Refusing to purge: $uuid is live data" }
        check(trashed.isDirectory) { "Nothing trashed for $uuid" }
        trashed.deleteRecursively()
    }

    override fun deleteInstanceTree(uuid: String) {
        instanceDir(uuid).deleteRecursively()
        File(trashRoot, PathGuard.requireSafeUuid(uuid)).deleteRecursively()
    }

    // ------------------------------------------------------------------
    // Usage
    // ------------------------------------------------------------------

    override fun usedBytes(uuid: String): Long {
        val dir = File(trashRoot, PathGuard.requireSafeUuid(uuid))
            .takeIf { it.isDirectory }
            ?: instanceDir(uuid).takeIf { it.isDirectory }
            ?: return 0L
        return dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
    }

    override fun totalUsedBytes(): Long =
        instancesRoot.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    override fun availableBytes(): Long = try {
        android.os.StatFs(filesRoot.path).availableBytes
    } catch (t: Throwable) {
        EngineLog.w(TAG, "StatFs failed", t)
        0L
    }

    // ------------------------------------------------------------------
    // Integrity
    // ------------------------------------------------------------------

    override fun verifyIntegrity(uuid: String, ongoingOperation: String?): IntegrityResult {
        val problems = mutableListOf<String>()
        val dir = instanceDir(uuid)
        if (!dir.isDirectory) {
            return IntegrityResult(false, listOf("instance directory missing"), 0, 0, 0)
        }
        val meta = readInstanceMeta(uuid)
        if (meta == null) problems.add("meta.json missing or unreadable")
        if (meta != null && meta.uuid != uuid) problems.add("meta uuid mismatch: ${meta.uuid}")

        val apkDir = apkDir(uuid)
        val apkFiles = apkDir.listFiles()?.filter { it.isFile } ?: emptyList()
        if (apkFiles.isEmpty()) problems.add("no APK files in apk/")
        val baseApk = apkFiles.firstOrNull { it.name == "base.apk" }
        if (baseApk == null && apkFiles.isNotEmpty()) problems.add("base.apk missing among ${apkFiles.map { it.name }}")

        val dataDir = dataDir(uuid)
        if (!dataDir.isDirectory) problems.add("data/ directory missing")

        // Torn journal presence is reported as a problem (recovery decides
        // what to do) — except the caller's own currently-open transaction.
        val torn = readJournals(uuid)
            .filter { !it.committed && !it.aborted && it.operation != ongoingOperation }
        if (torn.isNotEmpty()) {
            problems.add("interrupted operation: ${torn.joinToString { it.operation }}")
        }

        var fileCount = 0
        var dataBytes = 0L
        dir.walkBottomUp().forEach { f ->
            if (f.isFile) {
                fileCount++
                if (f.toPath().startsWith(dataDir.toPath())) dataBytes += f.length()
                if (f.length() == 0L && f.name == "base.apk") problems.add("base.apk is empty")
            }
        }
        val apkBytes = apkFiles.sumOf { it.length() }
        return IntegrityResult(
            healthy = problems.isEmpty(),
            problems = problems,
            apkBytes = apkBytes,
            dataBytes = dataBytes,
            fileCount = fileCount
        )
    }

    // ------------------------------------------------------------------
    // Journals
    // ------------------------------------------------------------------

    override fun journalFor(uuid: String, operation: String): TransactionJournal {
        val dir = opsDir(uuid)
        check(dir.isDirectory || dir.mkdirs()) { "ops dir unavailable for $uuid" }
        require(operation.matches(Regex("[a-z0-9_-]{1,32}"))) { "illegal operation name: $operation" }
        val opId = "${operation}-${System.currentTimeMillis()}-${UUID.randomUUID().toString().substring(0, 8)}"
        return FileTransactionJournal(File(dir, "$opId.journal"), opId, operation, uuid)
    }

    override fun readJournals(uuid: String): List<JournalRecord> {
        val dir = opsDir(uuid)
        val files = dir.listFiles()?.filter { it.isFile } ?: return emptyList()
        return files.mapNotNull { f -> parseJournal(f) }
    }

    override fun cleanupJournals(uuid: String) {
        opsDir(uuid).listFiles()?.forEach { it.delete() }
    }

    override fun scanStorage(): StorageScan {
        val problems = mutableListOf<String>()
        val live = listInstanceUuids()
        val trashed = listTrashed()

        val torn = mutableListOf<JournalRecord>()
        for (uuid in live) {
            torn += readJournals(uuid).filter { !it.committed && !it.aborted }
        }

        // Orphan directories: instance trees without meta.json.
        val orphans = (instancesRoot.listFiles() ?: emptyArray())
            .filter { it.isDirectory && File(it, META_FILE).isFile.not() }
            .map { it.name }

        // Trash without meta: impossible to restore safely.
        for (uuid in trashed) {
            if (readInstanceMeta(uuid) == null) problems.add("trashed instance lost meta: $uuid")
        }

        // Staging leftovers older than one day.
        val cutoff = System.currentTimeMillis() - 24 * 3600_000L
        stagingRoot.listFiles()?.forEach {
            if (it.lastModified() < cutoff) problems.add("stale staging entry: ${it.name}")
        }

        return StorageScan(
            liveUuids = live,
            trashedUuids = trashed,
            tornJournals = torn,
            orphanDirs = orphans,
            problems = problems
        )
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun parseJournal(f: File): JournalRecord? = try {
        val o = JSONObject(f.readText())
        JournalRecord(
            opId = o.getString("opId"),
            uuid = o.getString("uuid"),
            operation = o.getString("operation"),
            steps = o.getJSONArray("steps").let { a -> List(a.length()) { a.getString(it) } },
            completedSteps = o.getJSONArray("completed").let { a -> List(a.length()) { a.getString(it) } },
            committed = o.optString("state") == "COMMITTED",
            aborted = o.optString("state") == "ABORTED",
            updatedAtMs = o.optLong("updatedAtMs")
        )
    } catch (t: Throwable) {
        EngineLog.w(TAG, "journal unreadable: ${f.name}", t)
        null
    }

    private fun copyTree(src: File, dst: File) {
        check(!dst.exists()) { "copy destination exists: $dst" }
        src.walkTopDown().forEach { from ->
            val to = File(dst, from.toRelativeString(src))
            when {
                from.isDirectory -> to.mkdirs()
                from.isFile -> {
                    to.parentFile?.mkdirs()
                    // Always COPY — never rename — so the source tree is
                    // never damaged by a duplication.
                    from.copyTo(to, overwrite = false)
                }
            }
        }
        // copyTo loses file permissions on some filesystems; restore the
        // minimum needed for the app process to traverse its own tree.
        dst.setExecutable(true, false)
    }

    companion object {
        private const val TAG = "FileStorage"
        const val META_FILE = "meta.json"
    }
}

/**
 * Crash-safe journal: JSON with explicit state, written atomically after
 * every mutation. State machine:
 *
 * `begin()` → ACTIVE(steps, completed=[])
 * `stepDone()` → ACTIVE(steps, completed+=step)
 * `commit()` → file content state=COMMITTED, then renamed to `.done`
 * `abort()` → file content state=ABORTED (kept for recovery audit)
 *
 * A `.journal` file still in ACTIVE state after a process death is a torn
 * transaction the recovery engine must resolve.
 */
class FileTransactionJournal(
    private val file: File,
    override val opId: String,
    override val operation: String,
    override val uuid: String
) : TransactionJournal {

    private val steps = mutableListOf<String>()
    private val completed = mutableListOf<String>()
    private var state: String = "EMPTY"
    private var finished = false

    override fun begin(steps: List<String>) {
        check(!finished) { "journal $opId already finished" }
        check(state == "EMPTY") { "journal $opId already begun" }
        this.steps.clear()
        this.steps.addAll(steps)
        this.state = "ACTIVE"
        persist()
    }

    override fun stepDone(step: String) {
        check(state == "ACTIVE") { "journal $opId not active" }
        check(step in steps) { "unknown step '$step' (expected one of $steps)" }
        check(step !in completed) { "step '$step' already done" }
        completed.add(step)
        persist()
    }

    override fun commit() {
        check(state == "ACTIVE") { "journal $opId not active" }
        state = "COMMITTED"
        persist()
        val done = File(file.parentFile, file.nameWithoutExtension + ".done")
        if (!file.renameTo(done)) {
            // Renaming is the atomic boundary; keep the file if it fails so
            // recovery can still see a COMMITTED journal.
            EngineLog.w("FileStorage", "journal commit-rename failed for $opId")
        }
        finished = true
    }

    override fun abort() {
        if (state == "EMPTY") {
            // Nothing durable happened — just remove the file.
            file.delete()
            finished = true
            return
        }
        state = "ABORTED"
        persist()
        finished = true
    }

    private fun persist() {
        val o = JSONObject()
        o.put("opId", opId)
        o.put("operation", operation)
        o.put("uuid", uuid)
        o.put("steps", JSONArray(steps))
        o.put("completed", JSONArray(completed))
        o.put("state", state)
        o.put("updatedAtMs", System.currentTimeMillis())
        writeAtomic(file, o.toString())
    }
}

/**
 * Durable file write: write to temp in the same directory, fsync, rename.
 *
 * rename(2) can fail transiently on loaded CI filesystems (observed on
 * GitHub runners): retries with backoff, then falls back to a plain copy —
 * never leaves the target missing once the content has been written.
 */
internal fun writeAtomic(target: File, content: String) {
    val tmp = File(target.parentFile, target.name + ".tmp")
    target.parentFile?.mkdirs()
    java.io.FileOutputStream(tmp).use { out ->
        out.write(content.toByteArray(Charsets.UTF_8))
        out.flush()
        out.fd.sync()
    }
    var lastRenameError = "renameTo returned false"
    for (attempt in 1..3) {
        try {
            if (tmp.renameTo(target)) return
        } catch (t: Throwable) {
            lastRenameError = t.message ?: t.javaClass.simpleName
        }
        if (attempt < 3) {
            // Some filesystems refuse rename over an existing file.
            runCatching { target.delete() }
            try {
                Thread.sleep(50L * attempt)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
    }
    // Last resort: copy over the target — not atomic, but the write survives.
    try {
        java.nio.file.Files.copy(
            tmp.toPath(),
            target.toPath(),
            java.nio.file.StandardCopyOption.REPLACE_EXISTING
        )
        tmp.delete()
    } catch (t: Throwable) {
        throw IllegalStateException(
            "atomic write failed for $target (last rename error: $lastRenameError)",
            t
        )
    }
}
