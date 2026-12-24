package com.advancedvirtualspace.core.util

import android.util.Log
import java.text.DateFormat
import java.util.ArrayDeque
import java.util.Date

/**
 * In-memory ring buffer of engine events, mirrored to logcat.
 *
 * The virtualization engine, storage, backup and recovery layers log here;
 * the Diagnostics screen shows the tail of this buffer and the orchestrator
 * persists selected entries as DiagnosticEntity rows in Room.
 */
object EngineLog {

    data class Entry(
        val timestampMs: Long,
        val tag: String,
        val level: Int,
        val message: String
    ) {
        val levelName: String
            get() = when (level) {
                Log.VERBOSE -> "V"
                Log.DEBUG -> "D"
                Log.INFO -> "I"
                Log.WARN -> "W"
                else -> "E"
            }
    }

    private const val MAX_ENTRIES = 2000
    private val buffer = ArrayDeque<Entry>(MAX_ENTRIES)

    fun v(tag: String, message: String) = append(Log.VERBOSE, tag, message, null)
    fun d(tag: String, message: String) = append(Log.DEBUG, tag, message, null)
    fun i(tag: String, message: String) = append(Log.INFO, tag, message, null)
    fun w(tag: String, message: String, error: Throwable? = null) = append(Log.WARN, tag, message, error)
    fun e(tag: String, message: String, error: Throwable? = null) = append(Log.ERROR, tag, message, error)

    @Synchronized
    private fun append(level: Int, tag: String, message: String, error: Throwable?) {
        val entry = Entry(System.currentTimeMillis(), tag, level, message)
        if (buffer.size >= MAX_ENTRIES) buffer.removeFirst()
        buffer.addLast(entry)
        val text = if (error != null) "$message (${error.javaClass.simpleName}: ${error.message})" else message
        runCatching { Log.println(level, "AVS/$tag", text) }
    }

    @Synchronized
    fun snapshot(limit: Int = MAX_ENTRIES): List<Entry> =
        buffer.toList().takeLast(limit.coerceAtLeast(1))

    @Synchronized
    fun clear() = buffer.clear()

    fun format(entry: Entry): String =
        "${DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(entry.timestampMs))} " +
            "${entry.levelName}/${entry.tag}: ${entry.message}"
}
