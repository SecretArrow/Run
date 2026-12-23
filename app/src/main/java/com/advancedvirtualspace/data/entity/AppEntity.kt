package com.advancedvirtualspace.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Index
import java.util.Date

@Entity(
    tableName = "apps",
    indices = [
        Index(value = ["packageName"], name = "index_package_name", unique = true)
    ]
)
data class AppEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    
    val packageName: String, // Android package name
    val appName: String,
    val appIcon: String? = null,
    val versionName: String?,
    val versionCode: Long?,
    
    val isInstalled: Boolean = true,
    val isSystemApp: Boolean = false,
    val isVirtualizable: Boolean = true,
    
    val firstInstallTime: Date = Date(),
    val lastUpdateTime: Date = Date(),
    
    val abi: String = "arm64-v8a", // Default ABI
    val minSdk: Int = 30,
    val targetSdk: Int = 35,
    
    val isSupported: Boolean = true, // Virtualization support status
    
    val metadata: String? = null // JSON string of app metadata
    
)
