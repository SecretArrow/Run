package com.advancedvirtualspace.virtualization

import com.advancedvirtualspace.core.settings.SettingsRepository
import com.advancedvirtualspace.core.util.EngineLog
import com.advancedvirtualspace.data.entity.InstanceEntity
import com.advancedvirtualspace.virtualization.container.ContainerEngine
import com.advancedvirtualspace.virtualization.model.BackendIds
import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.virtualization.root.RootMultiUserEngine
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Owns backend selection: manual preference with automatic detection
 * fallback. Engines are keyed by [com.advancedvirtualspace.virtualization.model.BackendIds].
 */
@Singleton
class EngineRegistry @Inject constructor(
    private val containerEngine: ContainerEngine,
    private val rootEngine: RootMultiUserEngine,
    private val settings: SettingsRepository
) {

    /** All registered engines. */
    fun all(): List<VirtualizationEngine> = listOf(containerEngine, rootEngine)

    fun engine(backendId: String): VirtualizationEngine = when (backendId) {
        BackendIds.ROOT_MULTIUSER -> rootEngine
        else -> containerEngine
    }

    /** The backend an instance is bound to. */
    fun engineFor(instance: InstanceEntity): VirtualizationEngine =
        engine(instance.backendId)

    /**
     * Resolves the backend to use for a NEW instance: the user's explicit
     * choice when auto-detection is off; otherwise the best available
     * backend (root wins when genuinely available, else container).
     */
    suspend fun resolveBackend(): VirtualizationEngine {
        val current = settings.current()
        return if (!current.autoBackend && current.preferredBackend == BackendIds.ROOT_MULTIUSER) {
            val root = rootEngine
            if (root.isAvailable()) root else {
                EngineLog.w("EngineRegistry", "Root backend preferred but unavailable; falling back")
                containerEngine
            }
        } else {
            if (rootEngine.isAvailable()) rootEngine else containerEngine
        }
    }

    suspend fun capabilities(): List<EngineCapabilities> =
        all().map { it.capabilities() }

    companion object {
        const val TAG = "EngineRegistry"
    }
}
