package com.advancedvirtualspace.virtualization

import android.content.Context
import android.content.pm.PackageManager
import com.advancedvirtualspace.data.database.InstanceState
import java.util.UUID

interface VirtualizationEngine {
    suspend fun initialize(context: Context): Result<Unit>
    suspend fun prepareAppForVirtualization(appId: String): Result<Unit>
    suspend fun createInstance(appId: String, config: InstanceConfig): Result<InstanceInfo>
    suspend fun launchInstance(instanceId: String): Result<Unit>
    suspend fun stopInstance(instanceId: String): Result<Unit>
    suspend fun deleteInstance(instanceId: String): Result<Unit>
    suspend fun getInstanceState(instanceId: String): Result<InstanceState>
    suspend fun checkCompatibility(appId: String): Result<CompatibilityReport>
}

data class InstanceConfig(
    val displayName: String,
    val isRootMode: Boolean = false,
    val customConfiguration: Map<String, Any> = emptyMap()
)

data class InstanceInfo(
    val instanceId: String,
    val appId: String,
    val displayName: String,
    val state: InstanceState,
    val storagePath: String,
    val ramUsage: Long,
    val createdAt: Long
)

data class CompatibilityReport(
    val isSupported: Boolean,
    val supportedFeatures: Set<Feature>,
    val unsupportedFeatures: Set<Feature>,
    val recommendedBackend: String,
    val requirements: List<String>,
    val warnings: List<String>
)

enum class Feature {
    BACKGROUND_SERVICE,
    NOTIFICATIONS,
    NETWORK_ACCESS,
    CAMERA,
    MICROPHONE,
    LOCATION,
    BLUETOOTH,
    GOOGLE_PLAY_SERVICES,
    WEBVIEW,
    APP_UPDATES,
    DATA_PERSISTENCE,
    MULTI_INSTANCE
}
