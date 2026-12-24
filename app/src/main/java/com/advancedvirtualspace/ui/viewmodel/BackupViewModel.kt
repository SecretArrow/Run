package com.advancedvirtualspace.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.backup.BackupManager
import com.advancedvirtualspace.core.backup.BackupPreview
import com.advancedvirtualspace.core.backup.RestoreHandle
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.settings.Settings
import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.entity.BackupEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.work.BackupScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Backup Center: lists, creates, verifies, previews, restores, deletes,
 * imports and exports backups. Creation/restore/preview/delete/retention
 * run through the [InstanceManager] orchestrator; import/export/verify call
 * the [BackupManager] directly because the orchestrator does not expose
 * them.
 */
@HiltViewModel
class BackupViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val backupManager: BackupManager,
    private val settingsRepository: SettingsRepository,
    private val backupScheduler: BackupScheduler
) : ViewModel() {

    val isWorking = MutableStateFlow(false)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Outcome of the last operation, shown in an AlertDialog. */
    private val _opResult = MutableStateFlow<OpResult?>(null)
    val opResult: StateFlow<OpResult?> = _opResult

    /** What a restore would do, shown in a preview dialog. */
    private val _preview = MutableStateFlow<BackupPreview?>(null)
    val preview: StateFlow<BackupPreview?> = _preview

    // InstanceManager.backupsFlow() is a suspend fun returning the Flow.
    val backups: StateFlow<List<BackupEntity>> = flow {
        emitAll(instanceManager.backupsFlow())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Live instances, used to pick a backup target and restore source. */
    val instances: StateFlow<List<InstanceEntity>> = instanceManager.instancesFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Backup count per instance UUID. */
    val perInstanceCounts: StateFlow<Map<String, Int>> = backups
        .map { list -> list.groupingBy { it.instanceId }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    val settings: StateFlow<Settings> = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), Settings())

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { _error.value = it.toUserMessage() }
        }
    }

    fun createBackup(uuid: String, kind: BackupKind = BackupKind.MANUAL) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.backupInstance(uuid, kind).fold(
                onSuccess = { handle ->
                    _opResult.value = OpResult(
                        title = "Backup created",
                        message = "${handle.fileName} — ${Formatters.bytes(handle.sizeBytes)}, " +
                            "${handle.entryCount} entries, " +
                            (if (handle.verified) "hash verified." else "NOT verified.") +
                            if (handle.warnings.isEmpty()) "" else
                                "\nWarnings: ${handle.warnings.joinToString()}",
                        success = handle.verified
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Backup failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    /** Verification is exposed on BackupManager, not the orchestrator. */
    fun verify(backupId: Long) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            backupManager.verifyBackup(backupId).fold(
                onSuccess = { handle ->
                    _opResult.value = OpResult(
                        "Verification passed",
                        "Archive hash and structure verified for ${handle.fileName} " +
                            "(${Formatters.bytes(handle.sizeBytes)}, ${handle.entryCount} entries).",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Verification failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun preview(backupId: Long) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.backupPreview(backupId).fold(
                onSuccess = { _preview.value = it },
                onFailure = { t ->
                    _preview.value = null
                    _opResult.value = OpResult("Preview failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun clearPreview() {
        _preview.value = null
    }

    /** Caller must confirm first: restoring over the original moves its data aside. */
    fun restore(backupId: Long, newUuid: String?) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.restoreBackup(backupId, newUuid).fold(
                onSuccess = { handle: RestoreHandle ->
                    _opResult.value = OpResult(
                        "Restore finished",
                        "Restored ${handle.filesRestored} files into " +
                            (if (newUuid == null) "the original instance" else "a new instance") + "." +
                            (if (handle.dataPreserved) "" else "\nPre-existing data was preserved by moving it aside.") +
                            if (handle.warnings.isEmpty()) "" else
                                "\nWarnings: ${handle.warnings.joinToString()}",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Restore failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    /** Caller confirms first; the archive and its record are deleted. */
    fun deleteBackup(backupId: Long) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.deleteBackup(backupId).fold(
                onSuccess = { _opResult.value = OpResult("Backup deleted", "The archive was removed.", success = true) },
                onFailure = { t ->
                    _opResult.value = OpResult("Delete failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun exportBackup(backupId: Long, destUri: Uri) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            backupManager.exportBackup(backupId, destUri).fold(
                onSuccess = { _opResult.value = OpResult("Backup exported", "The archive was copied to the chosen location.", success = true) },
                onFailure = { t ->
                    _opResult.value = OpResult("Export failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun importBackup(uri: Uri) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            backupManager.importBackup(uri).fold(
                onSuccess = { id ->
                    _opResult.value = OpResult(
                        "Backup imported",
                        "The archive was verified and registered as backup #$id.",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Import failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun enforceRetention() {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            runCatching { instanceManager.enforceRetention() }
                .onSuccess {
                    _opResult.value = OpResult(
                        "Retention applied",
                        "Backups beyond the retention limit were removed.",
                        success = true
                    )
                }
                .onFailure { t ->
                    _opResult.value = OpResult("Retention failed", t.toUserMessage(), success = false)
                }
            isWorking.value = false
        }
    }

    /**
     * Persists the auto-backup preference and reschedules the background
     * work; failures surface as a dialog, success is reflected by the
     * settings state the UI renders.
     */
    fun setAutoBackup(enabled: Boolean, hours: Int) {
        viewModelScope.launch {
            runCatching {
                settingsRepository.setAutoBackupIntervalHours(hours)
                settingsRepository.setAutoBackupEnabled(enabled)
                if (enabled) backupScheduler.schedule(hours, true) else backupScheduler.cancel()
            }.onFailure { t ->
                _error.value = "Auto-backup scheduling failed: ${t.toUserMessage()}"
            }
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun clearOpResult() {
        _opResult.value = null
    }
}
