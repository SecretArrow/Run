package com.advancedvirtualspace.data.entity

import androidx.room.ColumnInfo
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

    val packageName: String,
    val appName: String,
    val appIcon: String? = null,

    val versionName: String? = null,
    val versionCode: Long? = 0L,

    val isInstalled: Boolean = true,
    val isSystemApp: Boolean = false,
    val isVirtualizable: Boolean = true,

    val firstInstallTime: Date = Date(),
    val lastUpdateTime: Date = Date(),

    val abi: String = "arm64-v8a",
    val minSdk: Int = 29,
    val targetSdk: Int = 35,

    val isSupported: Boolean = true,

    // --- v2 columns (added by MIGRATION_1_2) ---

    /** JSON array of copied APK file paths; base APK first, splits after. */
    @ColumnInfo(defaultValue = "[]")
    val apkPaths: String = "[]",

    /** JSON array of ABIs with native libs, e.g. ["arm64-v8a","armeabi-v7a"]. */
    @ColumnInfo(defaultValue = "[]")
    val abis: String = "[]",

    @ColumnInfo(defaultValue = "0")
    val hasSplits: Boolean = false,

    /** JSON array of MAIN/LAUNCHER activity class names. */
    @ColumnInfo(defaultValue = "[]")
    val launcherActivities: String = "[]",

    /** JSON array of requested permissions. */
    @ColumnInfo(defaultValue = "[]")
    val requestedPermissions: String = "[]",

    @ColumnInfo(defaultValue = "1")
    val extractNativeLibs: Boolean = true,

    @ColumnInfo(defaultValue = "0")
    val isDebuggable: Boolean = false,

    @ColumnInfo(defaultValue = "0")
    val sizeBytes: Long = 0L,

    /** Number of distinct android:process entries. */
    @ColumnInfo(defaultValue = "1")
    val processCount: Int = 1,

    /** Custom Application class name, when declared. */
    val applicationName: String? = null,

    val metadata: String? = null
)
