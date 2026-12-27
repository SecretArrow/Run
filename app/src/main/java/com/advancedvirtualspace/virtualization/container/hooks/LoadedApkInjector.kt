package com.advancedvirtualspace.virtualization.container.hooks

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Process
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.model.InstanceSpec
import dalvik.system.DexClassLoader
import java.io.File

/**
 * Injects a plugin-loaded [android.app.LoadedApk] into the running
 * ActivityThread for one instance.
 *
 * This is the core of the non-root container backend: after injection, any
 * activity launch for the plugin package resolves through our injected
 * ApplicationInfo (with the instance-scoped dataDir) and class loader (built
 * from the instance's own APK copy), so the plugin runs inside our process
 * with its data directory, odex and native libs fully separated per instance.
 *
 * Reflection is limited to framework APIs that are stable across our
 * supported range (29..35) and guarded: every failure leaves the host
 * untouched.
 */
object LoadedApkInjector {

    /** Injected runtime for one instance package. */
    data class InjectedRuntime(
        val uuid: String,
        val packageName: String,
        val appInfo: ApplicationInfo,
        val classLoader: ClassLoader,
        /** Strong reference to the injected LoadedApk (the cache holds weak refs). */
        val loadedApk: Any
    )

    /**
     * @param packageInfo parsed PackageInfo of the instance's own base APK
     * @param apkPaths base APK + splits inside instance storage
     */
    fun inject(
        hostContext: Context,
        spec: InstanceSpec,
        packageInfo: PackageInfo,
        apkPaths: List<String>,
        dataDir: File,
        nativeDir: File,
        odexDir: File
    ): InjectedRuntime? {
        if (!HiddenApiBypass.exemptAll()) return null
        if (spec.packageName == hostContext.packageName) {
            EngineLog.w("LoadedApkInjector", "Refusing to inject host package itself")
            return null
        }
        return try {
            injectOrThrow(hostContext, spec, packageInfo, apkPaths, dataDir, nativeDir, odexDir)
        } catch (t: Throwable) {
            EngineLog.e("LoadedApkInjector", "Injection failed for ${spec.packageName}", t)
            null
        }
    }

