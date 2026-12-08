// app/src/main/java/com/abirhasanakib/fixpop/data/network/QuotaErrorClassifier.kt
package com.abirhasanakib.fixpop.data.network

import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCatalog
import org.json.JSONObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException

/**
 * Classification of HTTP 429 rate-limit / quota / billing responses.
 */
enum class RateLimitType {
    /** Account or key has no credits / insufficient quota / inactive billing -> fail fast, 0 retries. */
    NO_CREDITS,
    /** Daily quota exhausted (RPD / TPD / daily free tier) -> fail fast, 0 retries, mark exhausted. */
    DAILY_QUOTA,
    /** Short-window rate limit (RPM / TPM / burst) -> bounded short backoff retry. */
    PER_MINUTE
}

/**
 * Pure-Kotlin classifier that distinguishes:
 * - account-dead / no-credits / billing 429s (`NO_CREDITS`),
 * - daily-quota 429s (`DAILY_QUOTA`) vs per-minute 429s (`PER_MINUTE`) using response JSON details
 *   (`quotaId`, `quotaMetric`, `error.message`, `error.code`, `error.type`) and HTTP headers,
 * - unsupported / non-text model errors (speech, audio, TTS, STT, embedding, modality mismatch)
 *   so they are NEVER misclassified as daily quota, and
 * - unreachable server exceptions (connection refused, DNS failure, no route to host).
 */
object QuotaErrorClassifier {

    private val NO_CREDITS_INDICATORS = listOf(
        "no credits remaining",
        "no credits",
        "out of credits",
        "insufficient credits",
        "insufficient_credits",
        "insufficient_quota",
        "credit balance is too low",
        "credit balance",
        "add credits",
        "purchase credits",
        "billing_not_active",
        "billing_hard_limit_reached",
        "billing hard limit",
        "billing is not active",
        "account is not active",
        "payment required",
        "please add a payment method",
        "hard limit has been reached"
    )

    private val DAILY_INDICATORS = listOf(
        "perday",
        "per_day",
        "per day",
        "requestsperday",
        "tokensperday",
        "daily",
        "rpd",
        "tpd",
        "day_limit"
    )

    private val PER_MINUTE_INDICATORS = listOf(
        "perminute",
        "per_minute",
        "per minute",
        "requestsperminute",
        "tokensperminute",
        "rpm",
        "tpm"
    )

    private val UNSUPPORTED_MODEL_TYPE_INDICATORS = listOf(
        "not a chat model",
        "does not support chat",
        "does not support text generation",
        "does not support text",
        "not supported for chat",
        "not supported for text",
        "model is not supported for chat",
        "chat completions not supported",
        "unsupported model",
        "unsupported_model",
        "invalid_model_type",
        "model_not_supported",
        "text-to-speech",
        "speech-to-text",
        "speech model",
        "speech generation",
        "audio model",
        "audio generation",
        "tts model",
        "transcription model",
        "voice model",
        "embedding model",
        "image generation model",
        "only supports audio",
        "only supports speech",
        "requires audio",
        "expects audio",
        "use the audio",
        "audio endpoint",
        "v1/audio",
        "/audio/speech",
        "/audio/transcriptions",
        "requested modalities",
        "output modalities",
        "response modalities",
        "unsupported modality",
        "modalities"
    )

    private val UNREACHABLE_SOCKET_INDICATORS = listOf(
        "failed to connect",
        "connection refused",
        "econnrefused",
        "network is unreachable",
        "enetunreach",
        "host is unreachable",
        "ehostunreach",
        "no route to host"
    )

    private val ZERO_LIMIT_REGEX = Regex("""\blimit\s*:\s*0\b""")
    private val ZERO_QUOTA_VALUE_REGEX = Regex(""""quotavalue"\s*:\s*"?0"?""")

    fun classify429(
        responseBody: String?,
        retryAfterHeader: String? = null,
        rateLimitResetHeader: String? = null
    ): RateLimitType {
        // 0. Inspect body for account-dead / no-credits / billing errors, zero-quota limits,
        //    and structured Google Gemini QuotaFailure details.
        if (!responseBody.isNullOrBlank()) {
            val bodyLower = responseBody.lowercase()

            // Explicit account-dead / no-credits / insufficient_quota / billing-inactive 429s
            // (e.g. OpenAI "You have no credits remaining", "insufficient_quota").
            if (isNoCreditsBody(bodyLower)) {
                return RateLimitType.NO_CREDITS
            }

            // Zero-quota / free-tier disabled models (e.g., Pro with limit: 0 or quotaValue: "0")
            // will never succeed on retry -> treat immediately as DAILY_QUOTA (0 retries, mark exhausted).
            if (isZeroLimitBody(bodyLower)) {
                return RateLimitType.DAILY_QUOTA
            }

            // 1. Inspect structured Google Gemini QuotaFailure details first (most authoritative)
            val structured = inspectStructuredQuotaDetails(responseBody)
            if (structured != null) return structured
        }

        // 2. Check headers for long reset durations (>= 5 minutes or hours indicate daily quota)
        val retryAfterSeconds = parseRetryAfterSeconds(retryAfterHeader)
        if (retryAfterSeconds != null && retryAfterSeconds >= 300L) {
            return RateLimitType.DAILY_QUOTA
        }
        if (!rateLimitResetHeader.isNullOrBlank()) {
            val resetLower = rateLimitResetHeader.trim().lowercase()
            if (resetLower.contains("h") && !resetLower.startsWith("0h")) {
                return RateLimitType.DAILY_QUOTA
            }
        }

        // 3. Inspect body text / error message
        val bodyLower = responseBody?.lowercase().orEmpty()
        val hasDailyText = DAILY_INDICATORS.any { it in bodyLower }
        val hasPerMinuteText = PER_MINUTE_INDICATORS.any { it in bodyLower }

        if (hasDailyText && !hasPerMinuteText) {
            return RateLimitType.DAILY_QUOTA
        }
        if (hasDailyText && hasPerMinuteText) {
            // If both words appear, check whether a daily quota violation is explicitly named
            return RateLimitType.DAILY_QUOTA
        }
        if (hasPerMinuteText) {
            return RateLimitType.PER_MINUTE
        }

        // OpenAI-style billing/quota message without Google free-tier/daily indicators -> NO_CREDITS
        if ("exceeded your current quota" in bodyLower &&
            "billing" in bodyLower &&
            "free_tier" !in bodyLower
        ) {
            return RateLimitType.NO_CREDITS
        }

        // Google free-tier quota message without minute/RPM mention indicates daily/plan exhaustion
        if ("exceeded your current quota" in bodyLower || "free_tier_requests" in bodyLower) {
            return RateLimitType.DAILY_QUOTA
        }

        // Default ambiguous 429 (e.g. generic "Resource exhausted" / "Rate limit exceeded") to PER_MINUTE
        return RateLimitType.PER_MINUTE
    }

