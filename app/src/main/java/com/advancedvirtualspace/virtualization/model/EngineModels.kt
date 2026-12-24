package com.advancedvirtualspace.virtualization.model

import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/** Identifiers of the supported virtualization backends. */
object BackendIds {
    /** In-process app containerization (no root required). */
    const val CONTAINER = "container"

    /** OS-level multi-user isolation driven through root shell commands. */
    const val ROOT_MULTIUSER = "root_multiuser"
}

/**
 * Everything the platform knows about an imported APK (or split APK set)
 * after parsing. Pure data, safe to serialize to JSON for storage.
 */
data class ParsedApk(
    val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    val minSdk: Int,
    val targetSdk: Int,
    /** Base APK first, then any config/ABI splits. */
    val apkPaths: List<String>,
    val totalSizeBytes: Long,
    /** ABIs with native libraries found inside the APK set, e.g. ["arm64-v8a"]. */
    val abis: List<String>,
    val isSplitSet: Boolean,
    /** Fully qualified class names of MAIN/LAUNCHER activities. */
    val launcherActivities: List<String>,
    val activityCount: Int,
    val serviceCount: Int,
    val providerCount: Int,
    val receiverCount: Int,
    /** Distinct android:process values used by the app (including manifest default). */
    val processNames: List<String>,
    val requestedPermissions: List<String>,
    val extractNativeLibs: Boolean,
    val debuggable: Boolean,
    val applicationName: String?,
    val sha256: String? = null
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("packageName", packageName)
        o.put("label", label)
        o.put("versionName", versionName ?: "")
        o.put("versionCode", versionCode)
        o.put("minSdk", minSdk)
        o.put("targetSdk", targetSdk)
        o.put("apkPaths", JSONArray(apkPaths))
        o.put("totalSizeBytes", totalSizeBytes)
        o.put("abis", JSONArray(abis))
        o.put("isSplitSet", isSplitSet)
        o.put("launcherActivities", JSONArray(launcherActivities))
        o.put("activityCount", activityCount)
        o.put("serviceCount", serviceCount)
        o.put("providerCount", providerCount)
        o.put("receiverCount", receiverCount)
        o.put("processNames", JSONArray(processNames))
        o.put("requestedPermissions", JSONArray(requestedPermissions))
        o.put("extractNativeLibs", extractNativeLibs)
        o.put("debuggable", debuggable)
        o.put("applicationName", applicationName ?: "")
        o.put("sha256", sha256 ?: "")
        return o.toString()
    }

    companion object {
        fun fromJson(s: String): ParsedApk {
            val o = JSONObject(s)
            fun arr(name: String): List<String> {
                val a = o.getJSONArray(name)
                return List(a.length()) { a.getString(it) }
            }
            return ParsedApk(
                packageName = o.getString("packageName"),
                label = o.getString("label"),
                versionName = o.optString("versionName").ifEmpty { null },
                versionCode = o.getLong("versionCode"),
                minSdk = o.getInt("minSdk"),
                targetSdk = o.getInt("targetSdk"),
                apkPaths = arr("apkPaths"),
                totalSizeBytes = o.getLong("totalSizeBytes"),
                abis = arr("abis"),
                isSplitSet = o.getBoolean("isSplitSet"),
                launcherActivities = arr("launcherActivities"),
                activityCount = o.getInt("activityCount"),
                serviceCount = o.getInt("serviceCount"),
                providerCount = o.getInt("providerCount"),
                receiverCount = o.getInt("receiverCount"),
                processNames = arr("processNames"),
                requestedPermissions = arr("requestedPermissions"),
                extractNativeLibs = o.getBoolean("extractNativeLibs"),
                debuggable = o.getBoolean("debuggable"),
                applicationName = o.optString("applicationName").ifEmpty { null },
                sha256 = o.optString("sha256").ifEmpty { null }
            )
        }
    }
}

/** Immutable identification of one virtual instance, passed to engines. */
data class InstanceSpec(
    val uuid: String,
    val packageName: String,
    val displayName: String,
    val versionName: String?,
    val versionCode: Long?,
    val backendId: String
)

/** Progress report emitted during instance installation. */
data class InstallProgress(
    val step: String,
    val current: Int,
    val total: Int
) {
    val percent: Int get() = if (total <= 0) 0 else (current * 100 / total)
}

/** Options applied when launching an instance. */
data class LaunchOptions(
    /** Explicit activity class name; null means the default launcher activity. */
    val component: String? = null,
    val extras: Bundle? = null
)

/** Result details of a successful launch. */
data class LaunchOutcome(
    val runningComponent: String?,
    val pid: Int,
    val backendNote: String? = null,
    val warnings: List<String> = emptyList()
)

/** What a given backend can and cannot do on this device, right now. */
data class EngineCapabilities(
    val backendId: String,
    val displayName: String,
    val available: Boolean,
    val availabilityNote: String,
    val requiresRoot: Boolean,
    val supportsActivities: Boolean,
    val supportsServices: Boolean,
    val supportsContentProviders: Boolean,
    val supportsBroadcastReceivers: Boolean,
    val supportsMultiProcess: Boolean,
    val supportsNotifications: Boolean,
    val isolationLevel: String,
    val minSupportedSdk: Int,
    val maxTestedSdk: Int,
    val notes: List<String> = emptyList()
)

/** Honest per-feature compatibility verdicts. */
enum class CompatLevel { SUPPORTED, PARTIAL, UNSUPPORTED, UNKNOWN }

enum class CompatFeature {
    STANDARD_APK,
    SPLIT_APK,
    ARM64_NATIVE,
    ARM32_NATIVE,
    WEBVIEW,
    GOOGLE_PLAY_SERVICES,
    NOTIFICATIONS,
    BACKGROUND_SERVICES,
    NETWORK_ACCESS,
    CAMERA,
    MICROPHONE,
    LOCATION,
    BLUETOOTH,
    ANDROID_KEYSTORE,
    APP_UPDATES,
    MULTI_INSTANCE,
    DATA_PERSISTENCE
}

data class CompatItem(
    val feature: CompatFeature,
    val level: CompatLevel,
    val note: String
)

data class CompatReport(
    val packageName: String,
    val generatedAtMs: Long,
    val overall: CompatLevel,
    val items: List<CompatItem>,
    val summary: String
) {
    fun toJson(): String {
        val o = JSONObject()
        o.put("packageName", packageName)
        o.put("generatedAtMs", generatedAtMs)
        o.put("overall", overall.name)
        o.put("summary", summary)
        o.put("items", JSONArray().apply { items.forEach { put(JSONObject().put("feature", it.feature.name).put("level", it.level.name).put("note", it.note)) } })
        return o.toString()
    }

    companion object {
        fun fromJson(s: String): CompatReport {
            val o = JSONObject(s)
            val a = o.getJSONArray("items")
            val items = List(a.length()) {
                val i = a.getJSONObject(it)
                CompatItem(CompatFeature.valueOf(i.getString("feature")), CompatLevel.valueOf(i.getString("level")), i.getString("note"))
            }
            return CompatReport(
                packageName = o.getString("packageName"),
                generatedAtMs = o.getLong("generatedAtMs"),
                overall = CompatLevel.valueOf(o.getString("overall")),
                items = items,
                summary = o.getString("summary")
            )
        }
    }
}