    @Throws(Throwable::class)
    private fun injectOrThrow(
        hostContext: Context,
        spec: InstanceSpec,
        packageInfo: PackageInfo,
        apkPaths: List<String>,
        dataDir: File,
        nativeDir: File,
        odexDir: File
    ): InjectedRuntime? {
        val baseApk = apkPaths.firstOrNull()
            ?: throw IllegalArgumentException("no APK paths for ${spec.packageName}")

        dataDir.mkdirs()
        File(dataDir, "files").mkdirs()
        File(dataDir, "device_protected").mkdirs()
        odexDir.mkdirs()
        nativeDir.mkdirs()

        // Copy the parsed archive ApplicationInfo and redirect it into this
        // instance's tree.
        val parsedAppInfo = packageInfo.applicationInfo
            ?: throw IllegalStateException("PackageInfo has no applicationInfo")
        val appInfo = ApplicationInfo(parsedAppInfo)
        appInfo.packageName = spec.packageName
        appInfo.processName = spec.packageName
        appInfo.uid = Process.myUid()
        appInfo.sourceDir = baseApk
        appInfo.publicSourceDir = baseApk
        appInfo.dataDir = dataDir.absolutePath
        appInfo.deviceProtectedDataDir = File(dataDir, "device_protected").absolutePath
        appInfo.nativeLibraryDir = nativeDir.absolutePath
        if (apkPaths.size > 1) {
            val splits = apkPaths.drop(1).toTypedArray()
            appInfo.splitSourceDirs = splits
            appInfo.splitPublicSourceDirs = splits
        }
        appInfo.enabled = true

        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val current = activityThreadClass
            .getDeclaredMethod("currentActivityThread")
            .apply { isAccessible = true }
            .invoke(null)

        val compatInfoClass = Class.forName("android.content.res.CompatibilityInfo")
        val defaultCompat = compatInfoClass
            .getDeclaredField("DEFAULT_COMPATIBILITY_INFO")
            .apply { isAccessible = true }
            .get(null)

        val getPackageInfoNoCheck = activityThreadClass.getDeclaredMethod(
            "getPackageInfoNoCheck",
            ApplicationInfo::class.java,
            compatInfoClass
        ).apply { isAccessible = true }

        // FORCE A FRESH LoadedApk. The framework's package cache is keyed by
        // package name only (uid + versionCode are compared, dataDir is not),
        // so a cached entry would silently point a second instance of the same
        // package at the FIRST instance's data directory — a data isolation
        // breach. Dropping our own cached entries for this package before the
        // lookup guarantees the returned LoadedApk was built from THIS
        // instance's ApplicationInfo. Safe because the engine refuses to
        // launch while another clone of the package is live, and stopped
        // clones hold no live contexts.
        @Suppress("UNCHECKED_CAST")
        val packages = activityThreadClass.getDeclaredField("mPackages")
            .apply { isAccessible = true }
            .get(current) as MutableMap<String, Any>
        @Suppress("UNCHECKED_CAST")
        val resPackages = activityThreadClass.getDeclaredField("mResourcePackages")
            .apply { isAccessible = true }
            .get(current) as MutableMap<String, Any>
        val hadCachedEntry = packages.remove(spec.packageName) != null ||
            resPackages.remove(spec.packageName) != null
        if (hadCachedEntry) {
            EngineLog.d(
                "LoadedApkInjector",
                "Dropped cached LoadedApk for ${spec.packageName} (fresh instance bind)"
            )
        }

        val loadedApk = getPackageInfoNoCheck.invoke(current, appInfo, defaultCompat)
            ?: throw IllegalStateException("getPackageInfoNoCheck returned null")

        // Our own class loader: instance APKs first, boot classpath as parent,
        // so plugin classes never leak into (or from) the host.
        val parentLoader = hostContext.classLoader.parent
        val dexPath = apkPaths.joinToString(File.pathSeparator)
        val classLoader = DexClassLoader(
            dexPath,
            odexDir.absolutePath,
            nativeDir.absolutePath,
            parentLoader
        )

        val loadedApkClass = loadedApk.javaClass
        val loaderField = loadedApkClass.getDeclaredField("mClassLoader")
            .apply { isAccessible = true }
        loaderField.set(loadedApk, classLoader)

        // SYSTEM IDENTITY: ContextImpl copies packageInfo.mPackageName into
        // mPackageName/mBasePackageName of every context built on this
        // LoadedApk, and framework code reads Settings through the plugin
        // ACTIVITY context inside Activity.attach — before any
        // instrumentation hook can run (context creation precedes
        // newActivity/makeApplication). The settings provider then
        // rejects the uninstalled plugin package ("does not belong to
        // uid") and kills the process. Re-pointing only the context-level
        // package name at the HOST keeps every binder call attributed to
        // the real installed identity of this uid, while ApplicationInfo
        // (dataDir, sourceDir, mPackages cache key, plugin identity for
        // the app itself) stays the plugin's.
        val pkgNameField = loadedApkClass.getDeclaredField("mPackageName")
            .apply { isAccessible = true }
        pkgNameField.set(loadedApk, hostContext.packageName)

        // Seed the lazy java-context loader: makeApplication() calls
        // initializeJavaContextClassLoader(), which asks the SYSTEM
        // PackageManager for mPackageName — a package that is deliberately
        // NOT installed, and API 29..31 dereference the returned null
        // PackageInfo (NPE crashes the process). Pre-seeding the field skips
        // that query entirely; the plugin's own loader is exactly the right
        // java-context loader for its APK.
        val javaLoaderField = try {
            loadedApkClass.getDeclaredField("mJavaContextClassLoader")
                .apply { isAccessible = true }
        } catch (t: NoSuchFieldException) {
            null
        }
        javaLoaderField?.let { f -> if (f.get(loadedApk) == null) f.set(loadedApk, classLoader) }

        // Register in the ActivityThread caches so activity creation for
        // this package picks up our instance-scoped LoadedApk. The caches
        // hold WeakReference values (framework casts every entry to
        // WeakReference in getPackageInfo — a raw LoadedApk here crashes
        // the whole process with a ClassCastException on the next launch);
        // InjectedRuntime keeps the strong reference alive.
        packages[spec.packageName] = java.lang.ref.WeakReference(loadedApk)
        resPackages[spec.packageName] = java.lang.ref.WeakReference(loadedApk)

        EngineLog.i(
            "LoadedApkInjector",
            "Injected LoadedApk for ${spec.packageName} (instance ${spec.uuid}, dataDir=${dataDir.name})"
        )
        return InjectedRuntime(
            uuid = spec.uuid,
            packageName = spec.packageName,
            appInfo = appInfo,
            classLoader = classLoader,
            loadedApk = loadedApk
        )
    }
}
