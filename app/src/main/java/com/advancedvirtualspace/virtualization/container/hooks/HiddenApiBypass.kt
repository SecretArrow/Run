package com.advancedvirtualspace.virtualization.container.hooks

import com.advancedvirtualspace.core.util.EngineLog

/**
 * Lifting of the hidden-API reflection restrictions.
 *
 * Uses the meta-reflection trick: obtain Class.forName/getDeclaredMethod
 * through public reflection and call VMRuntime.setHiddenApiExemptions("L")
 * which exempts all hidden members for this process. Required for the
 * ActivityThread/IActivityTaskManager access the container engine needs.
 *
 * OEM-hardened builds (observed: ColorOS 15 / Android 15) reject the
 * setHiddenApiExemptions call outright with an empty exception, which used
 * to make the whole engine report "not available". The reliable escape is
 * the platform's own compatibility rule: ART disables hidden-API
 * enforcement PROCESS-WIDE for apps whose targetSdk is 27 or lower —
 * no exemption call needed on any device. The host therefore ships with
 * targetSdk 27 (see app/build.gradle.kts) and [exemptAll] short-circuits
 * to success when that policy applies.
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

    /**
     * The host's own targetSdkVersion, noted from Application.onCreate.
     * Conservative default: "unknown" keeps the legacy exemption call.
     */
    @Volatile
    private var hostTargetSdk: Int = Int.MAX_VALUE

    /** Called once at process start, before anything touches the engine. */
    fun noteTargetSdk(targetSdk: Int) {
        hostTargetSdk = targetSdk
    }

    /**
     * True when ART never enforces hidden-API restrictions on this
     * process — the documented pre-P compatibility policy.
     */
    private fun enforcementDisabled(): Boolean = hostTargetSdk <= 27

    /** Idempotent; returns true when exemptions are in place or unnecessary. */
    fun exemptAll(): Boolean {
        if (success) return true
        synchronized(this) {
            if (success) return true
            if (enforcementDisabled()) {
                success = true
                EngineLog.i(
                    "HiddenApi",
                    "Enforcement disabled by compatibility policy (targetSdk $hostTargetSdk)" +
                        " — no exemption call needed"
                )
                return true
            }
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
