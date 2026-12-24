package com.advancedvirtualspace.virtualization.container

import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.model.CompatFeature
import com.advancedvirtualspace.virtualization.model.CompatItem
import com.advancedvirtualspace.virtualization.model.CompatLevel
import com.advancedvirtualspace.virtualization.model.CompatReport
import com.advancedvirtualspace.virtualization.model.ParsedApk
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Produces the honest per-feature compatibility report of the container
 * backend for one parsed app.
 *
 * The container runs apps inside the host process, under the host uid, with
 * per-instance data directories. The report says exactly where that model is
 * indistinguishable from a real install, where it degrades (identity-bound
 * services, hardware access routed through host permissions) and where it
 * fundamentally breaks (multi-process apps, per-instance keystores). It never
 * claims more compatibility than the backend can actually deliver; the
 * overall verdict drops to UNSUPPORTED only when something blocks execution
 * (no common native ABI, or background services/multi-process apps).
 */
@Singleton
class CompatAnalyzer @Inject constructor() {

    /**
     * Analyzes [apk] against the device's supported ABIs. The report is
     * deterministic for the same inputs; the generation timestamp pins when
     * it was produced.
     */
    fun analyze(apk: ParsedApk, supportedAbis: List<String>): CompatReport {
        val items = listOf(
            CompatItem(
                CompatFeature.STANDARD_APK, CompatLevel.SUPPORTED,
                "base APK is parsed, copied per instance and launched through the stub activity pipeline"
            ),
            CompatItem(
                CompatFeature.SPLIT_APK, CompatLevel.SUPPORTED,
                if (apk.isSplitSet) {
                    "split set of ${apk.apkPaths.size} APKs is copied and installed per instance"
                } else {
                    "single APK; split sets are handled the same way when present"
                }
            ),
            nativeItem(apk, supportedAbis, CompatFeature.ARM64_NATIVE, ABI_ARM64),
            nativeItem(apk, supportedAbis, CompatFeature.ARM32_NATIVE, ABI_ARM32),
            CompatItem(
                CompatFeature.WEBVIEW, CompatLevel.PARTIAL,
                "plugins render in the host's WebView provider; WebView profile data is shared with the host uid"
            ),
            CompatItem(
                CompatFeature.GOOGLE_PLAY_SERVICES, CompatLevel.PARTIAL,
                "GMS calls run under the host identity; Play Integrity / SafetyNet attestation fails; sign-in state is the host's"
            ),
            CompatItem(
                CompatFeature.NOTIFICATIONS, CompatLevel.PARTIAL,
                "notifications post as the host app"
            ),
            backgroundServicesItem(apk),
            CompatItem(
                CompatFeature.NETWORK_ACCESS, CompatLevel.SUPPORTED,
                "network access goes through the host uid"
            ),
            CompatItem(
                CompatFeature.CAMERA, CompatLevel.PARTIAL,
                "requires the user to grant the CAMERA runtime permission to the host app"
            ),
            CompatItem(
                CompatFeature.MICROPHONE, CompatLevel.PARTIAL,
                "requires the user to grant the RECORD_AUDIO runtime permission to the host app"
            ),
            CompatItem(
                CompatFeature.LOCATION, CompatLevel.PARTIAL,
                "requires the user to grant the location runtime permissions (fine/coarse) to the host app"
            ),
            CompatItem(
                CompatFeature.BLUETOOTH, CompatLevel.PARTIAL,
                "requires the user to grant the Bluetooth runtime permissions (BLUETOOTH_CONNECT/SCAN on Android 12+) to the host app"
            ),
            CompatItem(
                CompatFeature.ANDROID_KEYSTORE, CompatLevel.UNSUPPORTED,
                "clones share the host keystore namespace; keys are not isolated per instance"
            ),
            CompatItem(
                CompatFeature.APP_UPDATES, CompatLevel.PARTIAL,
                "in-app self-updates generally fail; use the platform's Upgrade (per-instance, data preserved)"
            ),
            CompatItem(
                CompatFeature.MULTI_INSTANCE, CompatLevel.PARTIAL,
                "each clone has fully independent storage, but only one clone of a package may be live at a time"
            ),
            CompatItem(
                CompatFeature.DATA_PERSISTENCE, CompatLevel.SUPPORTED,
                "per-instance persistent data directory survives restarts and reboots"
            )
        )

        // Only ABI mismatch and background services actually block execution;
        // every other unsupported feature merely degrades the experience.
        val nativeMismatch = apk.abis.isNotEmpty() && apk.abis.none { it in supportedAbis }
        val servicesBlocked = apk.serviceCount > 0 || apk.processNames.size > 1
        val overall = when {
            nativeMismatch || servicesBlocked -> CompatLevel.UNSUPPORTED
            items.any { it.level == CompatLevel.PARTIAL } -> CompatLevel.PARTIAL
            else -> CompatLevel.SUPPORTED
        }

        val report = CompatReport(
            packageName = apk.packageName,
            generatedAtMs = System.currentTimeMillis(),
            overall = overall,
            items = items,
            summary = buildSummary(apk, supportedAbis, nativeMismatch, servicesBlocked)
        )
        EngineLog.i(TAG, "Analyzed ${apk.packageName}: ${overall.name}")
        return report
    }

