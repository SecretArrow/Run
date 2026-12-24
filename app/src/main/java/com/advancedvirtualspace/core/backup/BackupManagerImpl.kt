package com.advancedvirtualspace.core.backup

import android.content.Context
import android.net.Uri
import com.advancedvirtualspace.core.notify.NotificationHelper
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.storage.InstanceMeta
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.PathGuard
import com.advancedvirtualspace.core.util.Sha256
import com.advancedvirtualspace.data.dao.BackupDao
import com.advancedvirtualspace.data.dao.InstanceDao
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.virtualization.model.BackendIds
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Real [BackupManager] implementation on top of java.util.zip.
 *
 * Archive layout — one file `<uuid>-<createdAtMillis>.avsbackup` under
 * [InstanceStorage.backupsRoot] containing:
 *  - `meta.json`   — the instance's [InstanceMeta] serialized via [InstanceMeta.toJson];
 *  - every file under the instance's `apk/`, `data/` and `native/` trees with
 *    entry names relative to the instance root (`apk/base.apk`,
 *    `data/files/x.txt`, ...);
 *  - `backup.json` — the manifest written LAST so its declared entry count
 *    covers the whole archive (formatVersion, uuid, displayName, packageName,
 *    appVersionName, appVersionCode, kind, createdAtMs, source, entryCount).
 *
 * The regenerable `odex/` tree and the `ops/` journals are deliberately
 * excluded. A backup is only reported as successful after the freshly
 * written archive was re-opened and every entry read back completely
 * (CRC checked by the zip reader) and the entry/byte counts match; the
 * SHA-256 of the file is computed before the atomic rename into place.
 *
 * Restore never destroys data: restoring over the original instance first
 * moves the whole live tree aside into `staging/restore-<ts>-<uuid>`, extracts
 * and validates the archive in `staging/extract-<ts>`, and only then swaps
 * the extracted tree into place. On any failure the aside tree is moved back.
 * Extraction is ZIP-SLIP safe (no `..`, no absolute entry names, canonical
 * containment check).
 *
 * Honest limitations, always surfaced via [BackupHandle.warnings]: the OS
 * user profile owns root backend instance data, so such backups capture
 * platform bookkeeping only.
 */
