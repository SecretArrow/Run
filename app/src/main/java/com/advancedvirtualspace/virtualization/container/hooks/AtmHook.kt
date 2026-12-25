package com.advancedvirtualspace.virtualization.container.hooks

import android.content.Intent
import com.advancedvirtualspace.core.util.EngineLog
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Replaces the ActivityTaskManager binder stub with a dynamic proxy so
 * every startActivity* call from this process can be inspected.
 *
 * Only launches targeting an injected plugin package are rewritten to the
 * [StubActivity]; everything else (including the whole host UI) passes
 * through untouched to the original binder object.
 */
object AtmHook {

    @Volatile
    private var installed = false

    private var lastProxy: Any? = null
    private var lastController: EngineLaunchController? = null

    /** The REAL binder, captured on first install; never wrap proxies over proxies. */
    private var firstOriginal: Any? = null

    fun install(controller: EngineLaunchController): Boolean {
        if (!HiddenApiBypass.exemptAll()) return false
        return try {
            val atmClass = Class.forName("android.app.ActivityTaskManager")
            val singletonField = atmClass
                .getDeclaredField("IActivityTaskManagerSingleton")
                .apply { isAccessible = true }
            val singleton = singletonField.get(null)
                ?: throw IllegalStateException("IActivityTaskManagerSingleton is null")

            val singletonClass = Class.forName("android.util.Singleton")
            val mInstanceField = singletonClass.getDeclaredField("mInstance")
                .apply { isAccessible = true }
            var original = mInstanceField.get(singleton)
            if (original == null) {
                // Fresh process (restart tests): nothing has asked the ATM
                // singleton yet, so mInstance is still null. Force creation —
                // Singleton.get() resolves the binder itself.
                singletonClass.getDeclaredMethod("get").apply { isAccessible = true }
                    .invoke(singleton)
                original = mInstanceField.get(singleton)
            }
            original ?: throw IllegalStateException("ATM singleton could not be created")
            if (firstOriginal == null) firstOriginal = original
            // Re-assert: ours in place AND bound to THIS controller. Each Hilt
            // test class builds a fresh graph -> fresh controller, so identity
            // must include the controller, not just the proxy.
            if (original === lastProxy && lastController === controller) return true

            val iAtmClass = Class.forName("android.app.IActivityTaskManager")
            val proxy = Proxy.newProxyInstance(
                atmClass.classLoader,
                arrayOf(iAtmClass),
                AtmHandler(firstOriginal!!, controller)
            )
            mInstanceField.set(singleton, proxy)
            lastProxy = proxy
            lastController = controller
            installed = true
            EngineLog.i("AtmHook", "IActivityTaskManager proxy installed")
            true
        } catch (t: Throwable) {
            EngineLog.e("AtmHook", "Install failed", t)
            false
        }
    }

    private class AtmHandler(
        private val original: Any,
        private val controller: EngineLaunchController
    ) : InvocationHandler {

        override fun invoke(proxy: Any, method: Method, args: Array<Any?>?): Any? {
            val params = args ?: arrayOfNulls<Any?>(0)
            val name = method.name
            if (name.startsWith("startActivity")) {
                // Any startActivity variant that carries an Intent argument.
                var redirect: Intent? = null
                for (i in params.indices) {
                    val candidate = params[i]
                    if (candidate is android.content.Intent) {
                        val stub = controller.interceptStartActivity(candidate)
                        if (stub != null) {
                            params[i] = stub
                            redirect = stub
                        }
                        break
                    }
                }
                if (redirect != null) {
                    EngineLog.d(
                        "AtmHook",
                        "Redirected ${name} -> ${redirect.component?.flattenToShortString()}"
                    )
                }
            }
            return try {
                method.invoke(original, *params)
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
    }
}
