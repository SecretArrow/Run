package com.advancedvirtualspace.core.monitor

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.Environment
import android.os.StatFs
import com.advancedvirtualspace.core.util.EngineLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Snapshot of device resource usage for the Dashboard / Performance Center. */
data class SystemResourceSnapshot(
    val totalRamBytes: Long,
    val availRamBytes: Long,
    val usedRamBytes: Long,
    val ramPercent: Int,
    val hostProcessJavaHeapBytes: Long,
    val hostProcessNativeHeapBytes: Long,
    val internalStorageTotalBytes: Long,
    val internalStorageAvailBytes: Long,
    val internalStoragePercent: Int,
    val instanceStorageAvailBytes: Long,
    val activeProcessCount: Int,
    val batteryPercent: Int,
    val timestampMs: Long
)

/**
 * Reads device-wide resource usage. Deliberately does NOT kill processes or
 * trim memory: reporting only.
 */
@Singleton
class SystemMonitor @Inject constructor(
    @ApplicationContext private val context: Context
) {

    fun snapshot(): SystemResourceSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager

        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val totalRam = memInfo.totalMem
        val availRam = memInfo.availMem
        val usedRam = totalRam - availRam
        val ramPercent = if (totalRam > 0) (usedRam * 100 / totalRam).toInt() else 0

        val nativeHeap = Debug.getNativeHeapAllocatedSize()
        val javaHeap = Runtime.getRuntime().let { it.totalMemory() - it.freeMemory() }

        val stat = StatFs(Environment.getDataDirectory().path)
        val internalTotal = stat.totalBytes
        val internalAvail = stat.availableBytes
        val internalPercent =
            if (internalTotal > 0) ((internalTotal - internalAvail) * 100 / internalTotal).toInt() else 0

        val instanceAvail = runCatching {
            StatFs(context.filesDir.path).availableBytes
        }.getOrDefault(internalAvail)

        val processCount = runCatching { am.runningAppProcesses?.size ?: 0 }.getOrDefault(0)

        val battery = readBatteryPercent()

        return SystemResourceSnapshot(
            totalRamBytes = totalRam,
            availRamBytes = availRam,
            usedRamBytes = usedRam,
            ramPercent = ramPercent,
            hostProcessJavaHeapBytes = javaHeap,
            hostProcessNativeHeapBytes = nativeHeap,
            internalStorageTotalBytes = internalTotal,
            internalStorageAvailBytes = internalAvail,
            internalStoragePercent = internalPercent,
            instanceStorageAvailBytes = instanceAvail,
            activeProcessCount = processCount,
            batteryPercent = battery,
            timestampMs = System.currentTimeMillis()
        )
    }

    private fun readBatteryPercent(): Int {
        return runCatching {
            val bm = context.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager
            val capacity =
                bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
            if (capacity > 0) capacity else -1
        }.getOrElse {
            EngineLog.w("SystemMonitor", "battery read failed", it)
            -1
        }
    }
}

/** CPU load estimate for the host process from /proc/self/stat ticks. */
object ProcStat {

    private const val CLOCK_TICKS = 100L

    fun selfCpuTicks(): Long = runCatching {
        val stat = File("/proc/self/stat").readText()
        val afterCloseParen = stat.substringAfterLast(')')
        val parts = afterCloseParen.trim().split(Regex("\\s+"))
        // fields: (1) state, (2) utime, (3) stime, ...
        val utime = parts[1].toLong()
        val stime = parts[2].toLong()
        utime + stime
    }.getOrDefault(0L)

    fun selfCpuSeconds(): Double = selfCpuTicks().toDouble() / CLOCK_TICKS
}
