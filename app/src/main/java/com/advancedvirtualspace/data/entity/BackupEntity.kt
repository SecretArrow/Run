package com.advancedvirtualspace.data.entity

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
    
    val instanceId: String,
    val instanceDisplayName: String,
    val appId: String,
    
    val backupName: String,
    val backupVersion: String,
    
    val createdAt: Date = Date(),
    val size: Long = 0, // in bytes
    
    val isComplete: Boolean = true,
    val integrityCheckPassed: Boolean = true,
    
    val backupPath: String?,
    
    val metadata: String? = null // JSON string of backup metadata
    
)
