package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.monitor.ProcStat
import com.advancedvirtualspace.core.monitor.SystemMonitor
import com.advancedvirtualspace.core.monitor.SystemResourceSnapshot
import com.advancedvirtualspace.data.entity.InstanceEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * One 2s performance sample of the host device and process.
 * The CPU value is an estimate: host-process CPU seconds consumed between
 * two ticks, normalized by the core count.
 */
data class PerfSample(
    val ramPercent: Int,
    val cpuPercentEstimate: Int,
    val storagePercent: Int,
    val processCount: Int,
    val batteryPercent: Int,
    val hostJavaHeapBytes: Long,
    val hostNativeHeapBytes: Long,
    val timestampMs: Long
)

/**
 * Performance Center: real device-wide resource usage polled every 2s plus
 * the per-instance list with live running states.
 */
@HiltViewModel
class PerformanceViewModel @Inject constructor(
    private val systemMonitor: SystemMonitor,
    private val instanceManager: InstanceManager
) : ViewModel() {

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private data class PolledSample(
        val snapshot: SystemResourceSnapshot,
        val cpuPercentEstimate: Int
    )

    private val pollTick = MutableStateFlow(0L)

    private val polled = combine(pollFlow(), pollTick) { sample, _ -> sample }
        .shareIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), replay = 1)

    private fun pollFlow() = flow {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        var lastCpuSeconds = ProcStat.selfCpuSeconds()
        var lastTimestampMs = System.currentTimeMillis()
        while (true) {
            val read = runCatching {
                withContext(Dispatchers.IO) { systemMonitor.snapshot() }
            }
            if (read.isFailure) {
                _error.value = read.exceptionOrNull()?.toUserMessage() ?: "resource read failed"
            } else {
                _error.value = null
                val snapshot = read.getOrThrow()
                val cpuSeconds = ProcStat.selfCpuSeconds()
                val now = System.currentTimeMillis()
                val elapsedSeconds = (now - lastTimestampMs).coerceAtLeast(1L) / 1000.0
                val cpuPercent = (((cpuSeconds - lastCpuSeconds) / elapsedSeconds) / cores * 100)
                    .toInt()
                    .coerceIn(0, 100)
                lastCpuSeconds = cpuSeconds
                lastTimestampMs = now
                emit(PolledSample(snapshot, cpuPercent))
            }
            delay(2_000)
        }
    }

    val resourceSnapshot: StateFlow<SystemResourceSnapshot?> = polled
        .map { it.snapshot }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val perfSample: StateFlow<PerfSample?> = polled
        .map { (snapshot, cpuPercent) ->
            PerfSample(
                ramPercent = snapshot.ramPercent,
                cpuPercentEstimate = cpuPercent,
                storagePercent = snapshot.internalStoragePercent,
                processCount = snapshot.activeProcessCount,
                batteryPercent = snapshot.batteryPercent,
                hostJavaHeapBytes = snapshot.hostProcessJavaHeapBytes,
                hostNativeHeapBytes = snapshot.hostProcessNativeHeapBytes,
                timestampMs = snapshot.timestampMs
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val storageUsedBytes: StateFlow<Long> = resourceSnapshot
        .map { s -> s?.let { it.internalStorageTotalBytes - it.internalStorageAvailBytes } ?: 0L }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    val storageAvailableBytes: StateFlow<Long> = resourceSnapshot
        .map { s -> s?.internalStorageAvailBytes ?: 0L }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0L)

    /** Instances with their live running state. */
    val instances: StateFlow<List<InstanceEntity>> = instanceManager.instancesFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { _error.value = it.toUserMessage() }
            pollTick.value += 1L
        }
    }

    fun clearError() {
        _error.value = null
    }
}
