package com.advancedvirtualspace.probe

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import java.io.File

/**
 * Minimal execution probe for the container engine E2E suite.
 *
 * When launched, it writes a marker file into its own [Context.getFilesDir]
 * containing the launch tag passed through the intent extras plus some
 * resource-loading evidence. The host test asserts on the marker file inside
 * the instance storage directory, which proves:
 *
 *  1. the probe APK was really installed into the instance,
 *  2. its launcher activity really executed inside the container,
 *  3. its data directory was redirected to the instance directory,
 *  4. its resources were resolved from the probe APK itself.
 */
class ProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tag = intent.getStringExtra(EXTRA_TAG) ?: "default"
        val startedAtMs = System.currentTimeMillis()
        val uptimeMs = SystemClock.elapsedRealtime()

        // Read a resource from the probe APK itself to prove resource resolution.
        val label = getString(R.string.probe_app_name)
        val identityToken = getString(R.string.probe_identity_token)

        val content = buildString {
            appendLine("tag=$tag")
            // Report the APK's own identity, NOT the context package name:
            // plugin contexts deliberately carry the HOST package as their
            // system identity (binder attribution), while ApplicationInfo
            // keeps the plugin package.
            appendLine("package=${applicationInfo.packageName}")
            appendLine("label=$label")
            appendLine("identity=$identityToken")
            appendLine("startedAtMs=$startedAtMs")
            appendLine("uptimeMs=$uptimeMs")
            appendLine("filesDir=${filesDir.absolutePath}")
        }

        val marker = File(filesDir, "marker-${sanitize(tag)}.txt")
        marker.parentFile?.mkdirs()
        marker.writeText(content)

        // Also create a persistent per-tag counter so relaunches are visible.
        val counter = File(filesDir, "counter-${sanitize(tag)}.txt")
        val count = if (counter.exists()) counter.readText().trim().toIntOrNull() ?: 0 else 0
        counter.writeText((count + 1).toString())

        finish()
    }

    private fun sanitize(tag: String): String =
        tag.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifEmpty { "default" }

    companion object {
        const val EXTRA_TAG = "com.advancedvirtualspace.probe.extra.TAG"
    }
}
