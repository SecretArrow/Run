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
            val original = mInstanceField.get(singleton)
                ?: throw IllegalStateException("ATM singleton has no instance yet")
            if (original === lastProxy) return true  // re-assert: ours still in place

            val iAtmClass = Class.forName("android.app.IActivityTaskManager")
            val proxy = Proxy.newProxyInstance(
                atmClass.classLoader,
                arrayOf(iAtmClass),
                AtmHandler(original, controller)
            )
            mInstanceField.set(singleton, proxy)
            lastProxy = proxy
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
