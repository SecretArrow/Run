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
import org.junit.After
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

    @After
    fun tearDown() {
        // Best-effort: a failure mid-flow must never leave a clone's UI
        // covering home (that also wedges the shared scenario teardown)
        // nor leave sandbox state for later test classes.
        runBlocking {
            val leftovers = instanceManager.instancesFlow().first().filter {
                it.appId == PROBE_PKG || it.appId == SECOND_PKG
            }
            for (row in leftovers) {
                runCatching { instanceManager.stopInstance(row.instanceId, force = false) }
                runCatching { instanceManager.deleteInstance(row.instanceId) }
                runCatching { instanceManager.purgeInstance(row.instanceId) }
                runCatching { storage.deleteInstanceTree(row.instanceId) }
            }
        }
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

        // 5) Clone a SECOND real app with a real, visible UI. CI
        //    installs the dedicated "AVS Second Probe" alongside the
        //    first probe. (Stock system apps are not usable here: e.g.
        //    Clock queries its own non-exported provider from inside
        //    our host process and crashes it.) Several apps must clone
        //    and run, not just the probe.
        r.onNodeWithText("Clone app").performClick()
        // This wait also proves the picker's app list streamed in.
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText(SECOND_LABEL).fetchSemanticsNodes().isNotEmpty()
        }
        pickAppThroughUi(SECOND_LABEL)
        // 6) The second clone exists and the picker auto-launched it in
        //    the background; its UI is in the foreground OVER home, so
        //    compose queries against home are unavailable until it is
        //    dismissed. Use non-compose signals (instance state, files)
        //    first, bring home back, and only then query the UI.
        val secondUuid = awaitInstanceUuid(SECOND_PKG)
            ?: failWith("second clone never appeared in instancesFlow()")
        pollUntil(120_000) { instanceStateIs(secondUuid, InstanceState.RUNNING) }
        // Dismiss it the way a user does (BACK) — the clone itself
        // records that press, proving its UI really came up. NOTE: the
        // scenario state is an UNRELIABLE coverage signal here (the
        // engine's activity hooks keep reporting RESUMED even while a
        // clone covers home, and engine launches can even recreate the
        // host activity) — drive the dismissal off the ENGINE's own
        // running-instance truth instead.
        dismissCloneOverlayIfAny(secondUuid)
        waitInstanceSettled(secondUuid)

        // Marker proof from the second clone's own sandbox: it really
        // executed, and it really received the BACK dismissal (only a
        // foreground activity can be BACK-pressed).
        val secondFiles = File(storage.dataDir(secondUuid), "files")
        val secondLaunch = File(secondFiles, "second-launch.txt")
        val secondBack = File(secondFiles, "second-back.txt")
        assertTrue(
            "the second app's clone never really executed: " +
                "${secondLaunch.absolutePath} is missing",
            pollUntil(LONG_TIMEOUT) { secondLaunch.isFile }
        )
        assertTrue(
            "the second clone's UI never received the BACK dismissal: " +
                "${secondBack.absolutePath} is missing",
            pollUntil(LONG_TIMEOUT) { secondBack.isFile }
        )

        // Home is interactive again: both cards are on the grid.
        r.waitUntil(TIMEOUT) { textExists(SECOND_LABEL, substring = true) }

        // 7) Tap the probe card: the engine launches the clone AGAIN.
        //    The second run increments the probe's own persistent
        //    counter inside the sandbox — proof the tap really ran the
        //    app through the engine.
        waitInstanceSettled(probeUuid)
        val counter = File(probeFiles, "counter-default.txt")
        r.onNodeWithText(PROBE_LABEL, substring = true).performClick()
        // Engine launches can transiently recreate the host activity
        // (compose hierarchy gone for a moment): poll tolerantly.
        r.waitUntil(LONG_TIMEOUT) { textExists("Opening $PROBE_LABEL", substring = true) }
        assertTrue(
            "tapping the probe card did not run the clone a second time " +
                "(counter at ${if (counter.isFile) counter.readText().trim() else "<missing>"}); " +
                "launch success was reported without real execution",
            pollUntil(LONG_TIMEOUT) { counterValue(counter) >= 2 }
        )

        // 8) Tap the second app's card: the engine launches it AGAIN
        //    and its UI comes up over home. While home is covered, the
        //    compose hierarchy of the test activity may be unavailable,
        //    so drive this phase on non-compose signals: wait until the
        //    engine reports the clone RUNNING, dismiss its UI, then
        //    prove the second real run by the sandbox launch counter.
        waitInstanceSettled(secondUuid)
        r.waitUntil(TIMEOUT) { textExists(SECOND_LABEL, substring = true) }
        r.onNodeWithText(SECOND_LABEL, substring = true).performClick()
        pollUntil(120_000) { instanceStateIs(secondUuid, InstanceState.RUNNING) }
        dismissCloneOverlayIfAny(secondUuid)
        waitInstanceSettled(secondUuid)
        assertTrue(
            "tapping the second card did not run that clone again " +
                "(launch counter at " +
                "${if (secondLaunch.isFile) secondLaunch.readText().trim() else "<missing>"})",
            pollUntil(LONG_TIMEOUT) { counterValue(secondLaunch) >= 2 }
        )

        // 9) Long-press the probe card -> manage dialog -> rename.
        r.waitUntil(TIMEOUT) { textExists(PROBE_LABEL, substring = true) }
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
        r.waitUntil(TIMEOUT) { textExists("Ui Probe Clone") }

        // 11) Delete the renamed probe clone: long-press -> Delete.
        r.onNodeWithText("Ui Probe Clone").performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        r.waitUntil(LONG_TIMEOUT) { !textExists("Ui Probe Clone", substring = true) }

        // 12) Delete the second app's clone the same way; home returns
        //     to the empty state.
        r.waitUntil(TIMEOUT) { textExists(SECOND_LABEL, substring = true) }
        r.onNodeWithText(SECOND_LABEL, substring = true)
            .performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        r.waitUntil(LONG_TIMEOUT) { !textExists(SECOND_LABEL, substring = true) }
        r.waitUntil(TIMEOUT) { textExists("No clones yet") }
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
                if (pickerIsGone()) return
                throw e
            } catch (e: IllegalStateException) {
                // "No compose hierarchies": a clone's UI is covering home.
                // That can only happen after the picker popped — done.
                if (pickerIsGone()) return
                throw e
            }
            try {
                r.waitUntil(LONG_TIMEOUT) { pickerIsGone() }
                return
            } catch (e: ComposeTimeoutException) {
                // Tap lost / clone failed with an error snackbar — tap again.
            }
        }
        failWith("tapping '$label' in the picker never produced a clone")
    }

    /**
     * The picker is gone once its top-bar title left the screen. While a
     * clone's UI covers home, the test activity's compose hierarchy can
     * be transiently unavailable — that also means the picker is gone.
     */
    private fun pickerIsGone(): Boolean = runCatching {
        compose.onAllNodesWithText("Clone an app").fetchSemanticsNodes().isEmpty()
    }.getOrDefault(true)

    /**
     * Recreate-tolerant text probe for waitUntil conditions: a false
     * result while the compose hierarchy is transiently unavailable just
     * means "not (yet)" — the poller will retry.
     */
    private fun textExists(text: String, substring: Boolean = false): Boolean =
        runCatching {
            if (substring) {
                compose.onAllNodesWithText(text, substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            } else {
                compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
            }
        }.getOrDefault(false)

    /**
     * Dismisses a running clone's UI the way a user does: BACK. Driven
     * off the ENGINE's running-instance truth, not the activity
     * scenario: the engine's hooks make the scenario state an
     * unreliable coverage signal (it can read RESUMED even while a
     * clone covers home). BACK is only injected while the clone's
     * activity really exists, so a resumed home is never back-pressed.
     * A UI app that swallows BACK falls back to an engine stop.
     */
    private fun dismissCloneOverlayIfAny(uuid: String) {
        var attempts = 0
        while (attempts < 4 && runBlocking { instanceManager.isInstanceRunning(uuid) }) {
            Espresso.pressBack()
            if (pollUntil(5_000) { !runBlocking { instanceManager.isInstanceRunning(uuid) } }) {
                break
            }
            attempts++
        }
        if (runBlocking { instanceManager.isInstanceRunning(uuid) }) {
            runBlocking { instanceManager.stopInstance(uuid, force = false).getOrThrow() }
        }
        pollUntil(5_000) { compose.activityRule.scenario.state == Lifecycle.State.RESUMED }
        runCatching { compose.waitForIdle() }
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

    /** Reads "name=N"-style probe counter files. */
    private fun counterValue(f: File): Int =
        if (f.isFile) f.readText().substringAfterLast('=').trim().toIntOrNull() ?: 0 else 0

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
        const val SECOND_PKG = "com.advancedvirtualspace.probe2"
        const val SECOND_LABEL = "AVS Second Probe"
        const val TIMEOUT = 30_000L
        const val LONG_TIMEOUT = 180_000L
    }
}
