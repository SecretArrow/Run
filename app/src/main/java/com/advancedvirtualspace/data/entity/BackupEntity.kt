package com.advancedvirtualspace.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import java.util.Date

@Entity(
    tableName = "backups",
    indices = [
        Index(value = ["instanceId"], name = "index_backup_instance_id"),
        Index(value = ["instanceId", "createdAt"], name = "index_backup_instance_created")
    ]
)
data class BackupEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /** UUID of the backed-up instance. */
    val instanceId: String,
    val instanceDisplayName: String,
    val appId: String,

    val backupName: String,
    val backupVersion: String,

    val createdAt: Date = Date(),
    val size: Long = 0,

    val isComplete: Boolean = true,
    val integrityCheckPassed: Boolean = true,

    val backupPath: String?,

    val metadata: String? = null,

    // --- v2 columns (added by MIGRATION_1_2) ---

    /** SHA-256 of the backup archive; verified after creation. */
    @ColumnInfo(defaultValue = "")
    val sha256: String = "",

    @ColumnInfo(defaultValue = "1")
    val verified: Boolean = true,

    /** MANUAL / SCHEDULED / PRE_OPERATION / PRE_UPGRADE. */
    @ColumnInfo(defaultValue = "MANUAL")
    val kind: String = "MANUAL",

    @ColumnInfo(defaultValue = "0")
    val entryCount: Int = 0,

    val appVersionName: String? = null,

    val appVersionCode: Long? = 0L
)
