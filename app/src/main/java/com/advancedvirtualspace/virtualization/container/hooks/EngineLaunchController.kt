package com.advancedvirtualspace.virtualization.container.hooks

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.content.pm.PackageInfo
import android.provider.Settings
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.model.InstanceSpec
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Central coordinator of the container engine's in-process launch pipeline.
 *
 * Flow of an engine launch:
 *
 *  1. [prepareRuntime] injects the instance-scoped LoadedApk
 *     ([LoadedApkInjector]) and registers it here.
 *  2. The engine calls [Context.startActivity] with a real plugin intent;
 *     [AtmHook] intercepts the binder call and swaps the intent for a
 *     [StubActivity] intent carrying an opaque token registered here.
 *  3. When the stub activity's launch transaction arrives on the main
 *     thread, [ActivityThreadHook] calls [onClientTransaction], which swaps
 *     the stub intent back to the real one and patches the ActivityInfo so
 *     ActivityThread instantiates the plugin activity through the injected
 *     class loader and instance-scoped ApplicationInfo.
 *
 * Thread-safety: methods are called from arbitrary coroutines and from the
 * main thread; all state is concurrent.
 */
@Singleton
class EngineLaunchController @Inject constructor(
    @ApplicationContext private val hostContext: Context
) {

    /** Per-package runtime of an injected instance. */
    data class InstanceRuntime(
        val uuid: String,
        val spec: InstanceSpec,
        val injected: LoadedApkInjector.InjectedRuntime,
        /** className -> ActivityInfo with the injected ApplicationInfo. */
        val activityInfos: Map<String, ActivityInfo>,
        val launcherComponent: String?
    )

    private class PendingLaunch(
        val token: String,
        val runtime: InstanceRuntime,
        val activityInfo: ActivityInfo,
        val realIntent: Intent,
        val createdAtMs: Long = System.currentTimeMillis()
    )

    private val runtimesByPackage = ConcurrentHashMap<String, InstanceRuntime>()
    private val runtimesByUuid = ConcurrentHashMap<String, InstanceRuntime>()
    private val pendings = ConcurrentHashMap<String, PendingLaunch>()
    private val activitiesByPackage = ConcurrentHashMap<String, MutableSet<Activity>>()
    /**
     * Plugin class loader -> plugin package. Activity tracking keys on the
     * class loader that loaded the activity's class, because plugin contexts
     * deliberately carry the HOST package name as their system identity (see
     * LoadedApkInjector) — activity.packageName can no longer distinguish
     * plugin activities from host ones.
     */
    private val classLoaderToPackage = ConcurrentHashMap<ClassLoader, String>()

    private val hooksInstalledFlag = AtomicBoolean(false)
    private var settingsWarmed = false


    val hostPackageName: String get() = hostContext.packageName
    val hooksInstalled: Boolean get() = hooksInstalledFlag.get()

    /** True for packages with an injected runtime (plugin packages). */
    fun isInjectedPackage(packageName: String): Boolean =
        runtimesByPackage.containsKey(packageName)

    /**
     * Installs all binder and main-thread hooks (idempotent AND re-asserting:
     * the E2E suite showed the framework/test tooling can replace our
     * callback or binder proxies after the first launch, so every launch
     * re-checks and re-installs what is missing).
     */
    fun ensureHooksInstalled(): Boolean {
        synchronized(hooksInstalledFlag) {
            val okAtm = AtmHook.install(this)
            val okH = ActivityThreadHook.install(this)
            val okPm = PmHook.install(this)
            hooksInstalledFlag.set(okAtm && okH && okPm)
            warmSettingsCaches()
            return okAtm && okH && okPm
        }
    }

    /**
     * Framework window/view construction (PhoneWindow, ViewConfiguration,
     * ValueAnimator…) reads Settings through the PLUGIN context, whose
     * package name is deliberately not installed — on a cold per-process
     * NameValueCache the read goes to the settings provider, which rejects
     * the calling package (AppOps checkPackage: "Package … does not belong
     * to uid") and crashes the process at Activity.attach. The cache is
     * process-wide and keyed by setting NAME, not by caller, so one warm
     * read through the HOST context makes every later plugin-context read
     * hit the cache. Required on first launch in a freshly started
     * process (restart persistence tests); a normal process gets these
     * warmed implicitly by its own host activity.
     */
    private fun warmSettingsCaches() {
        if (settingsWarmed) return
        settingsWarmed = true
        try {
            val r = hostContext.contentResolver
            for (key in listOf(
                "development_render_shadows_in_compositor", // PhoneWindow.<init>
                "animator_duration_scale",                  // ValueAnimator
                "window_animation_scale",
                "transition_animation_scale"
            )) {
                Settings.Global.getFloat(r, key, -1f)
            }
            for (key in listOf(
                "long_press_timeout",                       // ViewConfiguration
                "multi_press_timeout",
                "double_tap_timeout"
            )) {
                Settings.Secure.getLong(r, key, -1)
            }
            EngineLog.d("EngineLaunch", "Settings caches warmed with host identity")
        } catch (t: Throwable) {
            EngineLog.w("EngineLaunch", "Settings cache warm-up failed", t)
        }
    }

    /**
     * Injects (or refreshes) the runtime for one instance and returns it.
     * Must be called before launching any activity of the instance.
     */
    fun prepareRuntime(
        spec: InstanceSpec,
        packageInfo: PackageInfo,
        apkPaths: List<String>,
        dataDir: File,
        nativeDir: File,
        odexDir: File
    ): InstanceRuntime? {
        val injected = LoadedApkInjector.inject(
            hostContext, spec, packageInfo, apkPaths, dataDir, nativeDir, odexDir
        ) ?: return null

        val activityInfos = buildMap {
            packageInfo.activities?.forEach { info ->
                val copy = ActivityInfo(info)
                copy.applicationInfo = injected.appInfo
                put(info.name, copy)
            }
        }

        val runtime = InstanceRuntime(
            uuid = spec.uuid,
            spec = spec,
            injected = injected,
            activityInfos = activityInfos,
            launcherComponent = null
        )
        runtimesByPackage[spec.packageName] = runtime
        runtimesByUuid[spec.uuid] = runtime
        classLoaderToPackage[runtime.injected.classLoader] = spec.packageName
        return runtime
    }

    /** Registers the default launcher component after AXML analysis. */
    fun setLauncherComponent(uuid: String, component: String) {
        runtimesByUuid[uuid]?.let { rt ->
            val withLauncher = rt.copy(launcherComponent = component)
            runtimesByPackage[rt.spec.packageName] = withLauncher
            runtimesByUuid[uuid] = withLauncher
        }
    }

    /**
     * Registers a pending launch and returns the STUB intent for it.
     *
     * The ENGINE'S OWN launches go straight to the stub activity (declared
     * in the host manifest, therefore always resolvable) — no binder
     * interception needed for them at all; [ActivityThreadHook] swaps the
     * stub back to the real component on the main thread. This keeps the
     * engine launch independent of [AtmHook], which remains as the
     * interception path for plugin-INITIATED startActivity calls only.
     */
    fun buildStubLaunchIntent(
        runtime: InstanceRuntime,
        explicitComponent: String? = null,
        extras: Bundle? = null
    ): Intent? {
        val component = explicitComponent
            ?: runtime.launcherComponent
            ?: runtime.activityInfos.keys.firstOrNull { runtime.activityInfos[it]?.exported == true }
            ?: runtime.activityInfos.keys.firstOrNull()
            ?: return null
        val info = runtime.activityInfos[component]
            ?: return null
        val realIntent = Intent().apply {
            setComponent(ComponentName(runtime.spec.packageName, component))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (extras != null) putExtras(extras)
        }
        val token = UUID.randomUUID().toString()
        pendings[token] = PendingLaunch(
            token = token,
            runtime = runtime,
            activityInfo = info,
            realIntent = realIntent
        )
        // Opportunistic cleanup of stale entries.
        val cutoff = System.currentTimeMillis() - 10 * 60 * 1000
        pendings.values.removeIf { it.createdAtMs < cutoff }
        return Intent().apply {
            setClass(hostContext, StubActivity::class.java)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(EXTRA_STUB_TOKEN, token)
        }
    }

    /**
     * Builds the launch intent for the plugin's own (or an explicit)
     * activity. The intent targets the plugin package so [AtmHook]
     * recognizes it as engine traffic.
     */
    fun buildLaunchIntent(
        runtime: InstanceRuntime,
        explicitComponent: String? = null,
        extras: Bundle? = null
    ): Intent? {
        val component = explicitComponent
            ?: runtime.launcherComponent
            ?: runtime.activityInfos.keys.firstOrNull { runtime.activityInfos[it]?.exported == true }
            ?: runtime.activityInfos.keys.firstOrNull()
            ?: return null
        return Intent().apply {
            setComponent(ComponentName(runtime.spec.packageName, component))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (extras != null) putExtras(extras)
        }
    }

    // ---- Hook callbacks -------------------------------------------------

    /**
     * Called by [AtmHook] for every startActivity* binder call from this
     * process. Returns the stub intent to send instead, or null to pass
     * through. Intents targeting the host package are never intercepted
     * (that keeps the host UI 100% unaffected).
     */
    fun interceptStartActivity(intent: Intent): Intent? {
        val component = intent.component ?: return null
        val pkg = component.packageName ?: return null
        if (pkg == hostPackageName) return null
        val runtime = runtimesByPackage[pkg] ?: run {
            EngineLog.d("EngineLaunch", "intercept: no runtime for $pkg — passing through")
            null
        } ?: return null
        val target = runtime.activityInfos[component.className] ?: run {
            EngineLog.d(
                "EngineLaunch",
                "intercept: no ActivityInfo for ${component.className} " +
                    "(have: ${runtime.activityInfos.keys}) — passing through"
            )
            null
        } ?: return null

        val token = UUID.randomUUID().toString()
        pendings[token] = PendingLaunch(
            token = token,
            runtime = runtime,
            activityInfo = target,
            realIntent = Intent(intent)
        )
        // Opportunistic cleanup of stale entries.
        val cutoff = System.currentTimeMillis() - 10 * 60 * 1000
        pendings.values.removeIf { it.createdAtMs < cutoff }

        return Intent().apply {
            setClass(hostContext, StubActivity::class.java)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra(EXTRA_STUB_TOKEN, token)
        }
    }

    /**
     * Called by [ActivityThreadHook] on EXECUTE_TRANSACTION. Swaps the
     * stub launch back to the real plugin launch.
     */
    fun onClientTransaction(transaction: Any?) {
        if (transaction == null) return
        val callbacks = try {
            transaction.javaClass.getMethod("getCallbacks").invoke(transaction) as? List<*>
        } catch (t: Throwable) {
            EngineLog.w("EngineLaunch", "getCallbacks failed", t)
            null
        } ?: return
        EngineLog.d("EngineLaunch", "TXN seen with ${callbacks.size} callback(s)")
        for (item in callbacks) {
            if (item == null) continue
            if (item.javaClass.name != "android.app.servertransaction.LaunchActivityItem") continue
            swapLaunchItem(item)
        }
    }

    private fun swapLaunchItem(item: Any) {
        val cls = item.javaClass
        val intentField = try {
            cls.getDeclaredField("mIntent").apply { isAccessible = true }
        } catch (t: Throwable) {
            EngineLog.e("EngineLaunch", "mIntent field missing", t)
            return
        }
        val stubIntent = intentField.get(item) as? Intent ?: run {
            EngineLog.d("EngineLaunch", "swap: item intent is not an Intent — skipping")
            null
        } ?: return
        val token = stubIntent.getStringExtra(EXTRA_STUB_TOKEN) ?: run {
            EngineLog.d("EngineLaunch", "swap: launch item carries no stub token — skipping")
            null
        } ?: return
        val pending = pendings.remove(token) ?: run {
            EngineLog.d("EngineLaunch", "swap: token ${token.take(8)}… not in pendings — skipping")
            null
        } ?: return

        val realIntent = pending.realIntent
        realIntent.setExtrasClassLoader(pending.runtime.injected.classLoader)
        intentField.set(item, realIntent)

        for (fieldName in listOf("mActivityInfo", "mInfo")) {
            try {
                val f = cls.getDeclaredField(fieldName).apply { isAccessible = true }
                f.set(item, pending.activityInfo)
                break
            } catch (t: NoSuchFieldException) {
                // try next candidate name
            }
        }
        EngineLog.i(
            "EngineLaunch",
            "Routed stub launch to ${realIntent.component?.flattenToShortString()} " +
                "(instance ${pending.runtime.uuid})"
        )
    }

    // ---- Activity lifecycle tracking (via EngineInstrumentation) --------

    fun onPluginActivityCreated(activity: Activity) {
        // Key on the class loader: plugin contexts carry the host package
        // name as system identity, so activity.packageName is useless here.
        val pkg = classLoaderToPackage[activity.javaClass.classLoader] ?: return
        val runtime = runtimesByPackage[pkg] ?: return
        activitiesByPackage.getOrPut(pkg) { CopyOnWriteArraySet() }.add(activity)
        EngineLog.d("EngineLaunch", "Plugin activity created: ${activity.javaClass.name} (${runtime.uuid})")
    }

    fun onPluginActivityDestroyed(activity: Activity) {
        val pkg = classLoaderToPackage[activity.javaClass.classLoader] ?: return
        activitiesByPackage[pkg]?.remove(activity)
        EngineLog.d("EngineLaunch", "Plugin activity destroyed: $pkg (${remaining(pkg)} left)")
    }

    private fun remaining(pkg: String): Int = activitiesByPackage[pkg]?.size ?: 0

    // ---- State queries ---------------------------------------------------

    fun isRunning(uuid: String): Boolean {
        val runtime = runtimesByUuid[uuid] ?: return false
        return activitiesByPackage[runtime.spec.packageName]?.isNotEmpty() == true
    }

    fun runningPackages(): Set<String> =
        activitiesByPackage.filterValues { it.isNotEmpty() }.keys

    fun runtimeFor(uuid: String): InstanceRuntime? = runtimesByUuid[uuid]

    fun hasRuntimeForPackage(pkg: String): Boolean = runtimesByPackage.containsKey(pkg)

    /**
     * Gracefully finishes all live activities of the instance. Never kills
     * processes. Returns how many finish() calls were issued.
     */
    fun finishActivities(uuid: String): Int {
        val runtime = runtimesByUuid[uuid] ?: return 0
        val set = activitiesByPackage[runtime.spec.packageName] ?: return 0
        var count = 0
        for (activity in set.toList()) {
            try {
                activity.runOnUiThread { activity.finish() }
                count++
            } catch (t: Throwable) {
                EngineLog.w("EngineLaunch", "finish() failed for ${activity.javaClass.name}", t)
            }
        }
        return count
    }

    /** Drops the runtime (after engine uninstall). LoadedApk stays inert. */
    fun dropRuntime(uuid: String) {
        val runtime = runtimesByUuid.remove(uuid) ?: return
        runtimesByPackage.remove(runtime.spec.packageName)
        activitiesByPackage.remove(runtime.spec.packageName)
    }

    companion object {
        const val EXTRA_STUB_TOKEN = "com.advancedvirtualspace.STUB_TOKEN"
    }
}