@Singleton
class BackupManagerImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val storage: InstanceStorage,
    private val backupDao: BackupDao,
    private val instanceDao: InstanceDao,
    private val settings: SettingsRepository,
    private val notifier: NotificationHelper
) : BackupManager {

    // ------------------------------------------------------------------
    // Create
    // ------------------------------------------------------------------

    override suspend fun createBackup(
        uuid: String,
        kind: BackupKind,
        onProgress: (percent: Int) -> Unit
    ): Result<BackupHandle> = withContext(Dispatchers.IO) {
        var pendingTmp: File? = null
        try {
            val instance = instanceDao.getInstanceById(uuid)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Unknown instance: no database row for $uuid")
                )
            PathGuard.requireSafeUuid(uuid)
            val meta = storage.readInstanceMeta(uuid)
                ?: return@withContext Result.failure(
                    IllegalStateException("Instance $uuid has no readable meta.json — nothing to back up")
                )

            // Pre-collected so the manifest (written last) can declare the
            // final entry count, and progress can be computed from real bytes.
            val files = collectInstanceFiles(uuid)
            val warnings = mutableListOf<String>()
            if (instance.backendId == BackendIds.ROOT_MULTIUSER) {
                // The OS owns the real /data/user/<id> tree; the host can only
                // read its own bookkeeping. Keep the requested kind, but never
                // claim a data backup — the warning is the marker.
                warnings.add(WARNING_ROOT_BACKEND)
            }

            val ts = System.currentTimeMillis()
            val metaJson = InstanceMeta.toJson(meta)
            val manifestJson = BackupManifest.toJson(
                uuid = uuid,
                displayName = instance.displayName,
                packageName = instance.appId,
                appVersionName = instance.appVersionName,
                appVersionCode = instance.appVersionCode,
                kind = kind,
                createdAtMs = ts,
                entryCount = files.size + 2
            )
            val entryCount = files.size + 2
            val expectedBytes = files.sumOf { it.second.length() } +
                metaJson.toByteArray(Charsets.UTF_8).size.toLong() +
                manifestJson.toByteArray(Charsets.UTF_8).size.toLong()

            storage.backupsRoot.mkdirs()
            val tmp = File(storage.backupsRoot, "tmp-$uuid-$ts.zip")
            pendingTmp = tmp

            onProgress(PROGRESS_START)
            var lastPercent = PROGRESS_START
            val totalBytes = files.sumOf { it.second.length() }.coerceAtLeast(1L)
            var zippedBytes = 0L
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp), IO_BUFFER)).use { zos ->
                zos.putNextEntry(ZipEntry(META_ENTRY))
                zos.write(metaJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
                for ((entryName, file) in files) {
                    zos.putNextEntry(ZipEntry(entryName))
                    FileInputStream(file).use { input -> input.copyTo(zos, IO_BUFFER) }
                    zos.closeEntry()
                    zippedBytes += file.length()
                    val pct = (PROGRESS_START +
                        (PROGRESS_END - PROGRESS_START) * zippedBytes / totalBytes)
                        .toInt().coerceIn(PROGRESS_START, PROGRESS_END)
                    if (pct != lastPercent) {
                        onProgress(pct)
                        lastPercent = pct
                    }
                }
                zos.putNextEntry(ZipEntry(MANIFEST_ENTRY))
                zos.write(manifestJson.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
            onProgress(PROGRESS_END)

            // Verification pass — success is NEVER reported without it.
            val sha = Sha256.ofFile(tmp)
            val (entriesRead, bytesRead) = readAllEntriesFully(tmp)
            if (entriesRead != entryCount || bytesRead != expectedBytes) {
                throw IllegalStateException(
                    "archive verification failed: $entriesRead/$entryCount entries, " +
                        "$bytesRead/$expectedBytes bytes"
                )
            }

            val archive = File(storage.backupsRoot, "$uuid-$ts$ARCHIVE_SUFFIX")
            if (archive.exists()) archive.delete()
            if (!tmp.renameTo(archive)) {
                throw IOException("cannot finalize backup archive: ${archive.name}")
            }
            pendingTmp = null

            val stamp = SimpleDateFormat(NAME_TIMESTAMP, Locale.US).format(Date(ts))
            val entityId = backupDao.insertBackup(
                BackupEntity(
                    instanceId = uuid,
                    instanceDisplayName = instance.displayName,
                    appId = instance.appId,
                    backupName = "${instance.displayName} $stamp",
                    backupVersion = ARCHIVE_VERSION,
                    createdAt = Date(ts),
                    size = archive.length(),
                    isComplete = true,
                    integrityCheckPassed = true,
                    backupPath = archive.absolutePath,
                    sha256 = sha,
                    verified = true,
                    kind = kind.name,
                    entryCount = entryCount,
                    appVersionName = instance.appVersionName,
                    appVersionCode = instance.appVersionCode
                )
            )
            Result.success(
                BackupHandle(
                    entityId = entityId,
                    fileName = archive.name,
                    path = archive.absolutePath,
                    sizeBytes = archive.length(),
                    sha256 = sha,
                    entryCount = entryCount,
                    verified = true,
                    warnings = warnings
                )
            )
        } catch (t: Throwable) {
            pendingTmp?.let { stale -> runCatching { stale.delete() } }
            EngineLog.e(TAG, "createBackup failed for $uuid", t)
            Result.failure(t)
        }
    }

    // ------------------------------------------------------------------
    // Verify
    // ------------------------------------------------------------------

    override suspend fun verifyBackup(backupId: Long): Result<BackupHandle> =
        withContext(Dispatchers.IO) {
            try {
                val entity = backupDao.getBackupById(backupId)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("Unknown backup #$backupId")
                    )
                val archive = entity.backupPath?.let { File(it) }?.takeIf { it.isFile }
                if (archive == null) {
                    backupDao.updateBackup(entity.copy(verified = false, integrityCheckPassed = false))
                    return@withContext Result.failure(
                        IllegalStateException("Backup archive missing: ${entity.backupPath ?: "no path"}")
                    )
                }
                var sha = entity.sha256
                var entryCount = entity.entryCount
                try {
                    val computed = Sha256.ofFile(archive)
                    if (sha.isBlank()) {
                        sha = computed
                    } else if (!sha.equals(computed, ignoreCase = true)) {
                        throw IllegalStateException("SHA-256 mismatch: stored $sha, computed $computed")
                    }
                    val (entriesRead, _) = readAllEntriesFully(archive)
                    if (entryCount > 0 && entriesRead != entryCount) {
                        throw IllegalStateException(
                            "entry count mismatch: expected $entryCount, found $entriesRead"
                        )
                    }
                    if (entryCount <= 0) entryCount = entriesRead
                } catch (t: Throwable) {
                    backupDao.updateBackup(
                        entity.copy(verified = false, integrityCheckPassed = false, sha256 = sha)
                    )
                    EngineLog.e(TAG, "verifyBackup($backupId) failed verification", t)
                    return@withContext Result.failure(t)
                }
                val updated = entity.copy(
                    verified = true,
                    integrityCheckPassed = true,
                    sha256 = sha,
                    entryCount = entryCount,
                    size = archive.length()
                )
                backupDao.updateBackup(updated)
                Result.success(handleOf(updated))
            } catch (t: Throwable) {
                EngineLog.e(TAG, "verifyBackup($backupId) failed", t)
                Result.failure(t)
            }
        }

    // ------------------------------------------------------------------
    // Restore
    // ------------------------------------------------------------------

    override suspend fun restoreBackup(backupId: Long, targetUuid: String?): Result<RestoreHandle> =
        withContext(Dispatchers.IO) {
            try {
                val entity = backupDao.getBackupById(backupId)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("Unknown backup #$backupId")
                    )
                val archive = entity.backupPath?.let { File(it) }?.takeIf { it.isFile }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Backup archive missing: ${entity.backupPath ?: "no path"}")
                    )

                // Preview-grade validation before touching any live data.
                val info = readArchiveInfo(archive)
                val meta = info.meta
                    ?: return@withContext Result.failure(
                        IllegalStateException("Backup archive has no readable meta.json")
                    )
                val manifest = info.manifest
                if (manifest != null && manifest.formatVersion != BackupManifest.FORMAT_VERSION) {
                    return@withContext Result.failure(
                        IllegalStateException("Unsupported backup format version ${manifest.formatVersion}")
                    )
                }

                val uuid = targetUuid ?: entity.instanceId
                PathGuard.requireSafeUuid(uuid)

                if (targetUuid != null) {
                    if (storage.exists(targetUuid) || storage.instanceDir(targetUuid).exists()) {
                        return@withContext Result.failure(
                            IllegalStateException("Restore target already exists: $targetUuid")
                        )
                    }
                    if (instanceDao.getInstanceById(targetUuid) != null) {
                        return@withContext Result.failure(
                            IllegalStateException("Restore target already registered: $targetUuid")
                        )
                    }
                }

                val warnings = mutableListOf<String>()
                if (meta.backendId == BackendIds.ROOT_MULTIUSER) warnings.add(WARNING_ROOT_BACKEND)

                val ts = System.currentTimeMillis()
                var asideDir: File? = null
                if (targetUuid == null) {
                    // Never destroy: the whole live tree is moved aside FIRST.
                    val liveDir = storage.instanceDir(uuid)
                    if (liveDir.exists()) {
                        val aside = stagingTarget("restore-$ts-$uuid")
                        if (!liveDir.renameTo(aside)) {
                            return@withContext Result.failure(
                                IOException(
                                    "cannot move current instance data aside for $uuid; " +
                                        "aborting before any change"
                                )
                            )
                        }
                        asideDir = aside
                    }
                }

                val extractDir = stagingTarget("extract-$ts")
                try {
                    val expectedEntries = manifest?.entryCount ?: entity.entryCount.takeIf { it > 0 }
                    val filesRestored = extractArchive(archive, extractDir, expectedEntries)

                    val extractedMeta = InstanceMeta.fromJson(
                        File(extractDir, META_ENTRY).readText()
                    ) ?: throw IllegalStateException("restored tree has no readable meta.json")

                    if (info.hasBaseApk) {
                        val baseApk = File(extractDir, "apk/base.apk")
                        if (!baseApk.isFile || baseApk.length() == 0L) {
                            throw IllegalStateException("restored apk/base.apk is missing or empty")
                        }
                    }

                    if (extractedMeta.uuid != uuid) {
                        if (targetUuid == null) {
                            warnings.add("meta.json uuid rewritten from ${extractedMeta.uuid} to $uuid")
                        }
                        File(extractDir, META_ENTRY).writeText(
                            InstanceMeta.toJson(extractedMeta.copy(uuid = uuid))
                        )
                    }

                    val dest = storage.instanceDir(uuid)
                    if (dest.exists()) {
                        val leftover = dest.listFiles()
                        if (leftover != null && leftover.isNotEmpty()) {
                            throw IllegalStateException("instance directory not empty before swap: $uuid")
                        }
                        dest.deleteRecursively()
                    }
                    if (!extractDir.renameTo(dest)) {
                        copyTree(extractDir, dest)
                        extractDir.deleteRecursively()
                    }

                    val now = Date()
                    val existing = instanceDao.getInstanceById(uuid)
                    if (targetUuid != null) {
                        instanceDao.insertInstance(
                            entityFromMeta(
                                uuid = uuid,
                                meta = extractedMeta,
                                displayName = extractedMeta.displayName + " (restored)",
                                state = InstanceState.IDLE
                            )
                        )
                    } else if (existing != null) {
                        if (existing.state == InstanceState.RUNNING) {
                            warnings.add("instance was marked RUNNING; its data was replaced while possibly in use")
                        }
                        instanceDao.updateInstance(
                            existing.copy(
                                storageUsed = storage.usedBytes(uuid),
                                lastModified = now,
                                healthState = "OK",
                                state = InstanceState.STOPPED
                            )
                        )
                    } else {
                        instanceDao.insertInstance(
                            entityFromMeta(
                                uuid = uuid,
                                meta = extractedMeta,
                                displayName = extractedMeta.displayName,
                                state = InstanceState.IDLE
                            )
                        )
                    }

                    // Full success — the preserved copy is no longer needed.
                    asideDir?.deleteRecursively()
                    Result.success(RestoreHandle(uuid, filesRestored, dataPreserved = true, warnings))
                } catch (t: Throwable) {
                    runCatching { extractDir.deleteRecursively() }
                    val aside = asideDir
                    if (aside != null && aside.isDirectory) {
                        val dest = storage.instanceDir(uuid)
                        // Only ever extracted/leftover data sits at dest now —
                        // the original tree is safe in the aside copy.
                        if (dest.exists()) dest.deleteRecursively()
                        if (!aside.renameTo(dest)) {
                            throw IOException(
                                "restore failed and the previous data could not be moved back; " +
                                    "it is preserved at ${aside.absolutePath}",
                                t
                            )
                        }
                    }
                    throw t
                }
            } catch (t: Throwable) {
                EngineLog.e(TAG, "restoreBackup($backupId) failed", t)
                Result.failure(t)
            }
        }

    override suspend fun restorePreview(backupId: Long): Result<BackupPreview> =
        withContext(Dispatchers.IO) {
            try {
                val entity = backupDao.getBackupById(backupId)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("Unknown backup #$backupId")
                    )
                val archive = entity.backupPath?.let { File(it) }?.takeIf { it.isFile }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Backup archive missing: ${entity.backupPath ?: "no path"}")
                    )

                // Central directory only — nothing is extracted.
                val info = readArchiveInfo(archive)
                val warnings = mutableListOf<String>()
                if (info.meta == null) warnings.add("archive has no readable meta.json")
                if (info.manifest == null) warnings.add("archive has no readable backup.json")
                if (info.meta?.backendId == BackendIds.ROOT_MULTIUSER) warnings.add(WARNING_ROOT_BACKEND)

                val displayName = info.manifest?.displayName
                    ?: info.meta?.displayName
                    ?: entity.instanceDisplayName
                val packageName = info.manifest?.packageName
                    ?: info.meta?.packageName
                    ?: entity.appId
                val appVersionName = info.manifest?.appVersionName
                    ?: info.meta?.versionName
                    ?: entity.appVersionName
                val createdAtMs = info.manifest?.createdAtMs?.takeIf { it > 0 }
                    ?: entity.createdAt.time

                Result.success(
                    BackupPreview(
                        backupId = backupId,
                        instanceUuid = entity.instanceId,
                        displayName = displayName,
                        packageName = packageName,
                        appVersionName = appVersionName,
                        createdAtMs = createdAtMs,
                        sizeBytes = info.totalUncompressedBytes,
                        entryCount = info.entryCount,
                        topEntries = info.topEntries,
                        warnings = warnings
                    )
                )
            } catch (t: Throwable) {
                EngineLog.e(TAG, "restorePreview($backupId) failed", t)
                Result.failure(t)
            }
        }

    // ------------------------------------------------------------------
    // Delete / export / import / retention
    // ------------------------------------------------------------------

    override suspend fun deleteBackup(backupId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val entity = backupDao.getBackupById(backupId)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Unknown backup #$backupId")
                )
            entity.backupPath?.let { path ->
                val file = File(path)
                if (file.exists() && !file.delete()) {
                    EngineLog.w(TAG, "could not delete archive file: $path")
                }
            }
            backupDao.deleteBackup(entity)
            Result.success(Unit)
        } catch (t: Throwable) {
            EngineLog.e(TAG, "deleteBackup($backupId) failed", t)
            Result.failure(t)
        }
    }

    override suspend fun exportBackup(backupId: Long, destUri: Uri): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                val entity = backupDao.getBackupById(backupId)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("Unknown backup #$backupId")
                    )
                val archive = entity.backupPath?.let { File(it) }?.takeIf { it.isFile }
                    ?: return@withContext Result.failure(
                        IllegalStateException("Backup archive missing: ${entity.backupPath ?: "no path"}")
                    )
                val output = context.contentResolver.openOutputStream(destUri)
                    ?: return@withContext Result.failure(
                        IllegalStateException("cannot open destination stream for export")
                    )
                var copied = 0L
                output.use { out ->
                    FileInputStream(archive).use { input ->
                        val buffer = ByteArray(IO_BUFFER)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            copied += n
                        }
                    }
                    out.flush()
                }
                if (copied != archive.length()) {
                    return@withContext Result.failure(
                        IllegalStateException("export incomplete: wrote $copied of ${archive.length()} bytes")
                    )
                }
                Result.success(Unit)
            } catch (t: Throwable) {
                EngineLog.e(TAG, "exportBackup($backupId) failed", t)
                Result.failure(t)
            }
        }

    override suspend fun importBackup(uri: Uri): Result<Long> = withContext(Dispatchers.IO) {
        var pendingTmp: File? = null
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext Result.failure(
                    IllegalStateException("cannot open source stream for import")
                )
            storage.backupsRoot.mkdirs()
            val ts = System.currentTimeMillis()
            val tmp = File(storage.backupsRoot, "tmp-import-$ts.zip")
            pendingTmp = tmp
            input.use { ins ->
                FileOutputStream(tmp).use { out -> ins.copyTo(out, IO_BUFFER) }
            }

            val info = readArchiveInfo(tmp)
            val meta = info.meta
                ?: throw IllegalStateException("imported archive has no readable meta.json")
            val manifest = info.manifest
                ?: throw IllegalStateException(
                    "imported archive has no readable backup.json — not an AVS backup"
                )
            // The meta uuid becomes part of the file name — never trust it.
            val metaUuid = PathGuard.requireSafeUuid(meta.uuid)

            val sha = Sha256.ofFile(tmp)
            var verified = true
            try {
                val (entriesRead, _) = readAllEntriesFully(tmp)
                if (manifest.entryCount != null && entriesRead != manifest.entryCount) {
                    throw IllegalStateException(
                        "entry count mismatch: ${manifest.entryCount} declared, $entriesRead found"
                    )
                }
            } catch (t: Throwable) {
                EngineLog.w(TAG, "imported archive failed full verification", t)
                verified = false
            }

            val archive = File(storage.backupsRoot, "$metaUuid-import-$ts$ARCHIVE_SUFFIX")
            if (archive.exists()) archive.delete()
            if (!tmp.renameTo(archive)) {
                throw IOException("cannot finalize imported archive: ${archive.name}")
            }
            pendingTmp = null

            val displayName = manifest.displayName ?: meta.displayName
            val stamp = SimpleDateFormat(NAME_TIMESTAMP, Locale.US).format(Date(ts))
            val entityId = backupDao.insertBackup(
                BackupEntity(
                    instanceId = metaUuid,
                    instanceDisplayName = displayName,
                    appId = manifest.packageName ?: meta.packageName,
                    backupName = "$displayName (imported) $stamp",
                    backupVersion = ARCHIVE_VERSION,
                    createdAt = Date(if (manifest.createdAtMs > 0) manifest.createdAtMs else ts),
                    size = archive.length(),
                    isComplete = verified,
                    integrityCheckPassed = verified,
                    backupPath = archive.absolutePath,
                    sha256 = sha,
                    verified = verified,
                    kind = BackupKind.MANUAL.name,
                    entryCount = info.entryCount,
                    appVersionName = manifest.appVersionName ?: meta.versionName,
                    appVersionCode = manifest.appVersionCode ?: meta.versionCode
                )
            )
            Result.success(entityId)
        } catch (t: Throwable) {
            pendingTmp?.let { stale -> runCatching { stale.delete() } }
            EngineLog.e(TAG, "importBackup failed", t)
            Result.failure(t)
        }
    }

    override suspend fun enforceRetention() {
        try {
            val keep = settings.current().backupRetentionCount.coerceAtLeast(1)
            val all = backupDao.getAllBackups().first() // newest first
            all.groupBy { it.instanceId }.forEach { (_, instanceBackups) ->
                instanceBackups.drop(keep).forEach { stale ->
                    runCatching {
                        stale.backupPath?.let { path -> File(path).delete() }
                        backupDao.deleteBackup(stale)
                    }.onFailure {
                        EngineLog.w(TAG, "retention could not delete backup #${stale.id}", it)
                    }
                }
            }
        } catch (t: Throwable) {
            EngineLog.e(TAG, "enforceRetention failed", t)
        }
    }

    override fun observeBackups(): Flow<List<BackupEntity>> = backupDao.getAllBackups()

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /** All files under apk/, data/ and native/ with archive-relative names. */
    private fun collectInstanceFiles(uuid: String): List<Pair<String, File>> {
        val result = mutableListOf<Pair<String, File>>()
        val roots = listOf(
            "apk" to storage.apkDir(uuid),
            "data" to storage.dataDir(uuid),
            "native" to storage.nativeDir(uuid)
        )
        for ((prefix, dir) in roots) {
            if (!dir.isDirectory) continue
            dir.walkTopDown().filter { it.isFile }.forEach { file ->
                val relative = file.toRelativeString(dir).replace('\\', '/')
                result.add("$prefix/$relative" to file)
            }
        }
        return result
    }

    /**
     * Reads every entry of the archive completely (the zip reader validates
     * CRCs) and returns the entry count together with the total bytes read.
     * Throws on any unreadable or corrupt entry.
     */
    private fun readAllEntriesFully(archive: File): Pair<Int, Long> {
        ZipFile(archive).use { zf ->
            var entryCount = 0
            var bytesRead = 0L
            val buffer = ByteArray(IO_BUFFER)
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                entryCount++
                if (entry.isDirectory) continue
                zf.getInputStream(entry).use { input ->
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        bytesRead += n
                    }
                }
            }
            return entryCount to bytesRead
        }
    }

    /**
     * ZIP-SLIP safe extraction. Entry names containing "..", starting with
     * "/" or resolving (canonically) outside [destDir] are rejected; the
     * total entry count must match [expectedEntries] when given. Returns the
     * number of file entries extracted.
     */
    private fun extractArchive(archive: File, destDir: File, expectedEntries: Int?): Int {
        if (!destDir.exists() && !destDir.mkdirs()) {
            throw IOException("cannot create extraction dir: $destDir")
        }
        val canonicalRoot = destDir.canonicalFile
        var fileEntries = 0
        var totalEntries = 0
        ZipFile(archive).use { zf ->
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                totalEntries++
                val name = entry.name
                if (name.isBlank() || name.startsWith("/") || name.contains("..")) {
                    throw SecurityException("blocked unsafe zip entry: $name")
                }
                val target = File(destDir, name)
                if (!target.canonicalFile.path.startsWith(canonicalRoot.path + File.separator)) {
                    throw SecurityException("zip entry escapes extraction dir: $name")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile?.mkdirs()
                    FileOutputStream(target).use { out ->
                        zf.getInputStream(entry).use { input -> input.copyTo(out, IO_BUFFER) }
                    }
                    fileEntries++
                }
            }
        }
        if (expectedEntries != null && totalEntries != expectedEntries) {
            throw IllegalStateException(
                "archive entry count mismatch: expected $expectedEntries, found $totalEntries"
            )
        }
        return fileEntries
    }

    /** Central-directory facts plus the parsed meta.json and backup.json. */
    private fun readArchiveInfo(archive: File): ArchiveInfo {
        ZipFile(archive).use { zf ->
            var manifest: BackupManifest? = null
            var meta: InstanceMeta? = null
            var entryCount = 0
            var totalUncompressed = 0L
            var hasBaseApk = false
            val tops = LinkedHashSet<String>()
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                entryCount++
                if (entry.size > 0) totalUncompressed += entry.size
                tops.add(entry.name.substringBefore('/'))
                when (entry.name) {
                    MANIFEST_ENTRY -> manifest = BackupManifest.parse(readEntryText(zf, entry))
                    META_ENTRY -> meta = InstanceMeta.fromJson(readEntryText(zf, entry))
                    "apk/base.apk" -> hasBaseApk = true
                }
            }
            return ArchiveInfo(
                manifest = manifest,
                meta = meta,
                entryCount = entryCount,
                totalUncompressedBytes = totalUncompressed,
                topEntries = tops.take(TOP_ENTRY_LIMIT).toList(),
                hasBaseApk = hasBaseApk
            )
        }
    }

    private fun readEntryText(zf: ZipFile, entry: ZipEntry): String =
        zf.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }

    /** An unused target path under stagingRoot (never overwrites). */
    private fun stagingTarget(baseName: String): File {
        storage.stagingRoot.mkdirs()
        var candidate = File(storage.stagingRoot, baseName)
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(storage.stagingRoot, "$baseName-$suffix")
            suffix++
        }
        return candidate
    }

    /** Copy fallback for the (same-volume) rename that should not fail. */
    private fun copyTree(src: File, dst: File) {
        check(!dst.exists()) { "copy destination exists: $dst" }
        src.walkTopDown().forEach { from ->
            val to = File(dst, from.toRelativeString(src))
            if (from.isDirectory) {
                to.mkdirs()
            } else {
                to.parentFile?.mkdirs()
                from.copyTo(to, overwrite = false)
            }
        }
    }

    /**
     * Builds an [InstanceEntity] from restored meta, mirroring how
     * InstanceManager.restoreTrashedInstance registers a recovered tree.
     */
    private fun entityFromMeta(
        uuid: String,
        meta: InstanceMeta,
        displayName: String,
        state: InstanceState
    ): InstanceEntity = InstanceEntity(
        instanceId = uuid,
        appId = meta.packageName,
        appName = meta.packageName,
        displayName = displayName,
        state = state,
        storageUsed = storage.usedBytes(uuid),
        createdAt = Date(meta.createdAtMs),
        lastModified = Date(),
        backendId = meta.backendId,
        healthState = "OK",
        appVersionCode = meta.versionCode,
        appVersionName = meta.versionName
    )

    private fun handleOf(entity: BackupEntity): BackupHandle = BackupHandle(
        entityId = entity.id,
        fileName = entity.backupPath?.let { File(it).name } ?: "",
        path = entity.backupPath ?: "",
        sizeBytes = entity.size,
        sha256 = entity.sha256,
        entryCount = entity.entryCount,
        verified = entity.verified,
        warnings = emptyList()
    )

    /**
     * The embedded backup.json manifest. [entryCount] is written last and
     * covers every archive entry (files + meta.json + backup.json), so
     * restore can validate extracted entries against it.
     */
    private data class BackupManifest(
        val formatVersion: Int,
        val uuid: String,
        val displayName: String?,
        val packageName: String?,
        val appVersionName: String?,
        val appVersionCode: Long?,
        val kind: String?,
        val createdAtMs: Long,
        val entryCount: Int?
    ) {
        companion object {
            const val FORMAT_VERSION = 1

            fun parse(s: String): BackupManifest? = try {
                val o = JSONObject(s)
                val uuid = o.optString("uuid")
                if (uuid.isBlank()) {
                    null
                } else {
                    BackupManifest(
                        formatVersion = o.optInt("formatVersion", FORMAT_VERSION),
                        uuid = uuid,
                        displayName = o.optString("displayName").ifEmpty { null },
                        packageName = o.optString("packageName").ifEmpty { null },
                        appVersionName = o.optString("appVersionName").ifEmpty { null },
                        appVersionCode = if (o.isNull("appVersionCode")) null else o.optLong("appVersionCode"),
                        kind = o.optString("kind").ifEmpty { null },
                        createdAtMs = o.optLong("createdAtMs", 0L),
                        entryCount = if (o.isNull("entryCount")) null
                        else o.optInt("entryCount", -1).takeIf { it >= 0 }
                    )
                }
            } catch (t: Throwable) {
                null
            }

            fun toJson(
                uuid: String,
                displayName: String,
                packageName: String,
                appVersionName: String?,
                appVersionCode: Long?,
                kind: BackupKind,
                createdAtMs: Long,
                entryCount: Int
            ): String {
                val o = JSONObject()
                o.put("formatVersion", FORMAT_VERSION)
                o.put("uuid", uuid)
                o.put("displayName", displayName)
                o.put("packageName", packageName)
                o.put("appVersionName", appVersionName ?: "")
                o.put("appVersionCode", appVersionCode ?: JSONObject.NULL)
                o.put("kind", kind.name)
                o.put("createdAtMs", createdAtMs)
                o.put("source", SOURCE)
                o.put("entryCount", entryCount)
                return o.toString()
            }
        }
    }

    private data class ArchiveInfo(
        val manifest: BackupManifest?,
        val meta: InstanceMeta?,
        val entryCount: Int,
        val totalUncompressedBytes: Long,
        val topEntries: List<String>,
        val hasBaseApk: Boolean
    )

    companion object {
        private const val TAG = "Backup"
        private const val IO_BUFFER = 64 * 1024
        private const val ARCHIVE_SUFFIX = ".avsbackup"
        private const val ARCHIVE_VERSION = "v1"
        private const val META_ENTRY = "meta.json"
        private const val MANIFEST_ENTRY = "backup.json"
        private const val SOURCE = "AdvancedVirtualSpace"
        private const val NAME_TIMESTAMP = "yyyy-MM-dd HHmmss"
        private const val TOP_ENTRY_LIMIT = 10
        private const val PROGRESS_START = 5
        private const val PROGRESS_END = 95
        private const val WARNING_ROOT_BACKEND =
            "root backend instance data is managed by the OS user profile; " +
                "only platform bookkeeping is captured"
    }
}
