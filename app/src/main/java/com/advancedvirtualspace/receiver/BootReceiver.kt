package com.advancedvirtualspace.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.advancedvirtualspace.work.StartupRecoveryWorker
import java.util.concurrent.TimeUnit

/**
 * After a reboot, no virtual instance is running anymore. The scheduled
 * [StartupRecoveryWorker] re-validates storage integrity and resyncs DB
 * state — instance data itself is untouched (reboots must never reset it).
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        WorkManager.getInstance(context).enqueueUniqueWork(
            StartupRecoveryWorker.UNIQUE_NAME,
            ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<StartupRecoveryWorker>()
                .setConstraints(
                    Constraints.Builder()
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .setInitialDelay(20, TimeUnit.SECONDS)
                .build()
        )
    }
}
