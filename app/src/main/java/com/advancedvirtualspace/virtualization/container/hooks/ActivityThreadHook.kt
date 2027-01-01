package com.advancedvirtualspace.virtualization.container.hooks

import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.PersistableBundle
import com.advancedvirtualspace.core.util.EngineLog

/**
 * Main-thread hook on ActivityThread.mH (EXECUTE_TRANSACTION) plus an
 * [EngineInstrumentation] that observes plugin activity lifecycles.
 */
/** ClientTransaction message id on ActivityThread's H handler (API 28+). */
private const val EXECUTE_TRANSACTION = 159

object ActivityThreadHook {

    @Volatile
    private var installed = false

    fun install(controller: EngineLaunchController): Boolean {
        // NOTE: intentionally NOT short-circuited on `installed` — the
        // E2E suite showed our callback/instrumentation get REPLACED again
        // by the test tooling after the first launch, so every launch
        // re-asserts (idempotent identity checks below).
        if (!HiddenApiBypass.exemptAll()) return false
        return try {
            val activityThreadClass = Class.forName("android.app.ActivityThread")
            val current = activityThreadClass
                .getDeclaredMethod("currentActivityThread")
                .apply { isAccessible = true }
                .invoke(null)

            // 1) Wrap the transaction handler callback.
            val hField = activityThreadClass.getDeclaredField("mH")
                .apply { isAccessible = true }
            val handler = hField.get(current) as Handler
            val callbackField = Handler::class.java.getDeclaredField("mCallback")
                .apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val previous = callbackField.get(handler) as? Handler.Callback
            if (previous !is EngineHCallback || previous.controller !== controller) {
                // Either a foreign callback, or OUR callback still holding a
                // STALE controller from a previous Hilt test graph (each test
                // class builds a fresh graph -> fresh @Singleton controller).
                // Unwrap so we never chain EngineHCallback over EngineHCallback.
                val underlying = (previous as? EngineHCallback)?.unwrap() ?: previous
                callbackField.set(handler, EngineHCallback(underlying, controller))
                EngineLog.w(
                    "ActivityThreadHook",
                    "H callback re-wrapped for THIS controller " +
                        "(previous was ${previous?.javaClass?.name})"
                )
            }

            // 2) Wrap instrumentation to track plugin activity lifecycles.
            //    The instrumented-test runner (or any app-level custom
            //    instrumentation) MUST be preserved: EngineInstrumentation
            //    is a delegating proxy, never a replacement — replacing
            //    the runner starved its activity-lifecycle feed and wedged
            //    ActivityScenario teardowns ("Activity never becomes
            //    DESTROYED").
            val instrumentationField = activityThreadClass
                .getDeclaredField("mInstrumentation")
                .apply { isAccessible = true }
            val currentInstrumentation =
                instrumentationField.get(current) as? Instrumentation
            if (currentInstrumentation !is EngineInstrumentation ||
                currentInstrumentation.controller !== controller
            ) {
                // Unwrap so we never chain proxy over proxy.
                val underlying =
                    (currentInstrumentation as? EngineInstrumentation)?.delegate
                        ?: currentInstrumentation
                instrumentationField.set(
                    current,
                    EngineInstrumentation(controller, underlying)
                )
            }

            installed = true
            EngineLog.i("ActivityThreadHook", "H callback + instrumentation installed")
            true
        } catch (t: Throwable) {
            EngineLog.e("ActivityThreadHook", "Install failed", t)
            false
        }
    }
}

/**
 * [Handler.Callback] that intercepts EXECUTE_TRANSACTION and lets the
 * controller swap stub launches back to real plugin launches. Identity
 * checkable (is EngineHCallback) so re-assertion never double-wraps.
 */
class EngineHCallback(
    private val previous: Handler.Callback?,
    val controller: EngineLaunchController
) : Handler.Callback {

    /** The callback underneath us (null if we are the first). */
    fun unwrap(): Handler.Callback? = previous

    override fun handleMessage(msg: android.os.Message): Boolean {
        if (msg.what == EXECUTE_TRANSACTION) {
            EngineLog.d("ActivityThreadHook", "EXECUTE_TRANSACTION delivered to our callback")
            try {
                controller.onClientTransaction(msg.obj)
            } catch (t: Throwable) {
                EngineLog.e("ActivityThreadHook", "Transaction swap failed", t)
            }
        }
        return previous?.handleMessage(msg) ?: false
    }
}

