package com.advancedvirtualspace.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import java.util.Date

@Entity(
    tableName = "diagnostics",
    indices = [
        Index(value = ["instanceId"], name = "index_diagnostic_instance_id"),
        Index(value = ["diagnosticType"], name = "index_diagnostic_type"),
        Index(value = ["createdAt"], name = "index_diagnostic_created_at")
    ]
)
data class DiagnosticEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    
    val instanceId: String,
    val instanceDisplayName: String,
    val appId: String,
    
    val diagnosticType: DiagnosticType,
    
    val status: DiagnosticStatus,
    val result: String?, // JSON string of diagnostic results
    
    val createdAt: Date = Date(),
    val completedAt: Date? = null,
    
    val duration: Long = 0, // in milliseconds
    
    val metadata: String? = null // JSON string of diagnostic metadata
)

enum class DiagnosticType {
    STORAGE_INTEGRITY,
    DATABASE_INTEGRITY,
    COMPATIBILITY_CHECK,
    PERFORMANCE_TEST,
    HEALTH_CHECK,
    RECOVERY_TEST
}

enum class DiagnosticStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED
}
