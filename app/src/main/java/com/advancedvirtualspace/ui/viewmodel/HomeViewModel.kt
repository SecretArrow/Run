package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.data.entity.InstanceEntity
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Home = the Parallel Space screen: one grid of clone cards and a "+" * that opens the clone picker (its own screen, [PickerViewModel]). Cloning
 * itself lives there; this model runs the cards: launch, rename, duplicate,
 * delete.
 */
@HiltViewModel
class HomeViewModel @Inject constructor(
    private val instanceManager: InstanceManager
) : ViewModel() {

    /** One clone card on the home grid. */
    data class CloneCard(
        val uuid: String,
        val displayName: String,
        val packageName: String,
        val createdAt: Long
    )

    sealed interface Message {
        data class Error(val text: String) : Message
        data class Cloned(val label: String) : Message
        data class Launched(val label: String) : Message
        data class Deleted(val label: String) : Message
    }

    /** Clone cards, newest first — the only thing the home grid needs. */
    val cards: StateFlow<List<CloneCard>> = combine(
        instanceManager.instancesFlow(),
        instanceManager.appsFlow()
    ) { instances, _ ->
        instances.map { it.toCard() }.sortedByDescending { it.createdAt }
    }
        .onEach { cards ->
            EngineLog.d(
                TAG,
                "cards emitted: ${cards.joinToString { it.displayName }}"
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    // Channel (not StateFlow): StateFlow conflates, so a fast "cloned"
    // followed by "Opening" would drop the first message on the floor.
    private val _message = Channel<Message>(Channel.BUFFERED)
    val message = _message.receiveAsFlow()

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

    private companion object {
        const val TAG = "HomeViewModel"
    }
}
