package com.advancedvirtualspace

import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smoke test: launching [MainActivity] must not crash.
 *
 * Regression guard for the Hilt wiring bug where @HiltViewModel ViewModels were
 * requested through the default viewModel() factory instead of hiltViewModel(),
 * which crashed the Dashboard (the start destination) immediately on launch.
 *
 * Runs as a Hilt test: under HiltTestApplication the Hilt component only
 * exists while a HiltAndroidRule is active, and MainActivity resolves its
 * ViewModels through that component.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class AppLaunchSmokeTest {

    @get:Rule
    val hiltRule = HiltAndroidRule(this)

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun mainActivity_launches_and_survives_first_composition() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            instrumentation.waitForIdleSync()
            // Generous wait so the first Compose frame and Hilt ViewModel creation
            // definitely run — this is exactly where the app previously crashed.
            Thread.sleep(3000)
            instrumentation.waitForIdleSync()

            var alive = false
            scenario.onActivity { activity ->
                alive = !activity.isFinishing
            }
            assertTrue("MainActivity finished or crashed on launch", alive)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
        }
    }
}
