package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val instanceRepository: InstanceRepository,
    private val appRepository: AppRepository,
    private val virtualizationEngine: VirtualizationEngine
) : ViewModel() {

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _totalApps = MutableStateFlow(0)
    val totalApps: StateFlow<Int> = _totalApps

    private val _totalInstances = MutableStateFlow(0)
    val totalInstances: StateFlow<Int> = _totalInstances

    private val _runningInstances = MutableStateFlow(0)
    val runningInstances: StateFlow<Int> = _runningInstances

    private val _availableStorage = MutableStateFlow(0L)
    val availableStorage: StateFlow<Long> = _availableStorage

    private val _usedStorage = MutableStateFlow(0L)
    val usedStorage: StateFlow<Long> = _usedStorage

    private val _totalRamUsage = MutableStateFlow(0L)
    val totalRamUsage: StateFlow<Long> = _totalRamUsage

    init {
        loadDashboardData()
    }

    fun loadDashboardData() {
        viewModelScope.launch {
            try {
                _isLoading.value = true
                _error.value = null

                _totalApps.value = appRepository.getAllApps().first().size

                val instances = instanceRepository.getAllInstances().first()
                _totalInstances.value = instances.size
                _runningInstances.value = instances.count { it.state == InstanceState.RUNNING }

                _usedStorage.value = instanceRepository.getTotalStorageUsed()
                _totalRamUsage.value = instanceRepository.getTotalRamUsage()
                _availableStorage.value = calculateAvailableStorage()

                _isLoading.value = false
            } catch (e: Exception) {
                _error.value = e.message
                _isLoading.value = false
            }
        }
    }

    private fun calculateAvailableStorage(): Long {
        val runtime = Runtime.getRuntime()
        return runtime.maxMemory()
    }

    fun refreshData() {
        loadDashboardData()
    }

    fun clearError() {
        _error.value = null
    }
}
