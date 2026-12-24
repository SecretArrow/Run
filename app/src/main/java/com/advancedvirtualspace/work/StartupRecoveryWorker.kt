package com.advancedvirtualspace.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.notify.NotificationHelper
import com.advancedvirtualspace.core.recovery.RecoverySummary
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Runs the startup recovery pass outside the main process start path
 * (boot, or app re-entry after a crash). Reports the outcome through a
 * real system notification when something needed repair.
 */
@HiltWorker
class StartupRecoveryWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val instanceManager: InstanceManager,
    private val notifier: NotificationHelper
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val summary: RecoverySummary? = try {
            instanceManager.startupRecovery()
        } catch (t: Throwable) {
            null
        }
        if (summary != null && (summary.repaired > 0 || summary.restoredFromBackup > 0 || summary.problems.isNotEmpty())) {
            val text = "Checked ${summary.checked}, repaired ${summary.repaired}, " +
                "restored ${summary.restoredFromBackup}, untouched ${summary.untouched}" +
                if (summary.problems.isNotEmpty()) {
                    "; problems: ${summary.problems.take(3).joinToString()}"
                } else ""
            notifier.notifyRecoveryFinished(text)
        }
        Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "avs_startup_recovery"
    }
}
