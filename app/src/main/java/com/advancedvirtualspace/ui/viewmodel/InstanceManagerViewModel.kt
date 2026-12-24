package com.advancedvirtualspace.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.backup.BackupKind
import com.advancedvirtualspace.core.instance.HealthInspection
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.instance.TrashedInstance
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.storage.StorageInspection
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.database.InstanceState
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.DiagnosticEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.core.backup.BackupHandle
import com.advancedvirtualspace.virtualization.model.CompatReport
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.virtualization.model.LaunchOutcome
import com.advancedvirtualspace.virtualization.model.ParsedApk
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Instance Manager for one app, keyed by package name (the navigation
 * argument). Instance lifecycle operations run exclusively through
 * [InstanceManager] so journals, DB state and engine calls stay consistent.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class InstanceManagerViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val appImporter: AppImporter
) : ViewModel() {

    /** Package name of the app whose instances are displayed. */
    private val packageName = MutableStateFlow("")

    /** True while a user-initiated operation is running. */
    val isWorking = MutableStateFlow(false)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Outcome of the last operation, shown in an AlertDialog. */
    private val _opResult = MutableStateFlow<OpResult?>(null)
    val opResult: StateFlow<OpResult?> = _opResult

    private val _capabilities = MutableStateFlow<List<EngineCapabilities>>(emptyList())
    val capabilities: StateFlow<List<EngineCapabilities>> = _capabilities

    /** Soft-deleted instances (trash). */
    private val _trashed = MutableStateFlow<List<TrashedInstance>>(emptyList())
    val trashed: StateFlow<List<TrashedInstance>> = _trashed

    private val _storageInspection = MutableStateFlow<StorageInspection?>(null)
    val storageInspection: StateFlow<StorageInspection?> = _storageInspection

    private val _healthInspection = MutableStateFlow<HealthInspection?>(null)
    val healthInspection: StateFlow<HealthInspection?> = _healthInspection

    private val _compatReport = MutableStateFlow<CompatReport?>(null)
    val compatReport: StateFlow<CompatReport?> = _compatReport

    private val _diagnostics = MutableStateFlow<List<DiagnosticEntity>>(emptyList())
    val diagnostics: StateFlow<List<DiagnosticEntity>> = _diagnostics

    /**
     * 2s heartbeat: re-syncs DB running states with the engines, then
     * re-collects the instance list for this package.
     */
    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(2_000)
        }
    }

    val instances: StateFlow<List<InstanceEntity>> = ticker
        .onEach {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { EngineLog.w(TAG, "running-state refresh failed", it) }
        }
        .flatMapLatest { scopedInstanceFlow() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun scopedInstanceFlow() =
        combine(packageName, instanceManager.instancesFlow()) { pkg, all ->
            all.filter { it.appId == pkg }.sortedBy { it.displayName.lowercase() }
        }

    val runningUuids: StateFlow<Set<String>> = instances
        .map { list -> list.filter { it.state == InstanceState.RUNNING }.map { it.instanceId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** The library entry of the scoped app (needed for its numeric id). */
    val app: StateFlow<AppEntity?> = combine(
        packageName,
        instanceManager.appsFlow()
    ) { pkg, apps -> apps.firstOrNull { it.packageName == pkg } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    init {
        refresh()
    }

    fun setAppId(pkg: String) {
        if (packageName.value != pkg) packageName.value = pkg
    }

    fun refresh() {
        viewModelScope.launch {
            runCatching { instanceManager.refreshRunningStates() }
                .onFailure { _error.value = it.toUserMessage() }
            loadCapabilities()
        }
    }

    private suspend fun loadCapabilities() {
        runCatching { instanceManager.capabilities() }
            .onSuccess { _capabilities.value = it }
            .onFailure { _error.value = it.toUserMessage() }
    }

    // ------------------------------------------------------------------
    // Lifecycle operations
    // ------------------------------------------------------------------

    fun launch(uuid: String) {
        runBusyOperation(
            successTitle = "Instance launched",
            errorTitle = "Launch failed"
        ) { instanceManager.launchInstance(uuid) }
    }

    fun stop(uuid: String) {
        runStop(uuid, force = false)
    }

    fun forceStop(uuid: String) {
        runStop(uuid, force = true)
    }

    private fun runStop(uuid: String, force: Boolean) {
        runBusyOperation(
            successTitle = "Instance stopped",
            successMessage = if (force) "The instance was force-stopped." else "The instance was stopped gracefully.",
            errorTitle = "Stop failed"
        ) { instanceManager.stopInstance(uuid, force = force) }
    }

    fun rename(uuid: String, newName: String) {
        val name = newName.trim()
        if (name.isEmpty()) {
            _opResult.value = OpResult("Rename failed", "The new name cannot be empty.", success = false)
            return
        }
        runBusyOperation(
            successTitle = "Instance renamed",
            successMessage = "The instance is now called \"$name\".",
            errorTitle = "Rename failed"
        ) { instanceManager.renameInstance(uuid, name) }
    }

    fun duplicate(uuid: String, newName: String?) {
        runBusyOperation(
            successTitle = "Instance duplicated",
            errorTitle = "Duplicate failed"
        ) { instanceManager.duplicateInstance(uuid, newName?.trim()?.takeIf { it.isNotEmpty() }) }
    }

    /** Soft delete: the instance is moved to trash and can be restored. */
    fun delete(uuid: String) {
        runBusyOperation(
            successTitle = "Moved to trash",
            successMessage = "The instance was removed and can be restored from the trash.",
            errorTitle = "Delete failed"
        ) { instanceManager.deleteInstance(uuid) }
    }

    fun listTrash() {
        viewModelScope.launch {
            runCatching { instanceManager.listTrashed() }
                .onSuccess { _trashed.value = it }
                .onFailure { _opResult.value = OpResult("Trash unavailable", it.toUserMessage(), success = false) }
        }
    }

    fun restoreFromTrash(uuid: String) {
        runBusyOperation(
            successTitle = "Instance restored",
            errorTitle = "Restore failed",
            after = { listTrash() }
        ) { instanceManager.restoreTrashedInstance(uuid) }
    }

    /** Hard delete from trash — permanent and unrecoverable. */
    fun purge(uuid: String) {
        runBusyOperation(
            successTitle = "Instance purged",
            successMessage = "The instance data was permanently deleted.",
            errorTitle = "Purge failed",
            after = { listTrash() }
        ) { instanceManager.purgeInstance(uuid) }
    }

    fun backup(uuid: String, kind: BackupKind = BackupKind.MANUAL) {
        runBusyOperation(
            successTitle = "Backup created",
            errorTitle = "Backup failed"
        ) { instanceManager.backupInstance(uuid, kind) }
    }

    // ------------------------------------------------------------------
    // Inspection & diagnostics
    // ------------------------------------------------------------------

    fun inspectStorage(uuid: String) {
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

    fun inspectHealth(uuid: String) {
        viewModelScope.launch {
            isWorking.value = true
            instanceManager.inspectHealth(uuid).fold(
                onSuccess = { _healthInspection.value = it },
                onFailure = { t ->
                    _healthInspection.value = null
                    _opResult.value = OpResult("Health check failed", t.toUserMessage(), success = false)
                }
            )
            isWorking.value = false
        }
    }

    fun clearHealthInspection() {
        _healthInspection.value = null
    }

    fun loadDiagnostics(uuid: String) {
        viewModelScope.launch {
            runCatching { instanceManager.diagnosticEntries(uuid, 50) }
                .onSuccess { _diagnostics.value = it }
                .onFailure { _opResult.value = OpResult("Diagnostics unavailable", it.toUserMessage(), success = false) }
        }
    }

    fun clearDiagnostics() {
        _diagnostics.value = emptyList()
    }

    /** Compatibility report of the scoped app (resolved via its library id). */
    fun loadCompatReport() {
        viewModelScope.launch {
            val pkg = packageName.value
            if (pkg.isEmpty()) return@launch
            val appEntity = instanceManager.appsFlow().first().firstOrNull { it.packageName == pkg }
            if (appEntity == null) {
                _opResult.value = OpResult(
                    "Compatibility unavailable",
                    "The library entry for $pkg is missing; re-import the APK first.",
                    success = false
                )
                return@launch
            }
            instanceManager.compatReportForApp(appEntity.id).fold(
                onSuccess = { _compatReport.value = it },
                onFailure = { t ->
                    _compatReport.value = null
                    _opResult.value = OpResult("Compatibility check failed", t.toUserMessage(), success = false)
                }
            )
        }
    }

    fun clearCompatReport() {
        _compatReport.value = null
    }

    // ------------------------------------------------------------------
    // Upgrade & creation
    // ------------------------------------------------------------------

    /**
     * Imports the new APK (set) into the library first, then upgrades the
     * app inside the instance while keeping the instance data intact.
     */
    fun upgrade(uuid: String, apkUris: List<Uri>) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            val importResult = if (apkUris.size == 1) {
                appImporter.importApk(apkUris.first())
            } else {
                appImporter.importSplitSet(apkUris)
            }
            val outcome = if (importResult.isFailure) {
                Result.failure(importResult.exceptionOrNull() ?: IllegalStateException("import failed"))
            } else {
                val entity = importResult.getOrThrow()
                val metadata = entity.metadata
                if (metadata.isNullOrBlank()) {
                    Result.failure(IllegalStateException("The imported APK has no stored metadata"))
                } else {
                    runCatching { ParsedApk.fromJson(metadata) }.fold(
                        onSuccess = { parsed -> instanceManager.upgradeInstanceApp(uuid, parsed) },
                        onFailure = { Result.failure(it) }
                    )
                }
            }
            isWorking.value = false
            outcome.fold(
                onSuccess = {
                    _opResult.value = OpResult(
                        "Upgrade finished",
                        "The app inside the instance was upgraded and its data was kept.",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Upgrade failed", t.toUserMessage(), success = false)
                }
            )
        }
    }

    /** Creates an instance of the scoped app (name/backend optional). */
    fun createInstance(displayName: String?, backendId: String?) {
        if (isWorking.value) return
        viewModelScope.launch {
            val pkg = packageName.value
            if (pkg.isEmpty()) return@launch
            val appEntity = instanceManager.appsFlow().first().firstOrNull { it.packageName == pkg }
            if (appEntity == null) {
                _opResult.value = OpResult(
                    "Instance not created",
                    "The library entry for $pkg is missing. Re-import the APK in the Library first.",
                    success = false
                )
                return@launch
            }
            isWorking.value = true
            val result = instanceManager.createInstance(appEntity.id, displayName, backendId)
            isWorking.value = false
            result.fold(
                onSuccess = { entity ->
                    _opResult.value = OpResult(
                        "Instance created",
                        "\"${entity.displayName}\" is ready to launch (backend: ${entity.backendId}).",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Instance not created", t.toUserMessage(), success = false)
                }
            )
        }
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun runBusyOperation(
        successTitle: String,
        successMessage: String? = null,
        errorTitle: String,
        after: (() -> Unit)? = null,
        operation: suspend () -> Result<*>
    ) {
        if (isWorking.value) return
        viewModelScope.launch {
            isWorking.value = true
            val result: Result<*> = try {
                operation()
            } catch (e: kotlinx.coroutines.CancellationException) {
                isWorking.value = false
                throw e
            } catch (t: Throwable) {
                Result.failure<Any>(t)
            }
            isWorking.value = false
            result.fold(
                onSuccess = { value ->
                    val message = successMessage ?: describe(value)
                    _opResult.value = OpResult(successTitle, message, success = true)
                },
                onFailure = { t ->
                    _opResult.value = OpResult(errorTitle, t.toUserMessage(), success = false)
                }
            )
            after?.invoke()
        }
    }

    /** Builds an honest success message from the operation payload. */
    private fun describe(value: Any?): String = when (value) {
        is LaunchOutcome -> buildString {
            append("Running: ")
            append(value.runningComponent ?: "unknown component")
            append("\nPID: ")
            append(value.pid)
            value.backendNote?.let { append("\n").append(it) }
            value.warnings.forEach { append("\nWarning: ").append(it) }
        }
        is BackupHandle -> buildString {
            append("${value.fileName} — ${Formatters.bytes(value.sizeBytes)}, ${value.entryCount} entries, ")
            append(if (value.verified) "verified." else "NOT verified.")
            if (value.warnings.isNotEmpty()) append("\nWarnings: ${value.warnings.joinToString()}")
        }
        is InstanceEntity -> "\"${value.displayName}\" is ready (backend ${value.backendId})."
        is HealthInspection -> if (value.healthy) {
            "No problems found for \"${value.displayName}\"."
        } else {
            "Problems found:\n- ${value.problems.joinToString("\n- ")}"
        }
        else -> "Operation completed."
    }

    fun clearError() {
        _error.value = null
    }

    fun clearOpResult() {
        _opResult.value = null
    }

    private companion object {
        const val TAG = "InstanceManagerVM"
    }
}
