package com.advancedvirtualspace.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.advancedvirtualspace.core.instance.InstanceManager
import com.advancedvirtualspace.core.library.AppImporter
import com.advancedvirtualspace.core.library.InstalledAppsSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Backing store for the full-screen clone picker (the Parallel Space "+"
 * flow). Owns the installed-app list and the whole one-tap clone pipeline:
 * import the installed APK into the library, create the instance, and
 * hand the result back to the caller as an event.
 */
@HiltViewModel
class PickerViewModel @Inject constructor(
    private val instanceManager: InstanceManager,
    private val appImporter: AppImporter,
    private val installedAppsSource: InstalledAppsSource
) : ViewModel() {

    /** What the picker is cloning right now (shown as an inline indicator). */
    data class Cloning(val appLabel: String)

    /** One-shot outcomes of a clone attempt. */
    sealed interface Event {
        data object Done : Event
        data class Failed(val text: String) : Event
    }

    val pickerApps = MutableStateFlow<List<InstalledAppsSource.InstalledApp>>(emptyList())
    val pickerLoading = MutableStateFlow(false)
    val cloning = MutableStateFlow<Cloning?>(null)

    /** Package names that already have at least one clone (badge in list). */
    val clonedPackages: StateFlow<Set<String>> = instanceManager.instancesFlow()
        .map { list -> list.map { it.appId }.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _events = Channel<Event>(Channel.BUFFERED)
    val events = _events.receiveAsFlow()

    init {
        loadPickerApps()
    }

    fun loadPickerApps() {
        if (pickerLoading.value) return
        viewModelScope.launch {
            pickerLoading.value = true
            pickerApps.value = installedAppsSource.launchableApps()
            pickerLoading.value = false
        }
    }

    /**
     * The whole clone flow in one tap: copy the installed APK into the
     * library, create an instance, report [Event.Done], then launch the
     * clone best-effort in the background.
     */
    fun cloneFromInstalled(packageName: String) {
        if (cloning.value != null) return
        viewModelScope.launch {
            val label = pickerApps.value.firstOrNull { it.packageName == packageName }?.label
                ?: packageName
            cloning.value = Cloning(label)
            val app = appImporter.importInstalled(packageName).getOrElse { t ->
                cloneFailed(label, t.message ?: "import failed")
                return@launch
            }
            val instance = instanceManager.createInstance(app.id, null, null).getOrElse { t ->
                cloneFailed(label, t.message ?: "could not create the clone")
                return@launch
            }
            cloning.value = null
            _events.send(Event.Done)
            // Best-effort launch: the card exists either way; a failed
            // launch is reported to engine logs instead of failing the clone.
            // NonCancellable: this ViewModel dies the moment we pop back to
            // home, but the launch pipeline must run to completion.
            withContext(NonCancellable) {
                instanceManager.launchInstance(instance.instanceId)
            }
        }
    }

    private suspend fun cloneFailed(label: String, why: String) {
        cloning.value = null
        _events.send(Event.Failed("$label: $why"))
    }
}
