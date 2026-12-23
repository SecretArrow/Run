package com.advancedvirtualspace.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import java.util.Date

@Entity(
    tableName = "crash_logs",
    indices = [
        Index(value = ["instanceId"], name = "index_crashlog_instance_id"),
        Index(value = ["crashTime"], name = "index_crashlog_crash_time"),
        Index(value = ["isResolved"], name = "index_crashlog_resolved")
    ]
)
data class CrashLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    
    val instanceId: String,
    val instanceDisplayName: String,
    val appId: String,
    
    val crashTime: Date = Date(),
    val crashType: CrashType,
    
    val errorMessage: String,
    val errorDetails: String? = null, // JSON string of detailed error info
    
    val isResolved: Boolean = false,
    val resolutionAttempt: String? = null,
    val resolutionResult: String? = null,
    
    val stackTrace: String?,
    
    val metadata: String? = null // JSON string of crash metadata
)

enum class CrashType {
    APP_CRASH,
    VIRTUALIZATION_ENGINE_CRASH,
    INSTALLATION_FAILURE,
    STORAGE_ERROR,
    DATABASE_ERROR,
    UNHANDLED_EXCEPTION,
    UNKNOWN
}
