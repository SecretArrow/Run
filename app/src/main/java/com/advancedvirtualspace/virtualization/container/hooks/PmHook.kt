package com.advancedvirtualspace.virtualization.container.hooks

import android.content.pm.PackageInfo
import com.advancedvirtualspace.core.util.EngineLog
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/**
 * Replaces the ActivityThread PackageManager binder stub with a dynamic
 * proxy so PackageManager queries about UNINSTALLED plugin packages can be
 * answered in-process.
 *
 * Why this is required: LoadedApk.makeApplication() calls
 * initializeJavaContextClassLoader(), which asks the SYSTEM PackageManager
 * for the plugin package with MATCH_SYSTEM_ONLY. The plugin is deliberately
 * not installed, so the binder returns null — and API 29..31 framework code
 * dereferences that null PackageInfo unconditionally (NPE kills the whole
 * process). The proxy synthesizes a minimal PackageInfo for injected
 * packages only; every other query is delegated to the real binder
 * untouched, so the host app's PackageManager behavior is unchanged.
 */
object PmHook {

    @Volatile
    private var installed = false

    private var lastProxy: Any? = null
    private var lastController: EngineLaunchController? = null

    /** The REAL binder, captured on first install; never wrap proxies over proxies. */
    private var firstOriginal: Any? = null

    fun install(controller: EngineLaunchController): Boolean {
        if (!HiddenApiBypass.exemptAll()) return false
        return try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val field = activityThreadClass.getDeclaredField("sPackageManager")
                .apply { isAccessible = true }
            var original = field.get(null)
            if (original == null) {
                // Fresh process: force ActivityThread.getPackageManager() to
                // create the binder stub before wrapping it.
                activityThreadClass.getDeclaredMethod("getPackageManager")
                    .apply { isAccessible = true }.invoke(null)
                original = field.get(null)
            }
            original ?: throw IllegalStateException("sPackageManager could not be created")
            if (firstOriginal == null) firstOriginal = original
            // Re-assert: ours in place AND bound to THIS controller (fresh
            // Hilt test graphs create fresh controllers).
            if (original === lastProxy && lastController === controller) return true

            val iPmClass = Class.forName("android.content.pm.IPackageManager")
            val proxy = Proxy.newProxyInstance(
                iPmClass.classLoader,
                arrayOf(iPmClass),
                PmHandler(firstOriginal!!, controller)
            )
            field.set(null, proxy)
            lastProxy = proxy
            lastController = controller
            installed = true
            EngineLog.i("PmHook", "IPackageManager proxy installed")
            true
        } catch (t: Throwable) {
            EngineLog.e("PmHook", "Install failed", t)
            false
        }
    }

    private class PmHandler(
        private val original: Any,
        private val controller: EngineLaunchController
    ) : (Any, java.lang.reflect.Method, Array<Any?>?) -> Any? {
        override fun invoke(proxy: Any, method: java.lang.reflect.Method, args: Array<Any?>?): Any? {
            if (method.name == "getPackageInfo" && args != null && args.isNotEmpty() &&
                args[0] is String && controller.isInjectedPackage(args[0] as String)
            ) {
                EngineLog.d("PmHook", "Synthesized PackageInfo for plugin ${args[0]}")
                // sharedUserId stays null -> the framework takes the
                // non-shared java-context-loader branch for this package.
                return PackageInfo().apply { packageName = args[0] as String }
            }
            return try {
                method.invoke(original, *(args ?: arrayOfNulls<Any?>(0)))
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
    }
}
