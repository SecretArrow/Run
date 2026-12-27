package com.advancedvirtualspace.core.library

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Lists the user's installed, launchable apps for the clone picker
 * (the Parallel Space "+" flow). Icons are resolved by the UI layer from
 * the package name, so this source only carries cheap, parcelable data.
 */
@Singleton
class InstalledAppsSource @Inject constructor(
    @ApplicationContext private val context: Context
) {

    data class InstalledApp(
        val packageName: String,
        val label: String
    )

    /** Launchable apps, alphabetically, excluding the host itself. */
    fun launchableApps(): List<InstalledApp> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(launcher, 0)
            .asSequence()
            .mapNotNull { it.activityInfo?.applicationInfo }
            .map { ai -> InstalledApp(ai.packageName, ai.loadLabel(pm).toString()) }
            .filter { it.packageName != context.packageName }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
            .toList()
    }
}
