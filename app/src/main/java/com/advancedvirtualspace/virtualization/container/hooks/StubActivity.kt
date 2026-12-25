package com.advancedvirtualspace.virtualization.container.hooks

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.advancedvirtualspace.core.util.EngineLog

/**
 * Manifest-declared landing activity for engine launches.
 *
 * In the normal flow this class is NEVER instantiated: [AtmHook] redirects
 * plugin launches to it for the system's benefit, and [ActivityThreadHook]
 * swaps the real component back in before ActivityThread instantiates
 * anything. If the swap ever misses, this activity degrades gracefully by
 * finishing itself and logging why.
 */
class StubActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val token = intent?.getStringExtra(EngineLaunchController.EXTRA_STUB_TOKEN)
        val retries = intent?.getIntExtra(EXTRA_STUB_RETRY, 0) ?: 0
        if (token != null && retries < MAX_RETRIES) {
            // The H-callback swap was missed for this transaction (our
            // Handler callback had been replaced between install and
            // delivery). The pending launch is still registered, so give
            // the engine another chance: re-send the SAME stub intent and
            // let the next transaction try to swap again.
            EngineLog.w(
                "StubActivity",
                "Reached client without swap (token=${token.take(8)}…, retry $retries) — re-sending stub"
            )
            val again = Intent(this, StubActivity::class.java)
                .putExtra(EngineLaunchController.EXTRA_STUB_TOKEN, token)
                .putExtra(EXTRA_STUB_RETRY, retries + 1)
            startActivity(again)
        } else {
            EngineLog.w(
                "StubActivity",
                "Reached client without swap (token=${token?.take(8)}…, retries=$retries); finishing"
            )
        }
        finish()
    }

    companion object {
        private const val MAX_RETRIES = 3
        const val EXTRA_STUB_RETRY = "com.advancedvirtualspace.STUB_RETRY"
    }
}