    private fun isNoCreditsBody(bodyLower: String): Boolean {
        return NO_CREDITS_INDICATORS.any { it in bodyLower }
    }

    /**
     * Returns true iff an HTTP error response indicates that the selected model cannot process
     * text/chat generation (e.g., speech/TTS/STT/audio/embedding/modality mismatch) rather than
     * a quota exhaustion or generic payload error (Items 3 & 12).
     */
    fun isUnsupportedModelTypeError(
        httpCode: Int,
        errorMsg: String?,
        responseBody: String?,
        modelId: String? = null,
        provider: Provider? = null
    ): Boolean {
        if (httpCode !in setOf(400, 405, 422, 501)) return false

        val combined = "${errorMsg.orEmpty()} ${responseBody.orEmpty()}".lowercase()
        if (UNSUPPORTED_MODEL_TYPE_INDICATORS.any { it in combined }) {
            return true
        }

        // If a known non-text model (e.g., speech/TTS like canopylabs/orpheus-v1-english)
        // is rejected with HTTP 400/422, classify honestly as UNSUPPORTED_MODEL_TYPE.
        if (httpCode in setOf(400, 422) && !modelId.isNullOrBlank() && provider != null) {
            if (!ModelCatalog.isTextGenerationModel(modelId, provider)) {
                return true
            }
        }
        return false
    }

    /**
     * Returns true iff [throwable] (or its cause chain) indicates the provider server/host
     * cannot be reached at all (connection refused, DNS failure, no route to host).
     *
     * Deliberately excludes mid-stream / stale-socket resets (`EOFException`, `Connection reset`)
     * so those still trigger client pool reset + bounded retry.
     */
    fun isServerUnreachableException(throwable: Throwable): Boolean {
        var current: Throwable? = throwable
        var depth = 0
        while (current != null && depth < 6) {
            when (current) {
                is ConnectException,
                is UnknownHostException,
                is NoRouteToHostException -> return true
                is SocketException -> {
                    val msg = current.message?.lowercase().orEmpty()
                    if (UNREACHABLE_SOCKET_INDICATORS.any { it in msg }) {
                        return true
                    }
                }
            }
            current = current.cause
            depth++
        }
        return false
    }

    /**
     * Extract a reset timestamp if `Retry-After` gives a long delay; otherwise fall back to [defaultResetEpochMs].
     */
    fun resolveResetEpochMs(
        retryAfterHeader: String?,
        nowMs: Long,
        defaultResetEpochMs: Long
    ): Long {
        val seconds = parseRetryAfterSeconds(retryAfterHeader)
        return if (seconds != null && seconds >= 300L) {
            nowMs + seconds * 1_000L
        } else {
            defaultResetEpochMs
        }
    }

    private fun isZeroLimitBody(bodyLower: String): Boolean {
        return ZERO_LIMIT_REGEX.containsMatchIn(bodyLower) ||
            ZERO_QUOTA_VALUE_REGEX.containsMatchIn(bodyLower)
    }

    private fun inspectStructuredQuotaDetails(responseBody: String): RateLimitType? {
        return runCatching {
            val json = JSONObject(responseBody)
            val error = json.optJSONObject("error") ?: return null
            val details = error.optJSONArray("details") ?: return null
            var sawPerMinute = false
            for (i in 0 until details.length()) {
                val detail = details.optJSONObject(i) ?: continue
                val violations = detail.optJSONArray("violations") ?: continue
                for (j in 0 until violations.length()) {
                    val v = violations.optJSONObject(j) ?: continue
                    val quotaValue = v.optString("quotaValue", "").trim()
                    if (quotaValue == "0") {
                        return RateLimitType.DAILY_QUOTA
                    }
                    val quotaId = v.optString("quotaId", "").lowercase()
                    val quotaMetric = v.optString("quotaMetric", "").lowercase()
                    val combined = "$quotaId $quotaMetric"
                    if (DAILY_INDICATORS.any { it in combined }) {
                        return RateLimitType.DAILY_QUOTA
                    }
                    if (PER_MINUTE_INDICATORS.any { it in combined }) {
                        sawPerMinute = true
                    }
                }
            }
            if (sawPerMinute) RateLimitType.PER_MINUTE else null
        }.getOrNull()
    }

    private fun parseRetryAfterSeconds(header: String?): Long? {
        val trimmed = header?.trim() ?: return null
        return trimmed.toLongOrNull()
    }
}
