package com.advancedvirtualspace.ui.viewmodel

/**
 * One-shot operation outcome surfaced to the user inside a Material3
 * AlertDialog. The app deliberately has no Snackbars or Toasts: every
 * operation result must be acknowledged by the user or visibly rendered
 * as dedicated UI state.
 */
data class OpResult(
    val title: String,
    val message: String,
    val success: Boolean
)

/** Human-readable message of a failed operation (never blank). */
fun Throwable.toUserMessage(): String =
    message?.takeIf { it.isNotBlank() } ?: "${javaClass.simpleName}: unknown error"
