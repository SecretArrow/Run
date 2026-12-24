package com.advancedvirtualspace.virtualization.container

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.Sha256
import com.advancedvirtualspace.virtualization.model.ParsedApk
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.zip.ZipFile
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Turns raw APK files into the platform's [ParsedApk] model.
 *
 * Two sources are combined deliberately:
 *  - [PackageManager.getPackageArchiveInfo] for everything the framework can
 *    be trusted with on an archive file (package, version, sdk versions,
 *    component counts, requested permissions, application flags);
 *  - [ManifestAxmlReader] for the MAIN/LAUNCHER activities and the custom
 *    Application class, because archive parsing does not expose intent-filter
 *    metadata.
 *
 * All entry points fail safe: every error is logged through [EngineLog] and
 * reported as `null` (or rethrown only where the contract says the caller
 * catches, see [parseManifest]) so an import or install degrades gracefully
 * instead of crashing the host process.
 */
@Singleton
class ApkInspector @Inject constructor(
    @ApplicationContext private val context: Context
) {

    /**
     * Full parse of a single (base) APK file. Returns null when the file is
     * not a readable base APK — including when a lone split APK is passed,
     * which belongs to [parseSet] instead.
     */
    fun parse(apk: File): ParsedApk? = try {
        if (!apk.isFile) {
            EngineLog.w(TAG, "parse: not a readable file: $apk")
            null
        } else {
            val manifest = parseManifestOrNull(apk)
            if (manifest == null) {
                EngineLog.w(TAG, "parse: AndroidManifest.xml unreadable: $apk")
                null
            } else if (manifest.splitName != null) {
                EngineLog.w(
                    TAG,
                    "parse: split '${manifest.splitName}' given as a single file, " +
                        "a base APK is required: $apk"
                )
                null
            } else {
                buildParsedApk(listOf(apk), manifest, isSplitSet = false)
            }
        }
    } catch (t: Throwable) {
        EngineLog.e(TAG, "parse failed for $apk", t)
        null
    }

    /**
     * Parses a split-APK set. The set is accepted only when every member is
     * readable, carries the same package name in its manifest, and exactly
     * one of them is the base APK (the only manifest without a split name);
     * feature and config splits are otherwise taken as-is. Returns null for
     * empty, inconsistent or unverifiable sets.
     */
    fun parseSet(files: List<File>): ParsedApk? {
        return try {
        if (files.isEmpty()) {
            EngineLog.w(TAG, "parseSet: empty set")
            null
        } else {
            val distinct = files.distinct()
            val manifests = LinkedHashMap<File, ManifestAxmlReader.ParsedManifest>()
            for (f in distinct) {
                if (!f.isFile) {
                    EngineLog.w(TAG, "parseSet: not a readable file: $f")
                    return null
                }
                val m = parseManifestOrNull(f)
                if (m == null) {
                    EngineLog.w(TAG, "parseSet: manifest unreadable, rejecting set: $f")
                    return null
                }
                manifests[f] = m
            }
            val pkg = manifests.values.first().packageName
            if (pkg.isNullOrBlank()) {
                EngineLog.w(TAG, "parseSet: no package name in set manifests")
                null
            } else {
                val mismatch = manifests.entries.firstOrNull { it.value.packageName != pkg }
                if (mismatch != null) {
                    EngineLog.w(
                        TAG,
                        "parseSet: package mismatch '${mismatch.value.packageName}' vs " +
                            "'$pkg' in ${mismatch.key.path}"
                    )
                    null
                } else {
                    val base = manifests.entries
                        .singleOrNull { it.value.splitName == null }
                        ?.key
                    if (base == null) {
                        val bases = manifests.values.count { it.splitName == null }
                        EngineLog.w(
                            TAG,
                            "parseSet: exactly one base APK required, found $bases " +
                                "in ${distinct.size} files"
                        )
                        null
                    } else {
                        val ordered = listOf(base) + distinct.filterNot { it == base }
                        buildParsedApk(ordered, manifests[base], isSplitSet = true)
                    }
                }
            }
        }
    } catch (t: Throwable) {
        EngineLog.e(TAG, "parseSet failed (${files.size} files)", t)
        null
    }
    }

    /**
     * Framework view of one APK: activities, services, receivers, providers
     * and requested permissions of the given file. The returned
     * [PackageInfo] always has a non-null `applicationInfo` whose
     * `sourceDir`/`publicSourceDir` point at [apk] — getPackageArchiveInfo
     * sets those, but being defensive costs nothing and downstream consumers
     * (resource loading, class loader setup) rely on them.
     */
    fun parsePackageInfo(apk: File): PackageInfo? = try {
        val info = context.packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            PackageManager.GET_ACTIVITIES or
                PackageManager.GET_SERVICES or
                PackageManager.GET_RECEIVERS or
                PackageManager.GET_PROVIDERS or
                PackageManager.GET_PERMISSIONS or
                PackageManager.GET_DISABLED_COMPONENTS
        )
        val appInfo = info?.applicationInfo
        if (info == null || appInfo == null) {
            EngineLog.w(TAG, "parsePackageInfo: not a valid APK: $apk")
            null
        } else {
            appInfo.sourceDir = apk.absolutePath
            appInfo.publicSourceDir = apk.absolutePath
            info
        }
    } catch (t: Throwable) {
        EngineLog.w(TAG, "parsePackageInfo failed for $apk", t)
        null
    }

    /**
     * [ManifestAxmlReader.parseFromApk] wrapped as a member so callers hold
     * one inspector interface. Rethrows on malformed manifests — ContainerEngine
     * launches inside its own catch-all; use [parseManifestOrNull] wherever a
     * null is preferred.
     */
    fun parseManifest(apk: File): ManifestAxmlReader.ParsedManifest =
        ManifestAxmlReader.parseFromApk(apk)

    /** [parseManifest] with failures mapped to null (logged, never thrown). */
    fun parseManifestOrNull(apk: File): ManifestAxmlReader.ParsedManifest? = try {
        ManifestAxmlReader.parseFromApk(apk)
    } catch (t: Throwable) {
        EngineLog.w(TAG, "parseManifest failed for $apk", t)
        null
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    /**
     * Builds the model from [orderedFiles] (base APK first) plus the base
     * manifest. All identity, version and component data comes from the base
     * APK; ABIs and total size are aggregated over the whole set.
     */
    private fun buildParsedApk(
        orderedFiles: List<File>,
        baseManifest: ManifestAxmlReader.ParsedManifest?,
        isSplitSet: Boolean
    ): ParsedApk? {
        val base = orderedFiles.first()
        val info = parsePackageInfo(base) ?: return null
        val appInfo = info.applicationInfo
        if (appInfo == null) {
            EngineLog.w(TAG, "Parsed PackageInfo has no applicationInfo: $base")
            return null
        }
        val packageName = info.packageName
        if (packageName.isNullOrBlank()) {
            EngineLog.w(TAG, "Parsed PackageInfo has no package name: $base")
            return null
        }
        return ParsedApk(
            packageName = packageName,
            label = resolveLabel(appInfo, packageName),
            versionName = info.versionName,
            versionCode = info.getLongVersionCode(),
            // ApplicationInfo exposes both as plain ints; an unset value
            // arrives as 0 and means "not compiled against a sdk level".
            minSdk = appInfo.minSdkVersion.takeIf { it > 0 } ?: 1,
            targetSdk = appInfo.targetSdkVersion.takeIf { it > 0 } ?: 1,
            apkPaths = orderedFiles.map { it.absolutePath },
            totalSizeBytes = orderedFiles.sumOf { it.length() },
            abis = collectAbis(orderedFiles),
            isSplitSet = isSplitSet,
            launcherActivities = baseManifest?.launcherActivities ?: emptyList(),
            activityCount = info.activities?.size ?: 0,
            serviceCount = info.services?.size ?: 0,
            providerCount = info.providers?.size ?: 0,
            receiverCount = info.receivers?.size ?: 0,
            processNames = ((info.activities?.map { it.processName ?: packageName })
                ?: emptyList<String>())
                .plus(packageName)
                .distinct(),
            requestedPermissions = info.requestedPermissions?.toList() ?: emptyList(),
            extractNativeLibs = (appInfo.flags and ApplicationInfo.FLAG_EXTRACT_NATIVE_LIBS) != 0,
            debuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            applicationName = baseManifest?.applicationName,
            sha256 = Sha256.ofFile(base)
        )
    }

    /** Application label with the package name as the always-available fallback. */
    private fun resolveLabel(appInfo: ApplicationInfo, packageName: String): String = try {
        val label = context.packageManager.getApplicationLabel(appInfo)
        label?.toString()?.takeIf { it.isNotBlank() } ?: packageName
    } catch (t: Throwable) {
        EngineLog.w(TAG, "getApplicationLabel failed for $packageName", t)
        packageName
    }

    /**
     * Distinct ABIs that carry at least one lib/ABI native-lib entry, base APK
     * first. Unreadable files contribute nothing (logged) — the same file was
     * usually readable for the framework parse, so this only fires on
     * corrupted sets that fail elsewhere too.
     */
    private fun collectAbis(files: List<File>): List<String> {
        val abis = LinkedHashSet<String>()
        for (apk in files) {
            try {
                ZipFile(apk).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory) continue
                        val parts = entry.name.split('/')
                        if (parts.size == 3 && parts[0] == "lib" &&
                            parts[1].isNotBlank() && parts[2].endsWith(".so")
                        ) {
                            abis.add(parts[1])
                        }
                    }
                }
            } catch (t: Throwable) {
                EngineLog.w(TAG, "collectAbis failed for $apk", t)
            }
        }
        return abis.toList()
    }
}

private const val TAG = "ApkInspector"
