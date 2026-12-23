package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.data.repository.AppRepository
import com.advancedvirtualspace.data.repository.InstanceRepository
import com.advancedvirtualspace.virtualization.InstanceConfig
import com.advancedvirtualspace.virtualization.VirtualizationEngine
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class InstanceAction {
    LAUNCH, STOP, DELETE, RENAME, BACKUP, RESTORE
}

@HiltViewModel
class InstanceManagerViewModel @Inject constructor(
    private val instanceRepository: InstanceRepository,
    private val appRepository: AppRepository,
    private val virtualizationEngine: VirtualizationEngine
) : ViewModel() {

    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error

    private val _instances = MutableStateFlow<List<InstanceEntity>>(emptyList())
    val instances: StateFlow<List<InstanceEntity>> = _instances

    private val _isCreating = MutableStateFlow(false)
    val isCreating: StateFlow<Boolean> = _isCreating

    private val _showCreateDialog = MutableStateFlow(false)
    val showCreateDialog: StateFlow<Boolean> = _showCreateDialog

    private val _showInstanceDialog = MutableStateFlow(false)
    val showInstanceDialog: StateFlow<Boolean> = _showInstanceDialog

    private val _selectedInstance = MutableStateFlow<InstanceEntity?>(null)
    val selectedInstance: StateFlow<InstanceEntity?> = _selectedInstance

    private var currentAppId: String = ""

    init {
        loadInstances()
    }

    fun setAppId(appId: String) {
        if (currentAppId == appId) return
        currentAppId = appId
        loadInstances()
    }

    fun loadInstances() {
        viewModelScope.launch {
            try {
                _isLoading.value = true
                _error.value = null

                val flow = if (currentAppId.isNotEmpty()) {
                    instanceRepository.getInstancesByAppId(currentAppId)
                } else {
                    instanceRepository.getAllInstances()
                }

                flow.collectLatest { instanceList ->
                    _instances.value = instanceList
                    _isLoading.value = false
                }
            } catch (e: Exception) {
                _error.value = e.message
                _isLoading.value = false
            }
        }
    }

    fun refreshInstances() {
        loadInstances()
    }

    fun clearError() {
        _error.value = null
    }

    fun showCreateInstanceDialog() {
        _showCreateDialog.value = true
    }

    fun hideCreateInstanceDialog() {
        _showCreateDialog.value = false
    }

    fun showInstanceDetailDialog(instance: InstanceEntity) {
        _selectedInstance.value = instance
        _showInstanceDialog.value = true
    }

    fun hideInstanceDetailDialog() {
        _showInstanceDialog.value = false
        _selectedInstance.value = null
    }

    fun handleInstanceAction(action: InstanceAction, instance: InstanceEntity) {
        viewModelScope.launch {
            try {
                when (action) {
                    InstanceAction.LAUNCH -> {
                        _isLoading.value = true
                        virtualizationEngine.launchInstance(instance.instanceId)
                        _isLoading.value = false
                    }
                    InstanceAction.STOP -> {
                        _isLoading.value = true
                        virtualizationEngine.stopInstance(instance.instanceId)
                        _isLoading.value = false
                    }
                    InstanceAction.DELETE -> {
                        virtualizationEngine.deleteInstance(instance.instanceId)
                        instanceRepository.deleteInstanceById(instance.instanceId)
                    }
                    InstanceAction.RENAME,
                    InstanceAction.BACKUP,
                    InstanceAction.RESTORE -> {
                        // Handled by dedicated dialogs/services
                    }
                }
            } catch (e: Exception) {
                _error.value = e.message
                _isLoading.value = false
            }
        }
    }

    fun createAndShowResult(displayName: String, isRootMode: Boolean) {
        viewModelScope.launch {
            hideCreateInstanceDialog()
            createInstance(displayName, isRootMode)
                .onFailure { e ->
                    _error.value = e.message
                }
        }
    }

    suspend fun createInstance(displayName: String, isRootMode: Boolean): Result<Unit> {
        return try {
            _isCreating.value = true

            val instanceInfo = virtualizationEngine.createInstance(
                currentAppId,
                InstanceConfig(
                    displayName = displayName,
                    isRootMode = isRootMode
                )
            ).getOrThrow()

            val appName = appRepository.getAppByPackageName(currentAppId)?.appName
                ?: currentAppId
            val appIcon = appRepository.getAppByPackageName(currentAppId)?.appIcon

            val instanceEntity = InstanceEntity(
                instanceId = instanceInfo.instanceId,
                appId = currentAppId,
                appName = appName,
                appIcon = appIcon,
                displayName = displayName,
                storageUsed = 0,
                ramUsage = 0
            )

            instanceRepository.saveInstance(instanceEntity)

            _isCreating.value = false
            Result.success(Unit)
        } catch (e: Exception) {
            _isCreating.value = false
            Result.failure(e)
        }
    }
}
