package com.advancedvirtualspace.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

class PackageReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val packageName = intent.data?.schemeSpecificPart ?: return
        when (intent.action) {
            Intent.ACTION_PACKAGE_ADDED, Intent.ACTION_PACKAGE_REPLACED -> {
                // A tracked app was installed or updated; instances may need a re-sync
            }
            Intent.ACTION_PACKAGE_REMOVED -> {
                // A tracked app was removed; instances become orphaned and are flagged
            }
        }
    }
}
