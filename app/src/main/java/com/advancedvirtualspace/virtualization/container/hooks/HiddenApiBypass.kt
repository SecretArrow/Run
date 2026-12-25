package com.advancedvirtualspace.virtualization.container.hooks

import com.advancedvirtualspace.core.util.EngineLog

/**
 * Lifting of the hidden-API reflection restrictions.
 *
 * Uses the meta-reflection trick: obtain Class.forName/getDeclaredMethod
 * through public reflection and call VMRuntime.setHiddenApiExemptions("L")
 * which exempts all hidden members for this process. Required for the
 * ActivityThread/IActivityTaskManager access the container engine needs.
 */
object HiddenApiBypass {

    @Volatile
    private var attempted = false

    @Volatile
    private var success = false

    /** The failure that made the last exemption attempt fail, for UI/test diagnostics. */
    @Volatile
    var lastError: Throwable? = null
        private set

    /** Idempotent; returns true when exemptions are in place. */
    fun exemptAll(): Boolean {
        if (success) return true
        synchronized(this) {
            if (success) return true
            if (attempted) return false
            attempted = true
            success = try {
                val forName = Class::class.java
                    .getDeclaredMethod("forName", String::class.java)
                val classArrayParam = arrayOf<Class<*>>()::class.java
                val getDeclaredMethod = Class::class.java.getDeclaredMethod(
                    "getDeclaredMethod",
                    String::class.java,
                    classArrayParam
                )

                val vmRuntimeClass = forName.invoke(null, "dalvik.system.VMRuntime") as Class<*>
                val getRuntime = getDeclaredMethod.invoke(
                    vmRuntimeClass, "getRuntime", null
                ) as java.lang.reflect.Method
                val setHiddenApiExemptions = getDeclaredMethod.invoke(
                    vmRuntimeClass,
                    "setHiddenApiExemptions",
                    arrayOf(arrayOf<String>()::class.java)
                ) as java.lang.reflect.Method

                val vmRuntime = getRuntime.invoke(null)
                setHiddenApiExemptions.invoke(vmRuntime, arrayOf("L"))
                EngineLog.i("HiddenApi", "Hidden API exemptions installed")
                true
            } catch (t: Throwable) {
                lastError = t
                EngineLog.e("HiddenApi", "Failed to exempt hidden APIs — engine will be unavailable", t)
                false
            }
        }
        return success
    }
}
