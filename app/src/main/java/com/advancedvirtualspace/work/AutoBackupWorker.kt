package com.advancedvirtualspace.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.advancedvirtualspace.core.backup.BackupHandle
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.notify.NotificationHelper
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.util.EngineLog
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Periodic auto-backup pass. Reads the current instance list via
 * [InstanceManager.instancesFlow] and backs every instance up
 * (kind SCHEDULED), reports each finished backup through a real system
 * notification, then enforces the retention policy.
 *
 * When auto-backup is disabled in the settings the worker still runs but
 * deliberately does a no-op and the periodic schedule itself is cancelled
 * separately by the UI. A failing instance never aborts the pass — the
 * remaining instances are still processed.
 */
@HiltWorker
class AutoBackupWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val instanceManager: InstanceManager,
    private val notifier: NotificationHelper,
    private val settings: SettingsRepository
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val current = try {
            settings.current()
        } catch (t: Throwable) {
            EngineLog.e(TAG, "cannot read settings; skipping auto backup pass", t)
            return@withContext Result.success()
        }
        if (!current.autoBackupEnabled) {
            EngineLog.i(TAG, "auto backup disabled; nothing to do")
            return@withContext Result.success()
        }

        val instances = try {
            instanceManager.instancesFlow().first()
        } catch (t: Throwable) {
            EngineLog.e(TAG, "cannot list instances for auto backup", t)
            return@withContext Result.success()
        }

        var failures = 0
        for (instance in instances) {
            var handle: BackupHandle? = null
            var failureMessage: String? = null
            try {
                val result = instanceManager.backupInstance(
                    instance.instanceId,
                    BackupKind.SCHEDULED
                )
                if (result.isSuccess) {
                    handle = result.getOrNull()
                } else {
                    failureMessage = result.exceptionOrNull()?.message ?: "unknown error"
                }
            } catch (t: Throwable) {
                EngineLog.e(TAG, "scheduled backup threw for ${instance.instanceId}", t)
                failureMessage = t.message ?: t.javaClass.simpleName
            }

            val success = handle != null
            val detail = if (success) {
                "scheduled backup completed (${handle?.entryCount ?: 0} entries)"
            } else {
                "scheduled backup failed: $failureMessage"
            }
            EngineLog.i(TAG, "auto backup of '${instance.displayName}': $detail")
            try {
                notifier.notifyBackupFinished(instance.displayName, success, detail)
            } catch (t: Throwable) {
                EngineLog.w(TAG, "backup notification failed", t)
            }
            if (!success) failures++
        }

        if (failures > 0) {
            EngineLog.w(TAG, "$failures of ${instances.size} scheduled backups failed")
        }

        try {
            instanceManager.enforceRetention()
        } catch (t: Throwable) {
            EngineLog.e(TAG, "retention enforcement failed", t)
        }

        Result.success()
    }

    companion object {
        const val UNIQUE_NAME = "avs_auto_backup"
        private const val TAG = "AutoBackupWorker"
    }
}
