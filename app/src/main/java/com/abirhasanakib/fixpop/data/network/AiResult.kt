// app/src/main/java/com/abirhasanakib/fixpop/data/network/AiResult.kt
package com.abirhasanakib.fixpop.data.network

import com.abirhasanakib.fixpop.data.secure.KeyManager

/**
 * Structured error category for plain-language user messaging (P7) and retry/fallback handling (P4/P5).
 */
enum class AiErrorKind {
    DAILY_QUOTA_EXHAUSTED,
    RATE_LIMITED,
    MODEL_UNAVAILABLE,
    UNSUPPORTED_MODEL_TYPE,
    SERVER_UNREACHABLE,
    AUTH_INVALID,
    NETWORK,
    TIMEOUT,
    SERVER_ERROR,
    BAD_REQUEST,
    EMPTY_RESPONSE,
    UNKNOWN
}

/**
 * Sealed class representing the outcome of an AI text transformation request.
 *
 * Used by the AccessibilityService and ProcessTextActivity to determine whether to perform the
 * in-place text replacement, record engine state, or show a plain-language user message.
 */
sealed class AiResult {

    /**
     * The LLM returned a valid transformed text.
     *
     * @param text The replacement text to inject into the text field.
     * @param modelUsed The concrete model ID that produced the response.
     * @param providerUsed The provider that produced the response.
     * @param switchedFromModel Non-null when an automatic fallback switched away from an exhausted or unavailable model.
     * @param exhaustedResetTimeMs Reset epoch ms of [switchedFromModel] when a daily-quota fallback switch occurred.
     * @param switchedBecauseUnavailable True when the automatic switch occurred because [switchedFromModel] was unavailable (404) for the key.
     * @param switchedFromPinnedModel True when the request fell back away from a user-pinned model to an Auto/other-provider candidate (Item 3).
     */
    data class Success(
        val text: String,
        val modelUsed: String? = null,
        val providerUsed: KeyManager.Provider? = null,
        val switchedFromModel: String? = null,
        val exhaustedResetTimeMs: Long? = null,
        val switchedBecauseUnavailable: Boolean = false,
        val switchedFromPinnedModel: Boolean = false
    ) : AiResult()

    /**
     * The request failed.
     *
     * @param message A human-readable error description for logging/debugging.
     * @param code Optional HTTP status code from the last failed attempt (0 for network/timeout).
     * @param isTimeout True when the failure was caused by a socket or call timeout.
     * @param kind Structured error category for P7 user-facing messaging.
     * @param modelId Optional model ID involved in the failure.
     * @param resetTimeMs Optional quota reset epoch ms (for daily quota exhaustion).
     * @param isPinnedModel True if the failure occurred on a user-pinned model that was not auto-switched.
     * @param userMessage Plain-language user-visible reason for the failure (Item 12).
     */
    data class Error(
        val message: String,
        val code: Int? = null,
        val isTimeout: Boolean = false,
        val kind: AiErrorKind = if (isTimeout) AiErrorKind.TIMEOUT else AiErrorKind.UNKNOWN,
        val modelId: String? = null,
        val resetTimeMs: Long? = null,
        val isPinnedModel: Boolean = false,
        val userMessage: String? = null
    ) : AiResult()

    /**
     * No API keys are configured for the active provider.
     * The service should skip the AI call and leave the text unchanged.
     */
    data object NoKeysConfigured : AiResult()
}
