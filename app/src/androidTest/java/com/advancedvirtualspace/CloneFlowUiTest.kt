package com.advancedvirtualspace

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTextContaining
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodes
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNode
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
 *   empty home -> "+" -> installed-app picker -> clone "AVS Engine Probe"
 *   -> clone card appears -> tap card (engine launch) -> long-press
 *   -> rename -> long-press -> delete -> empty home again.
 *
 * This is the regression net for the v2.1.x bug where cloning failed on
 * real devices ("Container (non-root) is not available") and for any
 * future breakage of the single-tap clone pipeline.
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

        // 2) Open the installed-app picker.
        r.onNodeWithContentDescription("Add app").performClick()
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("AVS Engine Probe").fetchSemanticsNodes().isNotEmpty()
        }

        // 3) One tap on the installed probe = clone + launch.
        r.onNodeWithText("AVS Engine Probe").performClick()

        // The sheet closes and the grid (with its "+" card) replaces the
        // empty state once the clone exists.
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Clone app").fetchSemanticsNodes().isNotEmpty()
        }

        // 4) The clone card exists; display names carry a " #N" suffix.
        r.waitUntil(TIMEOUT) {
            r.onAllNodes(hasTextContaining("AVS Engine Probe #")).fetchSemanticsNodes().isNotEmpty()
        }

        // 5) Tap the card -> the engine launches the clone (success snackbar).
        r.onNode(hasTextContaining("AVS Engine Probe #")).performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodes(hasTextContaining("Opening AVS Engine Probe"))
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 6) Long-press the card -> manage sheet -> rename dialog.
        r.onNode(hasTextContaining("AVS Engine Probe #")).performTouchInput { longClick() }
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
            r.onAllNodes(hasTextContaining("Ui Probe Clone")).fetchSemanticsNodes().isEmpty()
        }
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("No clones yet").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(true)
    }

    private companion object {
        const val TIMEOUT = 30_000L
        const val LONG_TIMEOUT = 90_000L
    }
}
