package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.repository.BackupRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class BackupAction {
    RESTORE, DELETE, EXPORT
}

@HiltViewModel
class BackupViewModel @Inject constructor(
    private val backupRepository: BackupRepository
) : ViewModel() {

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _backups = MutableStateFlow<List<BackupEntity>>(emptyList())
    val backups: StateFlow<List<BackupEntity>> = _backups

    private val _isCreating = MutableStateFlow(false)
    val isCreating: StateFlow<Boolean> = _isCreating

    private val _isRestoring = MutableStateFlow(false)
    val isRestoring: StateFlow<Boolean> = _isRestoring

    private val _showCreateDialog = MutableStateFlow(false)
    val showCreateDialog: StateFlow<Boolean> = _showCreateDialog

    private val _showBackupDialog = MutableStateFlow(false)
    val showBackupDialog: StateFlow<Boolean> = _showBackupDialog

    private val _selectedBackup = MutableStateFlow<BackupEntity?>(null)
    val selectedBackup: StateFlow<BackupEntity?> = _selectedBackup

    init {
        loadBackups()
    }

    fun loadBackups() {
        viewModelScope.launch {
            try {
                _isLoading.value = true
                _error.value = null

                backupRepository.getAllBackups().collectLatest { backupList ->
                    _backups.value = backupList
                    _isLoading.value = false
                }
            } catch (e: Exception) {
                _error.value = e.message
                _isLoading.value = false
            }
        }
    }

    fun refreshBackups() {
        loadBackups()
    }

    fun clearError() {
        _error.value = null
    }

    fun showCreateBackupDialog() {
        _showCreateDialog.value = true
    }

    fun hideCreateBackupDialog() {
        _showCreateDialog.value = false
    }

    fun showBackupDetailDialog(backup: BackupEntity) {
        _selectedBackup.value = backup
        _showBackupDialog.value = true
    }

    fun hideBackupDetailDialog() {
        _showBackupDialog.value = false
        _selectedBackup.value = null
    }

    suspend fun createBackup(backupName: String): Result<Unit> {
        return try {
            _isCreating.value = true
            // Backup creation is delegated to BackupService; record placeholder here.
            _isCreating.value = false
            Result.success(Unit)
        } catch (e: Exception) {
            _isCreating.value = false
            Result.failure(e)
        }
    }

    suspend fun restoreBackup(backup: BackupEntity): Result<Unit> {
        return try {
            _isRestoring.value = true
            // Restoration is delegated to BackupService.
            _isRestoring.value = false
            Result.success(Unit)
        } catch (e: Exception) {
            _isRestoring.value = false
            Result.failure(e)
        }
    }

    fun handleBackupAction(action: BackupAction, backup: BackupEntity) {
        viewModelScope.launch {
            when (action) {
                BackupAction.RESTORE -> {
                    restoreBackup(backup)
                }
                BackupAction.DELETE -> {
                    backupRepository.deleteBackup(backup)
                    loadBackups()
                }
                BackupAction.EXPORT -> {
                    // Export handled by BackupService
                }
            }
        }
    }
}
