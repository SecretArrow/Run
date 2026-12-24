package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.ActivityEntry
import com.advancedvirtualspace.core.instance.DashboardCore
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.monitor.SystemMonitor
import com.advancedvirtualspace.core.monitor.SystemResourceSnapshot
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Dashboard aggregates: core totals from [InstanceManager.dashboardFlow],
 * recent activities (5s poll), live resource usage (3s poll) and the
 * backend capability list.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val systemMonitor: SystemMonitor
) : ViewModel() {

    private val refreshTick = MutableStateFlow(0L)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _capabilities = MutableStateFlow<List<EngineCapabilities>>(emptyList())
    val capabilities: StateFlow<List<EngineCapabilities>> = _capabilities

    val dashboardCore: StateFlow<DashboardCore?> = instanceManager.dashboardFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val activityTicker = flow {
        while (true) {
            emit(Unit)
            delay(5_000)
        }
    }

    val recentActivities: StateFlow<List<ActivityEntry>> =
        combine(activityTicker, refreshTick) { _, _ -> }
            .flatMapLatest { flow { emit(instanceManager.recentActivities(20)) } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val resourceTicker = flow {
        while (true) {
            emit(Unit)
            delay(3_000)
        }
    }

    val resourceSnapshot: StateFlow<SystemResourceSnapshot?> =
        combine(resourceTicker, refreshTick) { _, _ -> }
            .flatMapLatest {
                flow { emit(withContext(Dispatchers.IO) { systemMonitor.snapshot() }) }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        refresh()
    }

    /** Re-triggers running-state sync, activities, resources and capabilities. */
    fun refresh() {
        viewModelScope.launch {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { _error.value = it.toUserMessage() }
            runCatching { instanceManager.capabilities() }
                .onSuccess { _capabilities.value = it }
                .onFailure { _error.value = it.toUserMessage() }
            refreshTick.value += 1L
        }
    }

    fun clearError() {
        _error.value = null
    }
}
