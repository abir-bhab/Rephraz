// app/src/main/java/com/abirhasanakib/rephraz/engine/UserMessages.kt
package com.abirhasanakib.rephraz.engine

import com.abirhasanakib.rephraz.data.network.AiErrorKind
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Plain-language user-visible messages for all failure states.
 *
 * Ensures every failure that reaches the user produces a clear, actionable message
 * at the moment it happens — never leaving reasons buried only in Diagnostics.
 */
object UserMessages {

    const val NO_API_KEY = "No API key configured — open Rephraz to add one."
    const val NETWORK_PROBLEM = "Network problem — check connection."
    const val REQUEST_TIMED_OUT = "Request timed out — check connection and try again."
    const val RATE_LIMITED = "Too many requests — wait a moment and try again."
    const val REQUEST_TOO_LARGE = "This model's output limit is very small — try a shorter text or switch model."
    const val AUTH_INVALID = "API key rejected — open Rephraz to check your key."
    const val SERVER_ERROR = "AI service temporarily unavailable — try again shortly."
    const val EMPTY_RESPONSE = "Couldn't transform text — empty response from AI."
    const val BAD_REQUEST = "Request couldn't be processed — try again or switch model."
    const val MODEL_UNAVAILABLE_SELECTED = "This model isn't available with your key — pick another in Rephraz."
    const val WRITE_FAILED = "Couldn't replace text in this app."
    const val FIELD_CHANGED = "Text changed — replacement skipped."
    const val UNEXPECTED = "Something went wrong — please try again."

    // Plain-language status notices & captions
    const val ALREADY_LOOKS_GOOD = "Already looks good — nothing to change"
    const val UNSUPPORTED_MODEL_TYPE = "This model can't process text (wrong model type) — switch to a text model in Rephraz."
    const val SERVER_UNREACHABLE = "Can't reach the server — check that it's running or switch provider."
    const val COOLDOWN_WAIT = "Please wait a moment before trying again."
    const val STILL_PROCESSING = "Still working on your last command — please wait."

    private const val MAX_SANE_RESET_EPOCH_MS = 4_102_444_800_000L // Year 2100 UTC

    private val LOCAL_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun emptyTriggerPayload(trigger: String): String =
        "Type some text before $trigger first."

    fun providerLabel(provider: Provider?): String? = when (provider) {
        Provider.GEMINI -> "Gemini"
        Provider.GROQ -> "Groq"
        Provider.OPENAI -> "OpenAI"
        null -> null
    }

    /**
     * Plain-language caption for an account-dead / credit-less 429 (Home & Settings).
     * Example: `"OpenAI key has no credits"`.
     */
    fun noCreditsCaption(provider: Provider? = null): String {
        val label = providerLabel(provider)
        return if (label != null) "$label key has no credits" else "API key has no credits"
    }

    /**
     * Plain-language failure notice for an account-dead / credit-less 429.
     */
    fun noCreditsMessage(provider: Provider? = null): String {
        val caption = noCreditsCaption(provider)
        return "$caption — add credits or switch provider in Rephraz."
    }

    fun failureReasonCaption(
        kind: ModelFailureKind?,
        resetLabel: String = "",
        provider: Provider? = null
    ): String = when (kind) {
        ModelFailureKind.NO_CREDITS -> noCreditsCaption(provider)
        ModelFailureKind.REQUEST_TOO_LARGE -> "Model output limit too small"
        ModelFailureKind.UNSUPPORTED_MODEL_TYPE -> "Can't process text (wrong model type)"
        ModelFailureKind.MODEL_GONE -> "Model gone (404)"
        ModelFailureKind.QUOTA_OVER -> {
            val cleanReset = resetLabel.trim()
            if (cleanReset.isNotEmpty()) "Quota over · resets ~$cleanReset" else "Quota over"
        }
        ModelFailureKind.SERVER_BUSY -> "Server busy (503 / timeout)"
        ModelFailureKind.SERVER_UNREACHABLE -> "Can't reach the server"
        ModelFailureKind.RATE_LIMITED -> "Too many requests — wait a moment"
        ModelFailureKind.AUTH_ERROR -> "API key rejected"
        ModelFailureKind.OTHER, null -> "Request failed — check diagnostics"
    }

