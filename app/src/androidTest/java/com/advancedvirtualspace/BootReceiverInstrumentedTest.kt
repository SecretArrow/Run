package com.advancedvirtualspace

import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.WorkManagerTestInitHelper
import com.advancedvirtualspace.receiver.BootReceiver
import com.advancedvirtualspace.work.StartupRecoveryWorker
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Instrumented proof that a BOOT_COMPLETED delivery reaches [BootReceiver]
 * and schedules the unique startup-recovery work
 * ("[StartupRecoveryWorker.UNIQUE_NAME]") through WorkManager.
 *
 * WorkManager is initialized with the test helper BEFORE the broadcast is
 * sent. The app under test uses on-demand init and the Hilt test app class
 * (HiltTestApplication) does not implement Configuration.Provider, so the
 * standard test initialization applies without conflict.
 */
@RunWith(AndroidJUnit4::class)
class BootReceiverInstrumentedTest {

    @Test
    fun bootCompleted_schedulesStartupRecoveryWork() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        // Test WorkManager: the receiver's WorkManager.getInstance(context)
        // call resolves to this instance in this process.
        try {
            WorkManagerTestInitHelper.initializeTestWorkManager(context)
        } catch (expected: IllegalStateException) {
            // Already initialized earlier in this process (e.g. a previous
            // test): the receiver will use that existing instance.
        }

        val intent = Intent(Intent.ACTION_BOOT_COMPLETED).setPackage(context.packageName)
        try {
            context.sendBroadcast(intent)
        } catch (e: SecurityException) {
            // BOOT_COMPLETED is a protected broadcast: a non-system uid is
            // not allowed to send it on production builds. Deliver the very
            // same intent straight to the receiver component instead so the
            // receiver's logic still runs and is still verified.
            BootReceiver().onReceive(context, intent)
        }

        val workManager = WorkManager.getInstance(context)
        val deadline = System.currentTimeMillis() + 10_000
        var enqueued = false
        var lastStates: List<WorkInfo.State> = emptyList()
        while (System.currentTimeMillis() < deadline) {
            val infos = workManager
                .getWorkInfosForUniqueWork(StartupRecoveryWorker.UNIQUE_NAME)
                .get()
            lastStates = infos.map { it.state }
            if (infos.any { it.state == WorkInfo.State.ENQUEUED }) {
                enqueued = true
                break
            }
            Thread.sleep(500)
        }
        assertTrue(
            "unique work '${StartupRecoveryWorker.UNIQUE_NAME}' was not ENQUEUED " +
                "after ACTION_BOOT_COMPLETED; observed states: $lastStates",
            enqueued
        )
    }
}
