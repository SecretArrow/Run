package com.advancedvirtualspace

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Drives the WHOLE Parallel Space home flow through the real UI, on the
 * real engine, with the probe app installed on the device by CI:
 *
 *   empty home -> "+" -> full-screen picker -> clone "AVS Engine Probe"
 *   -> clone card appears -> tap card (engine launch) -> long-press
 *   -> rename -> long-press -> delete -> empty home again.
 *
 * Regression net for the v2.1.x bug where cloning failed on real devices
 * ("Container (non-root) is not available") and for any future breakage
 * of the single-tap clone pipeline. Runs on API 30 and API 35 emulators.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class CloneFlowUiTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun home_fullCloneFlow_cloneLaunchRenameDelete() {
        val r = compose
        r.waitForIdle()

        // 1) Empty home state with the big + button.
        r.onNodeWithText("No clones yet").assertExists()

        // 2) The full-screen picker opens.
        r.onNodeWithContentDescription("Add app").performClick()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("AVS Engine Probe").fetchSemanticsNodes().isNotEmpty()
        }

        // 3) Tap the installed probe until the clone REALLY starts. On the
        //    slow TCG CI emulator an injected tap can land during a heavy
        //    recomposition and get lost; the "Cloning …" indicator is the
        //    proof that the handler ran, so retry the tap until it shows.
        var cloningShown = false
        for (attempt in 1..5) {
            r.onNodeWithText("AVS Engine Probe").performClick()
            try {
                r.waitUntil(20_000) {
                    r.onAllNodesWithText("Cloning AVS Engine Probe", substring = true)
                        .fetchSemanticsNodes().isNotEmpty()
                }
                cloningShown = true
                break
            } catch (e: ComposeTimeoutException) {
                // Tap lost to a recomposition — loop taps again.
            }
        }
        assertTrue("Tap on the probe never started a clone", cloningShown)

        // 4) On success the picker pops back and the home grid appears
        //    (its "+" card is labelled "Clone app").
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Clone app").fetchSemanticsNodes().isNotEmpty()
        }
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("AVS Engine Probe #", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 5) Tap the card -> the engine launches the clone (success snackbar).
        r.onNodeWithText("AVS Engine Probe #", substring = true).performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Opening AVS Engine Probe", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 6) Long-press the card -> manage dialog -> rename dialog.
        r.onNodeWithText("AVS Engine Probe #", substring = true)
            .performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Rename").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Rename").performClick()
        r.onNodeWithText("Rename clone").assertExists()
        r.onNode(hasSetTextAction()).performTextReplacement("Ui Probe Clone")
        r.onNodeWithText("Save").performClick()

        // 7) The card now shows the new name.
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Ui Probe Clone").fetchSemanticsNodes().isNotEmpty()
        }

        // 8) Long-press -> delete -> home returns to the empty state.
        r.onNodeWithText("Ui Probe Clone").performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        // The deleted snackbar keeps the name for a few seconds, so "gone"
        // means: after everything settled, the name no longer exists.
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Ui Probe Clone", substring = true)
                .fetchSemanticsNodes().isEmpty()
        }
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("No clones yet").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(true)
    }

    private companion object {
        const val TIMEOUT = 30_000L
        const val LONG_TIMEOUT = 180_000L
    }
}
