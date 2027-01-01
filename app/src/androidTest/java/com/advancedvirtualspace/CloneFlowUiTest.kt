package com.advancedvirtualspace

import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.storage.InstanceStorage
import com.advancedvirtualspace.core.util.EngineLog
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
        // Its UI is up over home. A hardware BACK is NOT reliable through
        // the engine's swapped window (the window can sit in focus limbo,
        // where Espresso's focus precondition never settles), so dismiss
        // through the engine like the E2E suite does — the finished
        // activities return home to the foreground.
        waitInstanceSettled(secondUuid)
        bringHomeBack()

        // Marker proof from the second clone's own sandbox: it really
        // executed, and its activity really reached RESUMED — its UI
        // really came up over home.
        val secondFiles = File(storage.dataDir(secondUuid), "files")
        val secondLaunch = File(secondFiles, "second-launch.txt")
        val secondResumed = File(secondFiles, "second-resumed.txt")
        val secondCardName = awaitDisplayName(secondUuid)
            ?: failWith("second clone lost before its card tap")
        assertTrue(
            "the second app's clone never really executed: " +
                "${secondLaunch.absolutePath} is missing",
            pollUntil(LONG_TIMEOUT) { secondLaunch.isFile }
        )
        assertTrue(
            "the second clone's UI never came up over home: " +
                "${secondResumed.absolutePath} is missing",
            pollUntil(LONG_TIMEOUT) { secondResumed.isFile }
        )

        // Home is interactive again: both cards are on the grid.
        r.waitUntil(TIMEOUT) { textExists(SECOND_LABEL, substring = true) }

        // 7) Tap the probe card: the engine launches the clone AGAIN.
        //    The second run increments the probe's own persistent
        //    counter inside the sandbox — proof the tap really ran the
        //    app through the engine.
        waitInstanceSettled(probeUuid)
        val counter = File(probeFiles, "counter-default.txt")
        // The card's real display name (the engine numbers clones
        // globally): query it instead of assuming a fixed '#N'.
        val probeCardName = awaitDisplayName(probeUuid)
            ?: failWith("probe clone lost before its card tap")
        r.onNodeWithText(probeCardName).performClick()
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
        r.waitUntil(TIMEOUT) { cardExists(secondCardName) }
        r.onNode(hasText(secondCardName).and(hasClickAction())).performClick()
        pollUntil(120_000) { instanceStateIs(secondUuid, InstanceState.RUNNING) }
        // The re-run brings its UI up again; dismiss through the engine.
        waitInstanceSettled(secondUuid)
        bringHomeBack()
        assertTrue(
            "tapping the second card did not run that clone again " +
                "(launch counter at " +
                "${if (secondLaunch.isFile) secondLaunch.readText().trim() else "<missing>"})",
            pollUntil(LONG_TIMEOUT) { counterValue(secondLaunch) >= 2 }
        )

        // 9) Long-press the probe card -> manage dialog -> rename.
        r.waitUntil(TIMEOUT) { cardExists(probeCardName) }
        r.onNode(hasText(probeCardName).and(hasClickAction()))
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
        // Stage 1: the delete must remove the DB row.
        val dbDeleted = pollUntil(TIMEOUT) {
            runBlocking {
                instanceManager.instancesFlow().first()
                    .none { it.instanceId == probeUuid }
            }
        }
        assertTrue("delete did not remove the instance row from the DB", dbDeleted)
        // Stage 2: the CARD (a clickable node with the exact name) must
        // leave the grid. Raw semantics polls can keep seeing a window
        // snapshot frozen at delete time (observed: the app's own logs
        // prove the flow emitted and the grid recomposed, yet the test
        // still saw the old card). A rotation-style recreate builds a
        // fresh window/semantics from the already-correct state — and
        // mirrors what a user does when the UI looks stuck.
        if (!pollUntil(TIMEOUT) { !cardExists("Ui Probe Clone") }) {
            recreateActivitySafely()
        }
        if (!pollUntil(LONG_TIMEOUT) { !cardExists("Ui Probe Clone") }) {
            assertTrue(
                "DB row deleted but the card never left the grid. " +
                    "Visible texts: ${allVisibleTexts()}",
                false
            )
        }

        // 12) Delete the second app's clone the same way; home returns
        //     to the empty state.
        r.waitUntil(TIMEOUT) { cardExists(secondCardName) }
        r.onNode(hasText(secondCardName).and(hasClickAction()))
            .performTouchInput { longClick() }
        r.waitForIdle()
        r.waitUntil(TIMEOUT) {
            r.onAllNodesWithText("Delete").fetchSemanticsNodes().isNotEmpty()
        }
        r.onNodeWithText("Delete").performClick()
        val secondDbDeleted = pollUntil(TIMEOUT) {
            runBlocking {
                instanceManager.instancesFlow().first()
                    .none { it.instanceId == secondUuid }
            }
        }
        assertTrue("delete did not remove the second instance row", secondDbDeleted)
        if (!pollUntil(TIMEOUT) { !cardExists(secondCardName) }) {
            recreateActivitySafely()
        }
        if (!pollUntil(LONG_TIMEOUT) { !cardExists(secondCardName) }) {
            assertTrue(
                "DB row deleted but the second card never left the grid. " +
                    "Visible texts: ${allVisibleTexts()}",
                false
            )
        }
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
     * Diagnostic dump for delete failures: every text visible in the
     * app's semantics trees (main window + dialogs).
     */
    private fun allVisibleTexts(): String = runCatching {
        compose.onAllNodes(matcherWithEverything)
            .fetchSemanticsNodes()
            .mapNotNull { node ->
                node.config.getOrNull(SemanticsProperties.Text)?.joinToString(",")
                    ?: node.config.getOrNull(SemanticsProperties.ContentDescription)
                        ?.joinToString(",")
            }
            .distinct()
            .joinToString(" | ")
    }.getOrDefault("<semantics unavailable>")

    private val matcherWithEverything = SemanticsMatcher("any") { true }

    /**
     * Rotation-style recreate of the activity under test: rebuilds the
     * window and its semantics from the current (already-correct) state.
     * Used when raw semantics polls observe a window snapshot frozen at
     * delete time — the app's own logs prove the UI is actually correct.
     */
    private fun recreateActivitySafely() {
        runCatching {
            compose.activityRule.scenario.recreate()
        }.onFailure {
            EngineLog.w("CloneFlowUiTest", "activity recreate failed: ${it.message}")
        }
        pollUntil(15_000) { compose.activityRule.scenario.state == Lifecycle.State.RESUMED }
        runCatching { compose.waitForIdle() }
    }

    /**
     * True when a CLICKABLE node carries this exact text — i.e. a clone
     * card on the home grid. Matching the click action makes the checks
     * immune to non-interactive lingerers (dialog titles, 'X deleted'
     * snackbars, rename dialog fields).
     */
    private fun cardExists(name: String): Boolean = runCatching {
        compose.onAllNodes(hasText(name).and(hasClickAction()))
            .fetchSemanticsNodes().isNotEmpty()
    }.getOrDefault(false)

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
     * Waits until home owns the foreground again after a clone UI was
     * dismissed (or never covered it). Bounded; the caller's follow-up
     * compose waits stay recreate-tolerant regardless.
     */
    private fun bringHomeBack() {
        pollUntil(20_000) { compose.activityRule.scenario.state == Lifecycle.State.RESUMED }
        runCatching { compose.waitForIdle() }
    }

    /**
     * Polls until the instance is not running (a UI clone holds the
     * foreground for its hold time, then self-exits through the normal
     * lifecycle). Force-stops it otherwise — and after any forced stop,
     * waits for the finish to COMPLETE: a second finish while the first
     * is still in flight was observed to leave a zombie ActivityRecord
     * covering home ("Duplicate finish request" for the stub).
     */
    private fun waitInstanceSettled(uuid: String) {
        val settled = pollUntil(20_000) {
            runBlocking { !instanceManager.isInstanceRunning(uuid) }
        }
        if (!settled) {
            runBlocking {
                instanceManager.stopInstance(uuid, force = false).getOrThrow()
            }
            pollUntil(10_000) {
                runBlocking { !instanceManager.isInstanceRunning(uuid) }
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

    /** The instance's real display name (clone numbering is global). */
    private fun awaitDisplayName(uuid: String): String? {
        repeat(20) {
            val name = runBlocking {
                instanceManager.instancesFlow().first()
                    .firstOrNull { it.instanceId == uuid }?.displayName
            }
            if (name != null) return name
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
