package com.advancedvirtualspace.core.notify

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.advancedvirtualspace.R
import com.advancedvirtualspace.core.util.EngineLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Posts real Android system notifications (no snackbars, no toast text) for
 * background results: backups and recovery.
 */
@Singleton
class NotificationHelper @Inject constructor(
    @ApplicationContext private val context: Context
) {

    private val manager = NotificationManagerCompat.from(context)

    fun ensureChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channels = listOf(
            NotificationChannel(
                CHANNEL_BACKUP,
                context.getString(R.string.channel_backup_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.channel_backup_desc)
            },
            NotificationChannel(
                CHANNEL_RECOVERY,
                context.getString(R.string.channel_recovery_name),
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = context.getString(R.string.channel_recovery_desc)
            }
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        channels.forEach { nm.createNotificationChannel(it) }
    }

    fun canPost(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    fun notifyBackupFinished(instanceName: String, success: Boolean, detail: String) {
        post(
            channel = CHANNEL_BACKUP,
            id = NOTIFICATION_ID_BACKUP,
            title = if (success) {
                context.getString(R.string.notif_backup_done_title)
            } else {
                context.getString(R.string.notif_backup_failed_title)
            },
            text = "$instanceName — $detail"
        )
    }

    fun notifyRecoveryFinished(summary: String) {
        post(
            channel = CHANNEL_RECOVERY,
            id = NOTIFICATION_ID_RECOVERY,
            title = context.getString(R.string.notif_recovery_title),
            text = summary
        )
    }

    private fun post(channel: String, id: Int, title: String, text: String) {
        if (!canPost()) {
            EngineLog.w("Notify", "Notification skipped (no permission)")
            return
        }
        ensureChannels()
        val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pending = intent?.let {
            PendingIntent.getActivity(
                context, id, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        try {
            manager.notify(id, notification)
        } catch (se: SecurityException) {
            EngineLog.w("Notify", "notify failed", se)
        }
    }

    companion object {
        const val CHANNEL_BACKUP = "avs_backup"
        const val CHANNEL_RECOVERY = "avs_recovery"
        const val NOTIFICATION_ID_BACKUP = 2001
        const val NOTIFICATION_ID_RECOVERY = 2002
    }
}
