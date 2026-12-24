package com.advancedvirtualspace.virtualization

import com.advancedvirtualspace.virtualization.model.EngineCapabilities
import com.advancedvirtualspace.virtualization.model.InstallProgress
import com.advancedvirtualspace.virtualization.model.InstanceSpec
import com.advancedvirtualspace.virtualization.model.LaunchOptions
import com.advancedvirtualspace.virtualization.model.LaunchOutcome
import com.advancedvirtualspace.virtualization.model.ParsedApk

/**
 * A virtualization backend that can install APKs into instances, run them and
 * tear them down again. Implementations must be honest: a method may only
 * report success when the requested operation actually happened.
 *
 * Engines are stateless between calls — all durable state lives in the
 * instance storage tree (see [com.advancedvirtualspace.core.storage.InstanceStorage])
 * and the Room database, never in engine fields.
 */
interface VirtualizationEngine {

    /** One of [com.advancedvirtualspace.virtualization.model.BackendIds]. */
    val backendId: String

    /** Human readable name for settings screens and diagnostics. */
    val displayName: String

    /** Whether this backend can be used on the current device at all. */
    suspend fun isAvailable(): Boolean

    /** Full capability matrix of this backend on the current device. */
    suspend fun capabilities(): EngineCapabilities

    /**
     * Installs the parsed APK (set) into the instance identified by
     * [instance]. Must copy APKs and native libraries into the instance
     * storage tree and never overwrite unrelated data. Engines that manage
     * installation through the OS (root backend) should still stage files
     * inside the instance storage for bookkeeping and backups.
     */
    suspend fun install(
        apk: ParsedApk,
        instance: InstanceSpec,
        progress: (InstallProgress) -> Unit
    ): Result<Unit>

    /**
     * Launches the instance. Returns a failed Result with a user-presentable
     * message when the backend cannot run it — never fake success.
     */
    suspend fun launch(
        instance: InstanceSpec,
        options: LaunchOptions
    ): Result<LaunchOutcome>

    /** Stops the instance gracefully (finish activities, stop OS user work). */
    suspend fun stop(instance: InstanceSpec, force: Boolean): Result<Unit>

    /** Engine-level teardown after the storage tree has been handled. */
    suspend fun uninstall(instance: InstanceSpec): Result<Unit>

    /** Whether the instance currently has live activity/processes. */
    suspend fun isRunning(instance: InstanceSpec): Boolean

    /** Produces an honest compatibility report for the given APK. */
    suspend fun analyze(apk: ParsedApk): com.advancedvirtualspace.virtualization.model.CompatReport
}
