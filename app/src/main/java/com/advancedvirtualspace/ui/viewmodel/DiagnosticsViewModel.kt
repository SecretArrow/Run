package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.storage.StorageInspection
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.data.dao.CrashLogDao
import com.advancedvirtualspace.data.dao.RecoveryDao
import com.advancedvirtualspace.data.entity.CrashLogEntity
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.entity.RecoveryRecordEntity
import com.advancedvirtualspace.core.recovery.RecoveryAction
import dagger.hilt.android.lifecycle.HiltViewModel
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
import javax.inject.Inject

/**
 * Diagnostics Center: live engine log tail, persisted diagnostic records,
 * crash logs, recovery history and per-instance storage integrity with
 * manual repair (recovery engine).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val crashLogDao: CrashLogDao,
    private val recoveryDao: RecoveryDao
) : ViewModel() {

    val isWorking = MutableStateFlow(false)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Outcome of a repair / inspection, shown in an AlertDialog. */
    private val _opResult = MutableStateFlow<OpResult?>(null)
    val opResult: StateFlow<OpResult?> = _opResult

    /** In-memory engine log tail, polled every 2s. */
    val engineLog: StateFlow<List<EngineLog.Entry>> = flow {
        while (true) {
            emit(EngineLog.snapshot(300))
            delay(2_000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Crash log history straight from Room. */
    val crashLogs: StateFlow<List<CrashLogEntity>> = crashLogDao.getAllCrashLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Recovery actions history. */
    val recoveryHistory: StateFlow<List<RecoveryRecordEntity>> = recoveryDao.recentRecords(50)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Live instances for the integrity/repair section. */
    val instances: StateFlow<List<InstanceEntity>> = instanceManager.instancesFlow()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val refreshTick = MutableStateFlow(0L)

    private val diagnosticsTicker = flow {
        while (true) {
            emit(Unit)
            delay(5_000)
        }
    }

    /** Persisted diagnostic records, polled every 5s (or on refresh). */
    val diagnostics: StateFlow<List<DiagnosticEntity>> =
        combine(diagnosticsTicker, refreshTick) { _, _ -> }
            .flatMapLatest { flow { emit(instanceManager.diagnosticEntries(null, 100)) } }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Last storage integrity inspection, shown in a dialog. */
    private val _storageInspection = MutableStateFlow<StorageInspection?>(null)
    val storageInspection: StateFlow<StorageInspection?> = _storageInspection

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { _error.value = it.toUserMessage() }
            refreshTick.value += 1L
        }
    }

    fun clearEngineLog() {
        EngineLog.clear()
        refresh()
    }

    /** Manual repair of one instance through the recovery engine. */
    fun repairInstance(uuid: String) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            val result = runCatching { instanceManager.recoverInstance(uuid) }
                .getOrElse { t ->
                    _opResult.value = OpResult("Repair failed", t.toUserMessage(), success = false)
                    isWorking.value = false
                    return@launch
                }
            isWorking.value = false
            val ok = result.action != RecoveryAction.FAILED
            _opResult.value = OpResult(
                title = if (ok) "Repair finished" else "Repair failed",
                message = buildString {
                    append("Action: ")
                    append(result.action.name.lowercase().replace('_', ' '))
                    append("\n")
                    append(result.detail)
                    if (result.problems.isNotEmpty()) {
                        append("\nProblems: ")
                        append(result.problems.joinToString())
                    }
                    append(
                        if (result.dataPreserved) "\nInstance data was preserved."
                        else "\nInstance data was NOT fully preserved."
                    )
                },
                success = ok
            )
            refresh()
        }
    }

    fun inspectStorage(uuid: String) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.inspectStorage(uuid).fold(
                onSuccess = { _storageInspection.value = it },
                onFailure = { t ->
                    _storageInspection.value = null
                    _opResult.value = OpResult("Storage inspection failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun clearStorageInspection() {
        _storageInspection.value = null
    }

    fun clearError() {
        _error.value = null
    }

    fun clearOpResult() {
        _opResult.value = null
    }
}
