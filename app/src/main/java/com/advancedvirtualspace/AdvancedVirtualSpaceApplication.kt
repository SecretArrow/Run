package com.advancedvirtualspace

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.notify.NotificationHelper
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.virtualization.container.hooks.HiddenApiBypass
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltAndroidApp
class AdvancedVirtualSpaceApplication : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var notificationHelper: NotificationHelper

    @Inject
    lateinit var instanceManager: InstanceManager

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Chains the previous handler so the system crash flow still runs. */
    private val previousHandler = Thread.getDefaultUncaughtExceptionHandler()

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    override fun onCreate() {
        super.onCreate()
        // Before anything engine-related runs: note the compatibility policy.
        // With targetSdk 27 ART disables hidden-API enforcement process-wide,
        // so engines skip the exemption call OEM builds may reject.
        HiddenApiBypass.noteTargetSdk(applicationInfo.targetSdkVersion)
        notificationHelper.ensureChannels()

        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            // Best-effort engine log record; the process is dying anyway.
            runCatching {
                EngineLog.e("App", "Uncaught exception on ${thread.name}", throwable)
            }
            previousHandler?.uncaughtException(thread, throwable)
        }

        // Startup recovery pass: journals, integrity and DB state are checked
        // on every launch; nothing is deleted, only repaired or reported.
        appScope.launch {
            runCatching { instanceManager.startupRecovery() }
                .onFailure { EngineLog.e("App", "startup recovery failed", it) }
        }
    }
}