    /**
     * Array-based convenience for engine call sites that hold
     * Build.SUPPORTED_ABIS directly.
     */
    fun analyze(apk: ParsedApk, supportedAbis: Array<String>): CompatReport =
        analyze(apk, supportedAbis.toList())

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Native-lib verdict for one ABI family: supported when both sides have
     * it, unsupported when the app ships it but the device cannot run it,
     * partial when the app simply runs on another ABI (e.g. only arm32
     * libraries on an arm64 device).
     */
    private fun nativeItem(
        apk: ParsedApk,
        supportedAbis: List<String>,
        feature: CompatFeature,
        abi: String
    ): CompatItem {
        if (apk.abis.isEmpty()) {
            return CompatItem(feature, CompatLevel.SUPPORTED, "no native libraries")
        }
        val appHas = abi in apk.abis
        val deviceHas = abi in supportedAbis
        return when {
            appHas && deviceHas ->
                CompatItem(feature, CompatLevel.SUPPORTED, "$abi libraries match this device")
            appHas ->
                CompatItem(
                    feature, CompatLevel.UNSUPPORTED,
                    "app ships $abi libraries but this device lacks it"
                )
            else ->
                CompatItem(
                    feature, CompatLevel.PARTIAL,
                    "no $abi libraries; app runs on ${apk.abis.joinToString()} instead"
                )
        }
    }

    /**
     * The container hosts activities only, inside a single host process:
     * apps that declare services or extra processes cannot be run honestly.
     */
    private fun backgroundServicesItem(apk: ParsedApk): CompatItem {
        if (apk.serviceCount > 0 || apk.processNames.size > 1) {
            val reasons = mutableListOf<String>()
            if (apk.serviceCount > 0) reasons += "${apk.serviceCount} service(s) declared"
            if (apk.processNames.size > 1) {
                reasons += "${apk.processNames.size} processes (${apk.processNames.joinToString()})"
            }
            return CompatItem(
                CompatFeature.BACKGROUND_SERVICES, CompatLevel.UNSUPPORTED,
                reasons.joinToString(" and ") +
                    " — the container backend hosts activities inside a single host process only"
            )
        }
        return CompatItem(
            CompatFeature.BACKGROUND_SERVICES, CompatLevel.PARTIAL,
            "single-process apps only"
        )
    }

    private fun buildSummary(
        apk: ParsedApk,
        supportedAbis: List<String>,
        nativeMismatch: Boolean,
        servicesBlocked: Boolean
    ): String {
        val head = when {
            nativeMismatch ->
                "The app's native libraries (${apk.abis.joinToString()}) match none of this " +
                    "device's ABIs (${supportedAbis.joinToString()}), so it cannot run here. "
            servicesBlocked ->
                "The app depends on background services or multiple processes " +
                    "(${apk.serviceCount} services, ${apk.processNames.size} processes), " +
                    "which the container backend cannot host inside its single process. "
            else ->
                "The app runs inside the container backend's host process. "
        }
        return head +
            "Apps execute under the host identity, so Google Play services, sign-in, " +
            "WebView data and notifications are shared with the host app, and Keystore " +
            "keys are not isolated per clone. " +
            "Each clone keeps fully independent, persistent storage, but only one clone " +
            "of a package may be live at a time."
    }
}

private const val TAG = "CompatAnalyzer"
private const val ABI_ARM64 = "arm64-v8a"
private const val ABI_ARM32 = "armeabi-v7a"
