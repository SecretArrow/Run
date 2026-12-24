package com.advancedvirtualspace

import com.advancedvirtualspace.virtualization.container.CompatAnalyzer
import com.advancedvirtualspace.virtualization.model.CompatFeature
import com.advancedvirtualspace.virtualization.model.CompatItem
import com.advancedvirtualspace.virtualization.model.CompatLevel
import com.advancedvirtualspace.virtualization.model.CompatReport
import com.advancedvirtualspace.virtualization.model.ParsedApk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [CompatAnalyzer] against the real verdict logic:
 *
 *  - overall is UNSUPPORTED only when nothing common runs it (no common
 *    native ABI) or when it uses background services / multiple processes;
 *  - every other report is at best PARTIAL (WEBVIEW/GMS/etc. are hardcoded
 *    PARTIAL, ANDROID_KEYSTORE UNSUPPORTED-but-not-blocking).
 */
class CompatAnalyzerTest {

    private val analyzer = CompatAnalyzer()

    private fun apk(
        abis: List<String> = emptyList(),
        serviceCount: Int = 0,
        processNames: List<String> = listOf("com.probe"),
        packageName: String = "com.probe"
    ): ParsedApk = ParsedApk(
        packageName = packageName,
        label = "Probe",
        versionName = "1.0",
        versionCode = 1L,
        minSdk = 24,
        targetSdk = 34,
        apkPaths = listOf("/cache/base.apk"),
        totalSizeBytes = 4096L,
        abis = abis,
        isSplitSet = false,
        launcherActivities = listOf("com.probe.MainActivity"),
        activityCount = 1,
        serviceCount = serviceCount,
        providerCount = 0,
        receiverCount = 0,
        processNames = processNames,
        requestedPermissions = emptyList(),
        extractNativeLibs = true,
        debuggable = false,
        applicationName = null
    )

    private fun levelOf(feature: CompatFeature, report: CompatReport): CompatLevel =
        report.items.first { it.feature == feature }.level

    @Test
    fun arm64AppOnArm64DeviceIsSupportedButOverallPartial() {
        val report = analyzer.analyze(apk(abis = listOf("arm64-v8a")), listOf("arm64-v8a"))

        assertEquals(CompatLevel.SUPPORTED, levelOf(CompatFeature.ARM64_NATIVE, report))
        // arm32 is missing from the app — degraded to PARTIAL, not blocking
        assertEquals(CompatLevel.PARTIAL, levelOf(CompatFeature.ARM32_NATIVE, report))
        // WEBVIEW/GMS/etc. stay PARTIAL, so a runnable app is exactly PARTIAL
        assertNotEquals(CompatLevel.UNSUPPORTED, report.overall)
        assertEquals(CompatLevel.PARTIAL, report.overall)
        assertEquals("com.probe", report.packageName)
    }

    @Test
    fun appWithServicesIsUnsupported() {
        val report = analyzer.analyze(apk(serviceCount = 2), listOf("arm64-v8a"))

        assertEquals(CompatLevel.UNSUPPORTED, levelOf(CompatFeature.BACKGROUND_SERVICES, report))
        assertEquals(CompatLevel.UNSUPPORTED, report.overall)
        assertTrue(report.summary.contains("services"))
    }

    @Test
    fun multiProcessAppIsUnsupported() {
        val report = analyzer.analyze(
            apk(processNames = listOf("com.probe", "com.probe:remote")),
            listOf("arm64-v8a")
        )

        assertEquals(CompatLevel.UNSUPPORTED, levelOf(CompatFeature.BACKGROUND_SERVICES, report))
        assertEquals(CompatLevel.UNSUPPORTED, report.overall)
    }

    @Test
    fun pureJavaAppWithoutServicesIsAtMostPartial() {
        val report = analyzer.analyze(apk(), listOf("arm64-v8a"))

        assertEquals(CompatLevel.SUPPORTED, levelOf(CompatFeature.DATA_PERSISTENCE, report))
        assertEquals(CompatLevel.SUPPORTED, levelOf(CompatFeature.ARM64_NATIVE, report)) // "no native libraries"
        assertEquals(CompatLevel.SUPPORTED, levelOf(CompatFeature.ARM32_NATIVE, report))
        assertEquals(CompatLevel.PARTIAL, levelOf(CompatFeature.BACKGROUND_SERVICES, report)) // "single-process apps only"
        assertEquals(CompatLevel.PARTIAL, report.overall)
    }

    @Test
    fun arm32OnlyAppOnDeviceSupportingArm32IsPartialNotBlocked() {
        val report = analyzer.analyze(
            apk(abis = listOf("armeabi-v7a")),
            listOf("arm64-v8a", "armeabi-v7a")
        )

        assertEquals(CompatLevel.SUPPORTED, levelOf(CompatFeature.ARM32_NATIVE, report))
        assertEquals(CompatLevel.PARTIAL, levelOf(CompatFeature.ARM64_NATIVE, report))
        assertNotEquals(CompatLevel.UNSUPPORTED, report.overall)
    }

    @Test
    fun noCommonNativeAbiIsUnsupported() {
        val report = analyzer.analyze(
            apk(abis = listOf("x86_64")),
            listOf("arm64-v8a", "armeabi-v7a")
        )

        assertEquals(CompatLevel.UNSUPPORTED, report.overall)
        assertTrue(report.summary.contains("cannot run"))
    }

    @Test
    fun arrayOverloadMatchesListOverload() {
        val viaList = analyzer.analyze(apk(abis = listOf("arm64-v8a")), listOf("arm64-v8a", "x86_64"))
        val viaArray = analyzer.analyze(apk(abis = listOf("arm64-v8a")), arrayOf("arm64-v8a", "x86_64"))

        assertEquals(viaList.overall, viaArray.overall)
        assertEquals(viaList.summary, viaArray.summary)
        assertEquals(viaList.items, viaArray.items)
    }

    @Test
    fun reportCoversEveryFeature() {
        val report = analyzer.analyze(apk(), listOf("arm64-v8a"))
        assertEquals(CompatFeature.values().size, report.items.size)
        assertEquals(CompatFeature.values().toSet(), report.items.map(CompatItem::feature).toSet())
    }
}
