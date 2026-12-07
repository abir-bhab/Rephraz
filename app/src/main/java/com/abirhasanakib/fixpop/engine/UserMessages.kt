// app/src/main/java/com/abirhasanakib/fixpop/engine/UserMessages.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.network.AiErrorKind
import com.abirhasanakib.fixpop.data.network.AiResult
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Plain-language user-visible messages for all failure and automatic fallback states (P7).
 *
 * Ensures every failure that reaches the user produces a clear, actionable message
 * at the moment it happens — never leaving reasons buried only in Diagnostics.
 */
object UserMessages {

    const val NO_API_KEY = "No API key configured — open FixPop to add one."
    const val NETWORK_PROBLEM = "Network problem — check connection."
    const val REQUEST_TIMED_OUT = "Request timed out — check connection and try again."
    const val RATE_LIMITED = "Too many requests — wait a moment and try again."
    const val AUTH_INVALID = "API key rejected — open FixPop to check your key."
    const val SERVER_ERROR = "AI service temporarily unavailable — try again shortly."
    const val EMPTY_RESPONSE = "Couldn't transform text — empty response from AI."
    const val BAD_REQUEST = "Request couldn't be processed — try again or switch model."
    const val MODEL_UNAVAILABLE_PINNED = "This model isn't available with your key — pick another in FixPop."
    const val MODEL_UNAVAILABLE_ALL = "No available Gemini models for your key — open FixPop to refresh models."
    const val WRITE_FAILED = "Couldn't replace text in this app."
    const val FIELD_CHANGED = "Text changed — replacement skipped."
    const val UNEXPECTED = "Something went wrong — please try again."

    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun formatApproxResetTime(
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val effectiveMs = resetEpochMs ?: QuotaTracker.nextPacificMidnightEpochMs(System.currentTimeMillis())
        val localZdt = Instant.ofEpochMilli(effectiveMs).atZone(zoneId)
        return LOCAL_TIME_FORMATTER.format(localZdt)
    }

    fun dailyLimitSwitched(
        fromModel: String,
        toModel: String,
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val resetLabel = formatApproxResetTime(resetEpochMs, zoneId)
        return "Daily limit reached for $fromModel — resets ~$resetLabel. Switched to $toModel."
    }

    fun dailyLimitPinned(
        modelId: String,
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val resetLabel = formatApproxResetTime(resetEpochMs, zoneId)
        return "Daily limit reached for $modelId — resets ~$resetLabel. Unpin model in FixPop to use fallback."
    }

    fun dailyLimitAllExhausted(
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val resetLabel = formatApproxResetTime(resetEpochMs, zoneId)
        return "Daily limit reached for all available models — resets ~$resetLabel."
    }

    fun modelUnavailableSwitched(fromModel: String, toModel: String): String =
        "$fromModel isn't available with your key. Switched to $toModel."

    /**
     * Format a plain-language user message for an [AiResult.Error].
     */
    fun forError(
        error: AiResult.Error,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = when (error.kind) {
        AiErrorKind.DAILY_QUOTA_EXHAUSTED -> {
            if (error.isPinnedModel && !error.modelId.isNullOrBlank()) {
                dailyLimitPinned(error.modelId, error.resetTimeMs, zoneId)
            } else {
                dailyLimitAllExhausted(error.resetTimeMs, zoneId)
            }
        }
        AiErrorKind.MODEL_UNAVAILABLE -> {
            if (error.isPinnedModel) MODEL_UNAVAILABLE_PINNED else MODEL_UNAVAILABLE_ALL
        }
        AiErrorKind.RATE_LIMITED -> RATE_LIMITED
        AiErrorKind.AUTH_INVALID -> AUTH_INVALID
        AiErrorKind.TIMEOUT -> REQUEST_TIMED_OUT
        AiErrorKind.NETWORK -> NETWORK_PROBLEM
        AiErrorKind.SERVER_ERROR -> SERVER_ERROR
        AiErrorKind.BAD_REQUEST -> BAD_REQUEST
        AiErrorKind.EMPTY_RESPONSE -> EMPTY_RESPONSE
        AiErrorKind.UNKNOWN -> when {
            error.isTimeout -> REQUEST_TIMED_OUT
            error.code == 0 -> NETWORK_PROBLEM
            error.code == 401 || error.code == 403 -> AUTH_INVALID
            error.code == 404 -> if (error.isPinnedModel) MODEL_UNAVAILABLE_PINNED else MODEL_UNAVAILABLE_ALL
            error.code == 429 -> RATE_LIMITED
            error.code != null && error.code in 500..599 -> SERVER_ERROR
            error.code == 400 -> BAD_REQUEST
            else -> UNEXPECTED
        }
    }

    /**
     * Returns a user-visible notification message for any [AiResult] that needs user feedback
     * (all errors, no-key states, and automatic daily-limit/unavailable model switches).
     * Returns null on normal success.
     */
    fun forAiResult(
        result: AiResult,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? = when (result) {
        is AiResult.NoKeysConfigured -> NO_API_KEY
        is AiResult.Error -> forError(result, zoneId)
        is AiResult.Success -> {
            val from = result.switchedFromModel
            val to = result.modelUsed
            if (!from.isNullOrBlank() && !to.isNullOrBlank() && from != to) {
                if (result.switchedBecauseUnavailable) {
                    modelUnavailableSwitched(from, to)
                } else {
                    dailyLimitSwitched(from, to, result.exhaustedResetTimeMs, zoneId)
                }
            } else {
                null
            }
        }
    }
}
