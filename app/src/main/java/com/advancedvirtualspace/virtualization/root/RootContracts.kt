package com.advancedvirtualspace.virtualization.root

/**
 * Minimal root shell contract. Implementations must never log the commands'
 * output to system logcat in full, and must always run commands with an
 * explicit timeout.
 */
interface RootShell {

    /** Whether a working `su` binary is present and grants us root. */
    fun isRootAvailable(): Boolean

    /** Where su was found, for diagnostics. */
    fun suPath(): String?

    /** Runs a command as root; exit code and outputs are captured. */
    suspend fun exec(command: String, timeoutMs: Long = 15_000): RootResult
}

/** Result of one root command. */
data class RootResult(
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String
) {
    val success: Boolean get() = exitCode == 0
}
