package com.advancedvirtualspace.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.util.Formatters
import com.advancedvirtualspace.data.entity.AppEntity
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Application Library: shows imported apps with their live instance counts,
 * imports single APKs and split APK sets through [AppImporter] and creates
 * new instances through the [InstanceManager] orchestrator.
 */
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val appImporter: AppImporter,
    private val instanceManager: InstanceManager
) : ViewModel() {

    val searchQuery = MutableStateFlow("")

    val isImporting = MutableStateFlow(false)

    val isCreating = MutableStateFlow(false)

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    /** Import / creation outcome shown in a dialog; never silent. */
    private val _opResult = MutableStateFlow<OpResult?>(null)
    val opResult: StateFlow<OpResult?> = _opResult

    private val _capabilities = MutableStateFlow<List<EngineCapabilities>>(emptyList())
    val capabilities: StateFlow<List<EngineCapabilities>> = _capabilities

    private val library: StateFlow<Pair<List<AppEntity>, List<InstanceEntity>>> =
        combine(
            instanceManager.appsFlow(),
            instanceManager.instancesFlow()
        ) { apps, instances -> apps to instances }
            .stateIn(
                viewModelScope,
                SharingStarted.WhileSubscribed(5_000),
                emptyList<AppEntity>() to emptyList()
            )

    /** Apps filtered by the (case-insensitive) search query. */
    val apps: StateFlow<List<AppEntity>> = combine(library, searchQuery) { (apps, _), query ->
        val q = query.trim()
        if (q.isEmpty()) apps
        else apps.filter {
            it.appName.contains(q, ignoreCase = true) || it.packageName.contains(q, ignoreCase = true)
        }
    }.map { list -> list.sortedBy { it.appName.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** packageName -> number of live instances. */
    val instanceCounts: StateFlow<Map<String, Int>> = library
        .map { (_, instances) -> instances.groupingBy { it.appId }.eachCount() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    init {
        refresh()
    }

    fun setSearchQuery(query: String) {
        searchQuery.value = query
    }

    /** Re-syncs running states with the engines and reloads backend capabilities. */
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

    fun importApk(uri: Uri) {
        if (isImporting.value) return
        viewModelScope.launch {
            isImporting.value = true
            appImporter.importApk(uri).fold(
                onSuccess = { app ->
                    _opResult.value = OpResult(
                        title = "APK imported",
                        message = "Imported \"${app.appName}\" (${app.packageName}" +
                            ", version ${app.versionName ?: "?"}) into the library.",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Import failed", t.toUserMessage(), success = false)
                }
            )
            isImporting.value = false
        }
    }

    fun importSplitSet(uris: List<Uri>) {
        if (isImporting.value) return
        viewModelScope.launch {
            isImporting.value = true
            appImporter.importSplitSet(uris).fold(
                onSuccess = { app ->
                    _opResult.value = OpResult(
                        title = "Split APK set imported",
                        message = "Imported ${uris.size} file(s) as \"${app.appName}\" " +
                            "(${app.packageName}) into the library.",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Import failed", t.toUserMessage(), success = false)
                }
            )
            isImporting.value = false
        }
    }

    /**
     * Creates a new instance of [app]. [InstanceManager.createInstance] needs
     * the numeric library id ([AppEntity.id]), not the package name.
     */
    fun createInstance(app: AppEntity, name: String?, backendId: String?) {
        if (isCreating.value) return
        viewModelScope.launch {
            isCreating.value = true
            instanceManager.createInstance(app.id, name, backendId).fold(
                onSuccess = { entity ->
                    _opResult.value = OpResult(
                        title = "Instance created",
                        message = "\"${entity.displayName}\" is ready to launch " +
                            "(backend: ${entity.backendId}, ${Formatters.bytes(entity.storageUsed)}).",
                        success = true
                    )
                },
                onFailure = { t ->
                    _opResult.value = OpResult("Instance not created", t.toUserMessage(), success = false)
                }
            )
            isCreating.value = false
        }
    }

    fun clearError() {
        _error.value = null
    }

    fun clearOpResult() {
        _opResult.value = null
    }
}
