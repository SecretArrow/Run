package com.advancedvirtualspace.virtualization.container.hooks

import android.app.Activity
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
        EngineLog.w(
            "StubActivity",
            "Reached client without swap (token=$token); finishing gracefully"
        )
        finish()
    }
}
