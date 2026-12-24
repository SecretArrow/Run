package com.advancedvirtualspace.core.backup

import android.net.Uri
import com.advancedvirtualspace.data.entity.BackupEntity
import kotlinx.coroutines.flow.Flow

/** Why a backup was taken. */
enum class BackupKind { MANUAL, SCHEDULED, PRE_OPERATION, PRE_UPGRADE }

/**
 * Backup & restore contract.
 *
 * A backup is a ZIP archive of the whole instance tree (apk/ + data/ +
 * meta.json) plus an embedded manifest (backup.json) and a SHA-256 hash of
 * the archive. A backup is only reported as successful after the archive was
 * re-read and its integrity verified.
 *
 * Limitations that must be surfaced, never hidden: files that cannot be read
 * by the host (for example root backend instance data owned by another uid)
 * are listed in [BackupHandle.warnings] and the backup proceeds without
 * them; Android Keystore entries of virtual apps can never be captured.
 */
interface BackupManager {

    /** Creates and verifies a full backup of the instance. */
    suspend fun createBackup(
        uuid: String,
        kind: BackupKind,
        onProgress: (percent: Int) -> Unit = {}
    ): Result<BackupHandle>

    /** Re-reads the archive and verifies its hash and entry structure. */
    suspend fun verifyBackup(backupId: Long): Result<BackupHandle>

    /**
     * Restores a backup. [targetUuid] null restores over the original
     * instance (existing data is preserved by moving it aside first);
     * a fresh UUID restores into a new instance and never touches existing
     * data.
     */
    suspend fun restoreBackup(backupId: Long, targetUuid: String? = null): Result<RestoreHandle>

    /** Shows what a restore would do without performing it. */
    suspend fun restorePreview(backupId: Long): Result<BackupPreview>

    /** Deletes the backup record and archive file. */
    suspend fun deleteBackup(backupId: Long): Result<Unit>

    /** Copies the archive to a user-chosen location (SAF). */
    suspend fun exportBackup(backupId: Long, destUri: Uri): Result<Unit>

    /** Imports an exported archive, verifies it, and registers it. */
    suspend fun importBackup(uri: Uri): Result<Long>

    /** Enforces retention settings (keep newest N per instance). */
    suspend fun enforceRetention()

    /** All backups, newest first. */
    fun observeBackups(): Flow<List<BackupEntity>>
}

/** Verified facts about a finished backup. */
data class BackupHandle(
    val entityId: Long,
    val fileName: String,
    val path: String,
    val sizeBytes: Long,
    val sha256: String,
    val entryCount: Int,
    val verified: Boolean,
    val warnings: List<String>
)

/** What a restore would do. */
data class BackupPreview(
    val backupId: Long,
    val instanceUuid: String,
    val displayName: String,
    val packageName: String,
    val appVersionName: String?,
    val createdAtMs: Long,
    val sizeBytes: Long,
    val entryCount: Int,
    val topEntries: List<String>,
    val warnings: List<String>
)

/** What a restore did. */
data class RestoreHandle(
    val uuid: String,
    val filesRestored: Int,
    val dataPreserved: Boolean,
    val warnings: List<String>
)