/**
 * Delegating [Instrumentation] proxy: notifies the controller about
 * plugin activity creation/destruction, then forwards EVERY call to the
 * instrumentation it replaced (the test runner in instrumented runs, the
 * default instrumentation in production). A bare replacement starves
 * the previous instrumentation's lifecycle feed.
 */
class EngineInstrumentation(
    val controller: EngineLaunchController,
    val delegate: Instrumentation? = null
) : Instrumentation() {

    private fun chain(call: Instrumentation.() -> Unit) {
        (delegate ?: this).call()
    }

    override fun callApplicationOnCreate(app: Application) {
        patchOpPackageName(app.baseContext)
        chain { callApplicationOnCreate(app) }
    }

    override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
        patchOpPackageName(activity.baseContext)
        controller.onPluginActivityCreated(activity)
        chain { callActivityOnCreate(activity, icicle) }
    }

    override fun callActivityOnCreate(
        activity: Activity,
        icicle: Bundle?,
        persistentState: PersistableBundle?
    ) {
        patchOpPackageName(activity.baseContext)
        controller.onPluginActivityCreated(activity)
        chain { callActivityOnCreate(activity, icicle, persistentState) }
    }

    override fun callActivityOnStart(activity: Activity) {
        chain { callActivityOnStart(activity) }
    }

    override fun callActivityOnResume(activity: Activity) {
        patchOpPackageName(activity.baseContext)
        chain { callActivityOnResume(activity) }
    }

    override fun callActivityOnPause(activity: Activity) {
        chain { callActivityOnPause(activity) }
    }

    override fun callActivityOnStop(activity: Activity) {
        chain { callActivityOnStop(activity) }
    }

    override fun callActivityOnRestart(activity: Activity) {
        chain { callActivityOnRestart(activity) }
    }

    override fun callActivityOnDestroy(activity: Activity) {
        controller.onPluginActivityDestroyed(activity)
        chain { callActivityOnDestroy(activity) }
    }

    override fun callActivityOnRestoreInstanceState(activity: Activity, savedInstanceState: Bundle) {
        chain { callActivityOnRestoreInstanceState(activity, savedInstanceState) }
    }

    override fun callActivityOnSaveInstanceState(activity: Activity, outState: Bundle) {
        chain { callActivityOnSaveInstanceState(activity, outState) }
    }

    override fun callActivityOnPostCreate(activity: Activity, savedInstanceState: Bundle?) {
        chain { callActivityOnPostCreate(activity, savedInstanceState) }
    }

    override fun callActivityOnPostCreate(
        activity: Activity,
        savedInstanceState: Bundle?,
        persistentState: PersistableBundle?
    ) {
        chain { callActivityOnPostCreate(activity, savedInstanceState, persistentState) }
    }

    override fun callActivityOnNewIntent(activity: Activity, intent: Intent) {
        chain { callActivityOnNewIntent(activity, intent) }
    }

    /**
     * Plugin contexts claim the plugin package as their op package name;
     * system services (SettingsProvider, AppOps) verify that package
     * against our uid and REJECT it because the plugin is deliberately not
     * installed (seen as a process crash inside PhoneWindow's settings
     * read). Re-point the op package name at the HOST package — the real,
     * installed identity of this uid — before any system call.
     */
    private fun patchOpPackageName(context: android.content.Context?) {
        if (context == null) return
        try {
            val f = context.javaClass.getDeclaredField("mOpPackageName")
                .apply { isAccessible = true }
            if (f.get(context) != controller.hostPackageName) {
                f.set(context, controller.hostPackageName)
            }
        } catch (t: Throwable) {
            EngineLog.d("ActivityThreadHook", "op-package patch skipped: ${t.message}")
        }
    }
}
