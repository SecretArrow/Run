package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.settings.Settings
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.settings.ThemeMode
import com.advancedvirtualspace.virtualization.EngineRegistry
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.work.BackupScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Virtualization Settings: persisted user settings (backend selection,
 * theme, auto-backup, retention, pre-operation backup, notifications)
 * plus the honest backend capability matrix from the engine registry.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val engineRegistry: EngineRegistry,
    private val backupScheduler: BackupScheduler
) : ViewModel() {

    val settings: StateFlow<Settings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    private val _capabilities = MutableStateFlow<List<EngineCapabilities>>(emptyList())
    val capabilities: StateFlow<List<EngineCapabilities>> = _capabilities

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /**
     * Backend a NEW instance will actually use: the explicit preference
     * when auto-detection is off, otherwise the best available engine.
     */
    val backendForNewInstance: StateFlow<String> = combine(settings, _capabilities) { s, caps ->
        if (s.autoBackend) {
            val root = caps.firstOrNull { it.backendId == BackendIds.ROOT_MULTIUSER }
            val container = caps.firstOrNull { it.backendId == BackendIds.CONTAINER }
            when {
                root?.available == true -> BackendIds.ROOT_MULTIUSER
                container?.available == true -> BackendIds.CONTAINER
                else -> s.preferredBackend
            }
        } else {
            s.preferredBackend
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, BackendIds.CONTAINER)

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { engineRegistry.capabilities() }
                .onSuccess { _capabilities.value = it }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    // ------------------------------------------------------------------
    // Backend selection
    // ------------------------------------------------------------------

    fun setPreferredBackend(backendId: String) {
        viewModelScope.launch {
            runCatching { settingsRepository.setPreferredBackend(backendId) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    fun setAutoBackend(auto: Boolean) {
        viewModelScope.launch {
            runCatching { settingsRepository.setAutoBackend(auto) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    // ------------------------------------------------------------------
    // Appearance
    // ------------------------------------------------------------------

    fun setTheme(mode: ThemeMode) {
        viewModelScope.launch {
            runCatching { settingsRepository.setTheme(mode) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    // ------------------------------------------------------------------
    // Backup policy
    // ------------------------------------------------------------------

    fun setAutoBackupEnabled(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { settingsRepository.setAutoBackupEnabled(enabled) }
                .onFailure { _error.value = it.toUserMessage() }
            rescheduleBackup()
        }
    }

    fun setAutoBackupIntervalHours(hours: Int) {
        viewModelScope.launch {
            runCatching { settingsRepository.setAutoBackupIntervalHours(hours) }
                .onFailure { _error.value = it.toUserMessage() }
            rescheduleBackup()
        }
    }

    fun setBackupRetentionCount(count: Int) {
        viewModelScope.launch {
            runCatching { settingsRepository.setBackupRetentionCount(count) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    fun setPreOperationBackup(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { settingsRepository.setPreOperationBackup(enabled) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    fun setNotificationsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            runCatching { settingsRepository.setNotificationsEnabled(enabled) }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    /** Applies the persisted auto-backup policy to the work scheduler. */
    private suspend fun rescheduleBackup() {
        val current = settingsRepository.current()
        runCatching {
            if (current.autoBackupEnabled) {
                backupScheduler.schedule(current.autoBackupIntervalHours, true)
            } else {
                backupScheduler.cancel()
            }
        }.onFailure { t ->
            _error.value = "Auto-backup scheduling failed: ${t.toUserMessage()}"
        }
    }

    fun clearError() {
        _error.value = null
    }
}
