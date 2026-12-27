package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.library.InstalledAppsSource
import com.advancedvirtualspace.data.entity.InstanceEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Home = the Parallel Space screen: one grid of clone cards and a "+"
 * that opens the installed-app picker. Everything else (manual import,
 * backups, diagnostics) lives behind Settings.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val appImporter: AppImporter,
    private val installedAppsSource: InstalledAppsSource
) : ViewModel() {

    /** One clone card on the home grid. */
    data class CloneCard(
        val uuid: String,
        val displayName: String,
        val packageName: String,
        val createdAt: Long
    )

    /** What the "+" picker is doing right now. */
    data class Cloning(val appLabel: String)

    sealed interface Message {
        data class Error(val text: String) : Message
        data class Cloned(val label: String) : Message
        data class Launched(val label: String) : Message
        data class Deleted(val label: String) : Message
    }

    private val allInstances = instanceManager.instancesFlow()
    private val allApps = instanceManager.appsFlow()

    /** Clone cards, newest first — the only thing the home grid needs. */
    val cards: StateFlow<List<CloneCard>> = combine(allInstances, allApps) { instances, _ ->
        instances.map { it.toCard() }.sortedByDescending { it.createdAt }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Package names that already have at least one clone. */
    val clonedPackages: StateFlow<Set<String>> = allInstances
        .map { list -> list.map { it.appId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Picker contents, loaded when the sheet opens. */
    val pickerApps = MutableStateFlow<List<InstalledAppsSource.InstalledApp>>(emptyList())
    val pickerLoading = MutableStateFlow(false)

    val cloning = MutableStateFlow<Cloning?>(null)

    // Channel (not StateFlow): StateFlow conflates, so a fast "cloned"
    // followed by "Opening" would drop the first message on the floor.
    private val _message = Channel<Message>(Channel.BUFFERED)
    val message = _message.receiveAsFlow()

    fun loadPickerApps() {
        if (pickerLoading.value) return
        viewModelScope.launch {
            pickerLoading.value = true
            pickerApps.value = installedAppsSource.launchableApps()
            pickerLoading.value = false
        }
    }

    /**
     * The whole Parallel Space clone flow in one tap: copy the installed
     * APK into the library, create an instance, and launch it.
     */
    fun cloneFromInstalled(packageName: String) {
        if (cloning.value != null) return
        viewModelScope.launch {
            val label = pickerApps.value.firstOrNull { it.packageName == packageName }?.label
                ?: packageName
            cloning.value = Cloning(label)
            val app = appImporter.importInstalled(packageName).getOrElse { t ->
                failClone(label, t.message ?: "import failed")
                return@launch
            }
            val instance = instanceManager.createInstance(app.id, null, null).getOrElse { t ->
                failClone(label, t.message ?: "could not create the clone")
                return@launch
            }
            cloning.value = null
            _message.send(Message.Cloned(label))
            // Best-effort: the card exists either way; a failed launch
            // reports its own error instead of failing the clone.
            instanceManager.launchInstance(instance.instanceId).onFailure { t ->
                _message.send(Message.Error(t.message ?: "Launch failed"))
            }
        }
    }

    private suspend fun failClone(label: String, why: String) {
        cloning.value = null
        _message.send(Message.Error("$label: $why"))
    }

    fun launch(card: CloneCard) {
        viewModelScope.launch {
            instanceManager.launchInstance(card.uuid).onSuccess {
                _message.send(Message.Launched(card.displayName))
            }.onFailure { t ->
                _message.send(Message.Error(t.message ?: "Launch failed"))
            }
        }
    }

    fun rename(card: CloneCard, newName: String) {
        viewModelScope.launch {
            instanceManager.renameInstance(card.uuid, newName).onFailure { t ->
                _message.send(Message.Error(t.message ?: "Rename failed"))
            }
        }
    }

    fun duplicate(card: CloneCard) {
        viewModelScope.launch {
            instanceManager.duplicateInstance(card.uuid, null).onSuccess {
                _message.send(Message.Cloned(card.displayName))
            }.onFailure { t ->
                _message.send(Message.Error(t.message ?: "Clone failed"))
            }
        }
    }

    fun delete(card: CloneCard) {
        viewModelScope.launch {
            instanceManager.deleteInstance(card.uuid).onSuccess {
                _message.send(Message.Deleted(card.displayName))
            }.onFailure { t ->
                _message.send(Message.Error(t.message ?: "Delete failed"))
            }
        }
    }

    private fun InstanceEntity.toCard() = CloneCard(
        uuid = instanceId,
        displayName = displayName,
        packageName = appId,
        createdAt = createdAt.time
    )
}
