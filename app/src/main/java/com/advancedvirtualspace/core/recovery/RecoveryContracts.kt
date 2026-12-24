package com.advancedvirtualspace.core.recovery

/**
 * Crash recovery contract.
 *
 * Runs on every app start (and after reboot via the BootReceiver/worker).
 * The recovery engine never deletes recent valid data: interrupted
 * operations are rolled forward or back based on their journals, instance
 * metadata is validated, storage integrity is verified, and a verified
 * backup is only used when the instance tree itself is unrecoverable.
 */
interface RecoveryEngine {

    /** Full startup pass over all instances. */
    suspend fun runStartupRecovery(): RecoverySummary

    /** Recovers a single instance (manual repair). */
    suspend fun recoverInstance(uuid: String): RecoveryResult

    /** Integrity scan for one instance, no changes applied. */
    suspend fun scanIntegrity(uuid: String): RecoveryResult

    /** True when an instance is mid-operation (torn journal present). */
    suspend fun isInterrupted(uuid: String): Boolean
}

/** Aggregate of a startup recovery pass. */
data class RecoverySummary(
    val checked: Int,
    val repaired: Int,
    val restoredFromBackup: Int,
    val untouched: Int,
    val problems: List<String>
)

/** Outcome of one instance recovery. */
data class RecoveryResult(
    val uuid: String,
    val action: RecoveryAction,
    val detail: String,
    val dataPreserved: Boolean,
    val problems: List<String> = emptyList()
)

enum class RecoveryAction {
    NONE,
    ROLLED_BACK,
    ROLLED_FORWARD,
    MARKED_DEGRADED,
    RESTORED_FROM_BACKUP,
    FAILED
}
