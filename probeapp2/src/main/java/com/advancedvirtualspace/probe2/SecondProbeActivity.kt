package com.advancedvirtualspace.probe2

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/**
 * Visible-UI execution probe for the UI-level E2E suite.
 *
 * Unlike the first probe (NoDisplay, instant finish), this activity STAYS
 * in the foreground until BACK is pressed — the way a normal cloned app
 * behaves when Parallel Space opens it. Every launch and every BACK press
 * is recorded in the instance sandbox's redirected filesDir, so the host
 * test can prove the full user loop:
 *
 *   clone -> app really launches (launch counter) -> its UI really came
 *   to the foreground over home -> BACK really dismissed it (back
 *   counter) -> home is interactive again.
 */
class SecondProbeActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val label = getString(R.string.second_probe_app_name)
        val token = getString(R.string.second_probe_identity_token)
        bumpCounter(FILE_LAUNCH)
        writeState(FILE_STATE, "label=$label\nidentity=$token\nfilesDir=${filesDir.absolutePath}\n")

        val title = TextView(this).apply {
            text = label
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B1B1F"))
        }
        val hint = TextView(this).apply {
            text = "Clone is running. Press BACK to return to Run."
            textSize = 15f
            setTextColor(Color.parseColor("#47464F"))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.parseColor("#FAF8FE"))
            addView(title, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(hint, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).also { it.topMargin = 24 })
        }
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        // A UI activity reaching RESUMED proves its UI really came up
        // over the host's home (not just background execution).
        bumpCounter(FILE_RESUMED)
        // Deterministic self-exit: after a short hold — like a user who
        // opened the app and left — finish through the NORMAL lifecycle,
        // so the host's home returns without an engine force-stop (a
        // forced double-finish of the stub record was observed to leave
        // a zombie window covering home).
        android.os.Handler(mainLooper).postDelayed(
            { if (!isFinishing) finish() },
            AUTO_EXIT_MS
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        bumpCounter(FILE_BACK)
        super.onBackPressed()
    }

    /** Persistent per-instance counter: "launch=3" / "back=2". */
    private fun bumpCounter(name: String) {
        runCatching {
            val f = File(filesDir, name)
            f.parentFile?.mkdirs()
            val n = if (f.exists()) f.readText().substringAfter('=').trim().toIntOrNull() ?: 0 else 0
            f.writeText("$name=${n + 1}\n")
        }
    }

    private fun writeState(name: String, content: String) {
        runCatching {
            val f = File(filesDir, name)
            f.parentFile?.mkdirs()
            f.writeText(content)
        }
    }

    companion object {
        const val AUTO_EXIT_MS = 15_000L
        const val FILE_LAUNCH = "second-launch.txt"
        const val FILE_RESUMED = "second-resumed.txt"
        const val FILE_BACK = "second-back.txt"
        const val FILE_STATE = "second-state.txt"
    }
}
