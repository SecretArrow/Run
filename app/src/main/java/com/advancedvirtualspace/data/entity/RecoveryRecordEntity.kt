package com.advancedvirtualspace.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import java.util.Date

/**
 * One recovery action performed by the recovery engine, shown in the
 * Diagnostics recovery history.
 */
@Entity(
    tableName = "recovery_records",
    indices = [
        Index(value = ["instanceUuid"], name = "index_recovery_instance_uuid"),
        Index(value = ["createdAt"], name = "index_recovery_created_at")
    ]
)
data class RecoveryRecordEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,

    val instanceUuid: String,

    /** Display name of the instance, or "startup" for whole-app passes. */
    val instanceDisplayName: String = "",

    val createdAt: Date = Date(),

    /** What triggered the recovery, e.g. "app_start", "boot", "manual". */
    val triggerReason: String,

    /** NONE / ROLLED_BACK / ROLLED_FORWARD / MARKED_DEGRADED / RESTORED_FROM_BACKUP / FAILED. */
    val action: String,

    /** OK / PARTIAL / FAILED. */
    val outcome: String,

    /** Whether the instance data was fully preserved. */
    val dataPreserved: Boolean = true,

    val detail: String
)
