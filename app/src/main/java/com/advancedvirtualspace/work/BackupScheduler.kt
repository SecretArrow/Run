package com.advancedvirtualspace.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.advancedvirtualspace.core.util.EngineLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns the periodic auto-backup work schedule. [schedule] (re)registers the
 * [AutoBackupWorker] unique periodic work under [AutoBackupWorker.UNIQUE_NAME]
 * using [ExistingPeriodicWorkPolicy.UPDATE] so an already-queued schedule is
 * updated in place instead of duplicated. [schedule] with
 * `enabled = false` cancels the unique work instead of rescheduling.
 *
 * Intervals are clamped to 1..168 hours; the work only runs when the battery
 * is not low and storage is not low.
 */
@Singleton
class BackupScheduler @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun schedule(intervalHours: Int, enabled: Boolean) {
        if (!enabled) {
            cancel()
            return
        }
        val hours = intervalHours.coerceIn(MIN_INTERVAL_HOURS, MAX_INTERVAL_HOURS)
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(hours.toLong(), TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiresBatteryNotLow(true)
                    .setRequiresStorageNotLow(true)
                    .build()
            )
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            AutoBackupWorker.UNIQUE_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
        EngineLog.i(TAG, "auto backup scheduled every $hours hours")
    }

    fun cancel() {
        WorkManager.getInstance(context).cancelUniqueWork(AutoBackupWorker.UNIQUE_NAME)
        EngineLog.i(TAG, "auto backup cancelled")
    }

    companion object {
        private const val TAG = "Backup"
        private const val MIN_INTERVAL_HOURS = 1
        private const val MAX_INTERVAL_HOURS = 168
    }
}