    fun formatApproxResetTime(
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String = runCatching {
        val effectiveMs = resetEpochMs ?: QuotaTracker.nextPacificMidnightEpochMs(System.currentTimeMillis())
        if (effectiveMs <= 0L || effectiveMs > MAX_SANE_RESET_EPOCH_MS) {
            return@runCatching "tomorrow"
        }
        val localZdt = Instant.ofEpochMilli(effectiveMs).atZone(zoneId)
        LOCAL_TIME_FORMATTER.format(localZdt)
    }.getOrDefault("tomorrow")

    fun dailyLimitReached(
        modelId: String?,
        resetEpochMs: Long?,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val resetLabel = formatApproxResetTime(resetEpochMs, zoneId)
        val cleanModel = modelId?.trim()?.takeIf { it.isNotEmpty() }
        return if (cleanModel != null) {
            "Daily limit reached for $cleanModel — resets ~$resetLabel. Switch model in Rephraz."
        } else {
            "Daily limit reached — resets ~$resetLabel. Switch model in Rephraz."
        }
    }

    /**
     * Format a plain-language user message for an [AiResult.Error].
     * Honors a specific [AiResult.Error.userMessage] when provided so real failure reasons
     * are never swallowed by a generic fallback.
     */
    fun forError(
        error: AiResult.Error,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String {
        val explicitMessage = error.userMessage?.trim()?.takeIf { it.isNotEmpty() }
        return when (error.kind) {
            AiErrorKind.NO_CREDITS -> explicitMessage ?: noCreditsMessage(error.provider)
            AiErrorKind.REQUEST_TOO_LARGE -> explicitMessage ?: REQUEST_TOO_LARGE
            AiErrorKind.DAILY_QUOTA_EXHAUSTED -> dailyLimitReached(error.modelId, error.resetTimeMs, zoneId)
            AiErrorKind.MODEL_UNAVAILABLE -> explicitMessage ?: MODEL_UNAVAILABLE_SELECTED
            AiErrorKind.UNSUPPORTED_MODEL_TYPE -> explicitMessage ?: UNSUPPORTED_MODEL_TYPE
            AiErrorKind.SERVER_UNREACHABLE -> explicitMessage ?: SERVER_UNREACHABLE
            AiErrorKind.RATE_LIMITED -> explicitMessage ?: RATE_LIMITED
            AiErrorKind.AUTH_INVALID -> explicitMessage ?: AUTH_INVALID
            AiErrorKind.TIMEOUT -> explicitMessage ?: REQUEST_TIMED_OUT
            AiErrorKind.NETWORK -> explicitMessage ?: NETWORK_PROBLEM
            AiErrorKind.SERVER_ERROR -> explicitMessage ?: SERVER_ERROR
            AiErrorKind.BAD_REQUEST -> explicitMessage ?: BAD_REQUEST
            AiErrorKind.EMPTY_RESPONSE -> explicitMessage ?: EMPTY_RESPONSE
            AiErrorKind.UNKNOWN -> explicitMessage ?: when {
                error.isTimeout -> REQUEST_TIMED_OUT
                error.code == 0 -> NETWORK_PROBLEM
                error.code == 401 || error.code == 403 -> AUTH_INVALID
                error.code == 404 -> MODEL_UNAVAILABLE_SELECTED
                error.code == 429 -> RATE_LIMITED
                error.code != null && error.code in 500..599 -> SERVER_ERROR
                error.code == 400 -> BAD_REQUEST
                else -> UNEXPECTED
            }
        }
    }

    /**
     * Returns a user-visible notification message for any [AiResult] that needs user feedback
     * (all errors and no-key states). Returns null on success.
     */
    fun forAiResult(
        result: AiResult,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): String? = when (result) {
        is AiResult.NoKeysConfigured -> NO_API_KEY
        is AiResult.Error -> forError(result, zoneId)
        is AiResult.Success -> null
    }
}
