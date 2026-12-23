package com.advancedvirtualspace.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.virtualization.CompatibilityReport
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class BackendStatus {
    READY,
    INITIALIZING,
    NOT_SUPPORTED,
    ERROR
}

data class CompatibilityStatus(
    val supported: Int,
    val warnings: List<String>
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val virtualizationEngine: VirtualizationEngine
) : ViewModel() {

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized

    private val _backendStatus = MutableStateFlow(BackendStatus.NOT_SUPPORTED)
    val backendStatus: StateFlow<BackendStatus> = _backendStatus

    private val _compatibilityStatus = MutableStateFlow(CompatibilityStatus(0, emptyList()))
    val compatibilityStatus: StateFlow<CompatibilityStatus> = _compatibilityStatus

    private val _isRootModeEnabled = MutableStateFlow(false)
    val isRootModeEnabled: StateFlow<Boolean> = _isRootModeEnabled

    private val _availableStorage = MutableStateFlow(0L)
    val availableStorage: StateFlow<Long> = _availableStorage

    private val _usedStorage = MutableStateFlow(0L)
    val usedStorage: StateFlow<Long> = _usedStorage

    init {
        initializeSettings()
    }

    fun initializeSettings() {
        viewModelScope.launch {
            try {
                _isInitialized.value = false
                _backendStatus.value = BackendStatus.INITIALIZING

                val initResult = virtualizationEngine.initialize(appContext)
                if (initResult.isSuccess) {
                    _isInitialized.value = true
                    _backendStatus.value = BackendStatus.READY
                } else {
                    _backendStatus.value = BackendStatus.ERROR
                }
            } catch (e: Exception) {
                _backendStatus.value = BackendStatus.ERROR
            }
        }
    }

    fun toggleRootMode() {
        _isRootModeEnabled.value = !_isRootModeEnabled.value
    }

    fun refreshCompatibilityStatus(appId: String) {
        viewModelScope.launch {
            try {
                val report = virtualizationEngine.checkCompatibility(appId).getOrNull()
                if (report != null) {
                    _compatibilityStatus.value = CompatibilityStatus(
                        supported = report.supportedFeatures.size,
                        warnings = report.warnings
                    )
                }
            } catch (e: Exception) {
                _compatibilityStatus.value = CompatibilityStatus(0, emptyList())
            }
        }
    }
}
