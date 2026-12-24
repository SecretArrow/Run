package com.advancedvirtualspace.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import com.advancedvirtualspace.data.database.InstanceState
import java.util.Date

@Entity(
    tableName = "instances",
    indices = [
        Index(value = ["appId"], name = "index_instance_app_id"),
        Index(value = ["instanceId"], name = "index_instance_uuid"),
        Index(value = ["state"], name = "index_instance_state")
    ]
)
data class InstanceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    /** Permanent UUID of this instance — never changes. */
    val instanceId: String,

    /** Package name of the virtualized app. */
    val appId: String,
    val appName: String,
    val appIcon: String? = null,
    val displayName: String,

    val state: InstanceState = InstanceState.IDLE,

    val storageUsed: Long = 0,
    val ramUsage: Long = 0,

    val createdAt: Date = Date(),
    val lastModified: Date = Date(),

    val isRootMode: Boolean = false,
    val isBackupAvailable: Boolean = false,
    val backupVersion: String? = null,

    val configuration: String? = null,
    val metadata: String? = null,

    // --- v2 columns (added by MIGRATION_1_2) ---

    /** Virtualization backend used by this instance (BackendIds). */
    @ColumnInfo(defaultValue = "container")
    val backendId: String = "container",

    /** OK / WARN / ERROR / UNKNOWN. */
    @ColumnInfo(defaultValue = "UNKNOWN")
    val healthState: String = "UNKNOWN",

    val lastError: String? = null,

    val appVersionCode: Long? = 0L,

    val appVersionName: String? = null
)
