// app/src/main/java/com/swiftslate/data/network/AiResult.kt
package com.swiftslate.data.network

/**
 * Sealed class representing the outcome of an AI text transformation request.
 *
 * Used by the AccessibilityService to determine whether to perform the
 * in-place text replacement or show an error state.
 */
sealed class AiResult {

    /**
     * The LLM returned a valid transformed text.
     * @param text The replacement text to inject into the text field.
     */
    data class Success(val text: String) : AiResult()

    /**
     * The request failed after exhausting all retry attempts and key rotations.
     * @param message A human-readable error description for logging/debugging.
     * @param code Optional HTTP status code from the last failed attempt (0 for network/timeout).
     * @param isTimeout True when the failure was caused by a socket or call timeout.
     */
    data class Error(
        val message: String,
        val code: Int? = null,
        val isTimeout: Boolean = false
    ) : AiResult()

    /**
     * No API keys are configured for the active provider.
     * The service should skip the AI call and leave the text unchanged.
     */
    data object NoKeysConfigured : AiResult()
}
