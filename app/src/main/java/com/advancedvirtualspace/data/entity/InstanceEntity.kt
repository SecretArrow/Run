package com.advancedvirtualspace.data.entity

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
    
    val instanceId: String, // UUID for this instance
    val appId: String, // Package name of the original app
    val appName: String,
    val appIcon: String? = null,
    val displayName: String,
    
    val state: InstanceState = InstanceState.IDLE,
    
    val storageUsed: Long = 0, // in bytes
    val ramUsage: Long = 0, // in bytes
    
    val createdAt: Date = Date(),
    val lastModified: Date = Date(),
    
    val isRootMode: Boolean = false,
    val isBackupAvailable: Boolean = false,
    val backupVersion: String? = null,
    
    val configuration: String? = null, // JSON string of instance config
    val metadata: String? = null // JSON string of custom metadata
    
)
