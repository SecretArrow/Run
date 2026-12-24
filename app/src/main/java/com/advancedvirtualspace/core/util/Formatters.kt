package com.advancedvirtualspace.core.util

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Small, testable formatting helpers shared by the UI layer. */
object Formatters {

    fun bytes(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024.0
        return String.format(Locale.US, "%.2f GB", gb)
    }

    fun percent(fraction: Float): String =
        String.format(Locale.US, "%d%%", (fraction.coerceIn(0f, 1f) * 100).toInt())

    fun relativeTime(thenMs: Long, nowMs: Long = System.currentTimeMillis()): String {
        val diff = nowMs - thenMs
        if (diff < 0) return "just now"
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diff)
        return when {
            minutes < 1 -> "just now"
            minutes < 60 -> "$minutes min ago"
            minutes < 60 * 24 -> "${minutes / 60} h ago"
            minutes < 60 * 24 * 7 -> "${minutes / (60 * 24)} d ago"
            else -> DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.US).format(Date(thenMs))
        }
    }

    fun absoluteTime(ms: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.US).format(Date(ms))

    fun duration(ms: Long): String {
        val s = abs(ms) / 1000
        return when {
            s < 60 -> "${s}s"
            s < 3600 -> "${s / 60}m ${s % 60}s"
            else -> "${s / 3600}h ${(s % 3600) / 60}m"
        }
    }

    /**
     * Release APK file name following the required pattern
     * `repository-name_version_abi.apk`.
     */
    fun releaseApkFileName(repoName: String, version: String, abi: String): String =
        "${repoName}_${version}_${abi}.apk"
}
