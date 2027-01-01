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
import androidx.lifecycle.Lifecycle
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.data.database.InstanceState
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import javax.inject.Inject

/**
 * Drives the WHOLE Parallel Space home flow through the real UI, on the
 * real engine, with real apps installed on the device by CI:
 *
 *   empty home -> "+" -> full-screen picker -> clone "AVS Engine Probe"
 *   -> clone card appears -> probe REALLY RUNS (marker file in the
 *   instance sandbox) -> clone a SECOND real app (e.g. Calculator)
 *   -> tap both cards (engine launches both clones)
 *   -> long-press -> rename -> long-press -> delete -> empty home again.
 *
 * Regression net for the v2.2.0 bug where tapping an app's NAME in the
 * picker did nothing (only the icon tile was clickable, so the tap was
 * swallowed — "cannot add app"), and for any future breakage of the
 * one-tap clone pipeline. Runs on API 30 and API 35 emulators.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class CloneFlowUiTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createAndroidComposeRule<MainActivity>()

    @Inject lateinit var instanceManager: InstanceManager
    @Inject lateinit var storage: InstanceStorage

    @Before
    fun setUp() {
        hiltRule.inject()
    }

    @Test
    fun home_cloneAndRunSeveralApps_launchRenameDelete() {
        val r = compose
        r.waitForIdle()

        // 0) Empty home state with the big + button.
        r.onNodeWithText("No clones yet").assertExists()

        // 1) "+" opens the full-screen picker and lists the probe.
        r.onNodeWithContentDescription("Add app").performClick()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText(PROBE_LABEL).fetchSemanticsNodes().isNotEmpty()
        }

        // 2) Tap the probe's NAME (the regression: the label under the
        //    icon must be part of the tap target). The picker only pops
        //    back after the whole clone pipeline finished.
        pickAppThroughUi(PROBE_LABEL)

        // 3) Home grid appears with the probe clone card.
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText(PROBE_LABEL, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }

        // 4) The clone REALLY ran inside its sandbox: the picker
        //    auto-launches the fresh clone best-effort, and the probe
        //    writes a marker file into the instance's redirected
        //    filesDir. Launch success claims are not trusted — the
        //    marker is the proof.
        val probeUuid = awaitInstanceUuid(PROBE_PKG)
            ?: failWith("probe clone never appeared in instancesFlow()")
        val probeFiles = File(storage.dataDir(probeUuid), "files")
        val marker = File(probeFiles, "marker-default.txt")
        assertTrue(
            "the cloned probe never really executed: ${marker.absolutePath} is missing",
            pollUntil(LONG_TIMEOUT) { marker.isFile }
        )

        // 5) Clone a SECOND real app — "several apps" must work, not
        //    just the probe. Prefer stable stock apps present on both
        //    CI emulator images (API 30 default and API 35 google_apis).
        r.onNodeWithText("Clone app").performClick()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Clone an app").fetchSemanticsNodes().isNotEmpty()
        }
        val secondLabel = findSecondAppLabel()
        pickAppThroughUi(secondLabel)

        // 6) Both cards exist. The picker auto-launched the second clone
        //    in the background; a real UI app stays in the foreground
        //    over home. Let that launch reach its end (bounded), then
        //    dismiss the clone's UI so the grid is interactive again.
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText(secondLabel, substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        val secondUuid = awaitInstanceUuidForLabel(secondLabel)
            ?: failWith("second clone ($secondLabel) never appeared in instancesFlow()")
        // The auto-launch pipeline runs AFTER the picker popped; give it
        // time to either bring the clone up (RUNNING) or fail silently.
        pollUntil(120_000) { instanceStateIs(secondUuid, InstanceState.RUNNING) }
        waitInstanceSettled(secondUuid)
        dismissCloneOverlayIfAny()

        // 7) Tap the probe card: the engine launches the clone AGAIN.
        //    The second run increments the probe's own persistent
        //    counter inside the sandbox — proof the tap really ran the
        //    app through the engine.
        waitInstanceSettled(probeUuid)
        dismissCloneOverlayIfAny()
        val counter = File(probeFiles, "counter-default.txt")
        r.onNodeWithText(PROBE_LABEL, substring = true).performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Opening $PROBE_LABEL", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(
            "tapping the probe card did not run the clone a second time " +
                "(counter at ${if (counter.isFile) counter.readText().trim() else "<missing>"}); " +
                "launch success was reported without real execution",
            pollUntil(LONG_TIMEOUT) {
                counter.isFile && (counter.readText().trim().toIntOrNull() ?: 0) >= 2
            }
        )

        // 8) Tap the second app's card: the engine launches it too
        //    (snackbar = launchInstance reported success), then close
        //    the clone's UI and return to home.
        waitInstanceSettled(secondUuid)
        r.onNodeWithText(secondLabel, substring = true).performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Opening $secondLabel", substring = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
        dismissCloneOverlayIfAny()

        // 9) Long-press the probe card -> manage dialog -> rename.
        r.onNodeWithText(PROBE_LABEL, substring = true)
            .performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Rename").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Rename").performClick()
        r.onNodeWithText("Rename clone").assertExists()
        r.onNode(hasSetTextAction()).performTextReplacement("Ui Probe Clone")
        r.onNodeWithText("Save").performClick()

        // 10) The card now shows the new name.
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Ui Probe Clone").fetchSemanticsNodes().isNotEmpty()
        }

        // 11) Delete the renamed probe clone: long-press -> Delete.
        r.onNodeWithText("Ui Probe Clone").performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText("Ui Probe Clone", substring = true)
                .fetchSemanticsNodes().isEmpty()
        }

        // 12) Delete the second app's clone the same way; home returns
        //     to the empty state.
        r.onNodeWithText(secondLabel, substring = true)
            .performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        r.waitUntil(LONG_TIMEOUT) {
            r.onAllNodesWithText(secondLabel, substring = true)
                .fetchSemanticsNodes().isEmpty()
        }
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("No clones yet").fetchSemanticsNodes().isNotEmpty()
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /**
     * Taps the app's LABEL in the picker and retries while the picker is
     * still showing. Success = the picker popped, which only happens after
     * the whole clone pipeline (import + create) finished — no transient
     * "Cloning…" indicator needed, so even a very fast clone is caught.
     */
    private fun pickAppThroughUi(label: String) {
        val r = compose
        for (attempt in 1..5) {
            try {
                r.onNodeWithText(label).performClick()
            } catch (e: AssertionError) {
                // The picker already left the screen mid-retry — flow done.
                if (r.onAllNodesWithText("Clone an app").fetchSemanticsNodes().isEmpty()) {
                    return
                }
                throw e
            }
            try {
                r.waitUntil(LONG_TIMEOUT) {
                    // The picker's top-bar title is gone once we're home.
                    r.onAllNodesWithText("Clone an app").fetchSemanticsNodes().isEmpty()
                }
                return
            } catch (e: ComposeTimeoutException) {
                // Tap lost / clone failed with an error snackbar — tap again.
            }
        }
        failWith("tapping '$label' in the picker never produced a clone")
    }

    /**
     * The first stock app visible in the picker that we are willing to
     * clone and run as the second app. Stable across API 30 default and
     * API 35 google_apis CI images. Waits for the picker's app list to
     * actually load before deciding (the list streams in asynchronously
     * after the screen renders).
     */
    private fun findSecondAppLabel(): String {
        val r = compose
        r.waitUntil(TIMEOUT) {
            SECOND_APP_CANDIDATES.any { candidate ->
                r.onAllNodesWithText(candidate).fetchSemanticsNodes().isNotEmpty()
            }
        }
        for (label in SECOND_APP_CANDIDATES) {
            if (r.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()) {
                return label
            }
        }
        failWith(
            "none of $SECOND_APP_CANDIDATES is installed on this image — " +
                "cannot test cloning a second real app"
        )
    }

    /**
     * The engine launches clone UIs over home. If anything covers
     * MainActivity (its scenario state is below RESUMED), press BACK
     * until home owns the screen again. Does nothing when home is on
     * top (e.g. the probe clone has no visible UI and finishes at once).
     */
    private fun dismissCloneOverlayIfAny() {
        val scenario = compose.activityRule.scenario
        var attempts = 0
        while (attempts < 5 && scenario.state != Lifecycle.State.RESUMED) {
            Espresso.pressBack()
            pollUntil(5_000) { scenario.state == Lifecycle.State.RESUMED }
            attempts++
        }
    }

    /** Polls until the instance is not running; force-stops it otherwise. */
    private fun waitInstanceSettled(uuid: String) {
        val settled = pollUntil(20_000) {
            runBlocking { !instanceManager.isInstanceRunning(uuid) }
        }
        if (!settled) {
            runBlocking {
                instanceManager.stopInstance(uuid, force = false).getOrThrow()
            }
        }
    }

    private fun instanceStateIs(uuid: String, wanted: InstanceState): Boolean =
        runBlocking {
            instanceManager.instancesFlow().first()
                .firstOrNull { it.instanceId == uuid }?.state == wanted
        }

    private fun awaitInstanceUuid(pkg: String): String? {
        repeat(20) {
            val uuid = runBlocking {
                instanceManager.instancesFlow().first()
                    .firstOrNull { it.appId == pkg }?.instanceId
            }
            if (uuid != null) return uuid
            Thread.sleep(500)
        }
        return null
    }

    /** Looks up the instance row whose display name starts with [prefix]. */
    private fun awaitInstanceUuidForLabel(prefix: String): String? {
        repeat(20) {
            val uuid = runBlocking {
                instanceManager.instancesFlow().first()
                    .firstOrNull { it.displayName.startsWith(prefix) }?.instanceId
            }
            if (uuid != null) return uuid
            Thread.sleep(500)
        }
        return null
    }

    /** Bounded poll on the instrumentation thread (no compose semantics). */
    private fun pollUntil(timeoutMs: Long, cond: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cond()) return true
            Thread.sleep(250)
        }
        return cond()
    }

    private fun failWith(message: String): Nothing {
        org.junit.Assert.fail(message)
        throw IllegalStateException("unreachable")
    }

    private companion object {
        const val PROBE_PKG = "com.advancedvirtualspace.probe"
        const val PROBE_LABEL = "AVS Engine Probe"
        val SECOND_APP_CANDIDATES =
            listOf("Calculator", "Clock", "Calendar", "Camera")
        const val TIMEOUT = 30_000L
        const val LONG_TIMEOUT = 180_000L
    }
}
