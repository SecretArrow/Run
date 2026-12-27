package com.advancedvirtualspace.core.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Regression guard for the v2.1.0 bug: the clone picker listed NOTHING on
 * real phones because the manifest lacked the <queries> MAIN/LAUNCHER
 * declaration, so Android 11+ package visibility filtered every other app
 * out of queryIntentActivities. The CI emulator runs API 30, where the same
 * filter applies: without the <queries> element this test fails; with it,
 * the picker must list the emulator's built-in launchable apps.
 */
@RunWith(AndroidJUnit4::class)
class InstalledAppsSourceTest {

    @Test
    fun launchableApps_listsInstalledApps_notEmpty() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val apps = InstalledAppsSource(context).launchableApps()

        assertTrue(
            "No launchable apps listed — package visibility filtered everything; " +
                "check the <queries> MAIN/LAUNCHER declaration in AndroidManifest.xml",
            apps.isNotEmpty()
        )
        assertTrue(
            "The host app must never list itself as cloneable",
            apps.none { it.packageName == context.packageName }
        )
    }
}
