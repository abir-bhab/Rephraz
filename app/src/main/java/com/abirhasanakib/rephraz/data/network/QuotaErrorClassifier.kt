// app/src/main/java/com/abirhasanakib/rephraz/data/network/QuotaErrorClassifier.kt
package com.abirhasanakib.rephraz.data.network

import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.ModelCatalog
import org.json.JSONObject
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.UnknownHostException

import kotlin.math.ceil

/**
 * Classification of HTTP 429 rate-limit / quota / billing responses.
 */
enum class RateLimitType {
    /** Account or key has no credits / insufficient quota / inactive billing -> fail fast, 0 retries. */
    NO_CREDITS,
    /** Request exceeds model's token/output-token limit (e.g. Groq OTPM / "Request too large" / "reduce max_tokens"). */
    REQUEST_TOO_LARGE,
    /** Daily quota exhausted (RPD / TPD / daily free tier) -> fail fast, 0 retries, mark exhausted. */
    DAILY_QUOTA,
    /** Short-window rate limit (RPM / TPM / burst) -> wait provider-stated delay within command budget. */
    PER_MINUTE
}

/**
 * Pure-Kotlin classifier that distinguishes:
 * - account-dead / no-credits / billing 429s (`NO_CREDITS`),
 * - oversized-request / OTPM / reduce-max_tokens 429s (`REQUEST_TOO_LARGE`),
 * - daily-quota 429s (`DAILY_QUOTA`) vs per-minute 429s (`PER_MINUTE`) using response JSON details
 *   (`quotaId`, `quotaMetric`, `error.message`, `error.code`, `error.type`) and HTTP headers,
 * - provider-stated retry delays (`try again in Xs`, `Retry-After`) and stated token limits (`Limit N`),
 * - unsupported / non-text model errors (speech, audio, TTS, STT, embedding, modality mismatch)
 *   so they are NEVER misclassified as daily quota, and
 * - unreachable server exceptions (connection refused, DNS failure, no route to host).
 */
object QuotaErrorClassifier {

    internal const val MIN_REDUCED_MAX_TOKENS = 32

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

    private val REQUEST_TOO_LARGE_INDICATORS = listOf(
        "request too large",
        "otpm",
        "output tokens per minute",
        "output_tokens_per_minute",
        "reduce max_tokens",
        "reduce `max_tokens`",
        "reduce maxoutputtokens",
        "reduce your message or max_tokens",
        "please reduce your message size"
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
    private val TOKEN_LIMIT_REGEX = Regex("""\blimit\s*[:=]?\s*(\d[\d,]*)""", RegexOption.IGNORE_CASE)
    private val RETRY_DELAY_MS_REGEX = Regex(
        """(?:try\s+again\s+in|retry\s+(?:again\s+)?(?:in|after)|wait\s+(?:for\s+)?)\s*(\d+(?:\.\d+)?)\s*ms\b""",
        RegexOption.IGNORE_CASE
    )
    private val RETRY_DELAY_MIN_SEC_REGEX = Regex(
        """(?:try\s+again\s+in|retry\s+(?:again\s+)?(?:in|after)|wait\s+(?:for\s+)?)\s*(\d+)\s*m(?!s)(?:in(?:ute)?s?)?\s*(?:(\d+(?:\.\d+)?)\s*s(?:ec(?:ond)?s?)?)?""",
        RegexOption.IGNORE_CASE
    )
    private val RETRY_DELAY_SEC_REGEX = Regex(
        """(?:try\s+again\s+in|retry\s+(?:again\s+)?(?:in|after)|wait\s+(?:for\s+)?)\s*(\d+(?:\.\d+)?)\s*s(?:ec(?:ond)?s?)?\b""",
        RegexOption.IGNORE_CASE
    )
    private val STRUCTURED_RETRY_DELAY_REGEX = Regex(
        """"retryDelay"\s*:\s*"(\d+(?:\.\d+)?)s"""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Classify any HTTP 429 response in strict precedence order:
     * (a) NO_CREDITS -> (b) REQUEST_TOO_LARGE -> (c) DAILY_QUOTA -> (d) PER_MINUTE.
     */
    fun classify429(
        responseBody: String?,
        retryAfterHeader: String? = null,
        rateLimitResetHeader: String? = null
    ): RateLimitType {
        val bodyLower = responseBody?.lowercase().orEmpty()

        // (a) Account-dead / no-credits / insufficient_quota / billing-inactive 429s
        if (bodyLower.isNotEmpty()) {
            if (isNoCreditsBody(bodyLower)) {
                return RateLimitType.NO_CREDITS
            }
            if ("exceeded your current quota" in bodyLower &&
                "billing" in bodyLower &&
                "free_tier" !in bodyLower
            ) {
                return RateLimitType.NO_CREDITS
            }
        }

        // (b) Oversized request / OTPM / reduce max_tokens 429s — waiting cannot fix these
        if (bodyLower.isNotEmpty() && isRequestTooLargeBody(bodyLower)) {
            return RateLimitType.REQUEST_TOO_LARGE
        }

        // (c) Daily-quota / zero-limit 429s (structured details, headers, or body indicators)
        if (!responseBody.isNullOrBlank()) {
            if (isZeroLimitBody(bodyLower)) {
                return RateLimitType.DAILY_QUOTA
            }

            val structured = inspectStructuredQuotaDetails(responseBody)
            if (structured != null) return structured
        }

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

        val hasDailyText = DAILY_INDICATORS.any { it in bodyLower }
        val hasPerMinuteText = PER_MINUTE_INDICATORS.any { it in bodyLower }

        if (hasDailyText) {
            return RateLimitType.DAILY_QUOTA
        }
        if (hasPerMinuteText) {
            return RateLimitType.PER_MINUTE
        }

        // Google free-tier quota message without minute/RPM mention indicates daily/plan exhaustion
        if ("exceeded your current quota" in bodyLower || "free_tier_requests" in bodyLower) {
            return RateLimitType.DAILY_QUOTA
        }

        // (d) Default ambiguous 429 (e.g. generic "Resource exhausted" / "Rate limit exceeded") to PER_MINUTE
        return RateLimitType.PER_MINUTE
    }

    /**
     * Parse the provider's stated retry wait duration in milliseconds from a PER_MINUTE 429
     * error body (e.g. `"Please try again in 6.24s"`, `"try again in 2s"`, `"retryDelay": "4s"`)
     * and/or the numeric `Retry-After` header (seconds form).
     *
     * Returns null when neither body nor header specifies a positive wait duration.
     */
    fun parseRetryDelayMs(
        responseBody: String?,
        retryAfterHeader: String? = null
    ): Long? {
        val bodyDelayMs = parseRetryDelayFromBodyMs(responseBody)
        val headerDelayMs = parseRetryAfterDelayMs(retryAfterHeader)
        return when {
            bodyDelayMs != null && headerDelayMs != null -> maxOf(bodyDelayMs, headerDelayMs)
            bodyDelayMs != null -> bodyDelayMs
            else -> headerDelayMs
        }
    }

    private fun parseRetryDelayFromBodyMs(responseBody: String?): Long? {
        if (responseBody.isNullOrBlank()) return null

        RETRY_DELAY_MS_REGEX.find(responseBody)?.let { match ->
            val ms = match.groupValues[1].toDoubleOrNull()
            if (ms != null && ms.isFinite() && ms > 0.0) {
                return ceil(ms).toLong().coerceAtLeast(1L)
            }
        }

        RETRY_DELAY_MIN_SEC_REGEX.find(responseBody)?.let { match ->
            val mins = match.groupValues[1].toLongOrNull()
            val secs = match.groupValues.getOrNull(2)?.takeIf { it.isNotEmpty() }?.toDoubleOrNull() ?: 0.0
            if (mins != null && mins >= 0L && secs.isFinite() && secs >= 0.0) {
                val totalMs = mins * 60_000L + ceil(secs * 1_000.0).toLong()
                if (totalMs > 0L) return totalMs
            }
        }

        RETRY_DELAY_SEC_REGEX.find(responseBody)?.let { match ->
            val secs = match.groupValues[1].toDoubleOrNull()
            if (secs != null && secs.isFinite() && secs > 0.0) {
                return ceil(secs * 1_000.0).toLong().coerceAtLeast(1L)
            }
        }

        STRUCTURED_RETRY_DELAY_REGEX.find(responseBody)?.let { match ->
            val secs = match.groupValues[1].toDoubleOrNull()
            if (secs != null && secs.isFinite() && secs > 0.0) {
                return ceil(secs * 1_000.0).toLong().coerceAtLeast(1L)
            }
        }

        return null
    }

    private fun parseRetryAfterDelayMs(header: String?): Long? {
        val secs = header?.trim()?.toDoubleOrNull() ?: return null
        if (!secs.isFinite() || secs <= 0.0) return null
        return ceil(secs * 1_000.0).toLong().coerceAtLeast(1L)
    }

    /**
     * Parse the stated token limit from a `REQUEST_TOO_LARGE` error body (e.g. `"Limit 1000"`).
     * Returns null when no positive integer limit can be parsed.
     */
    fun parseTokenLimit(responseBody: String?): Int? {
        if (responseBody.isNullOrBlank()) return null
        val match = TOKEN_LIMIT_REGEX.find(responseBody) ?: return null
        val digits = match.groupValues[1].replace(",", "")
        return digits.toIntOrNull()?.takeIf { it > 0 }
    }

    /**
     * Compute a reduced `maxOutputTokens` value that fits safely below [statedLimit]
     * (leaving a 15% safety margin, clamped to 16..256 tokens).
     * Returns null when [statedLimit] is too small to accommodate a usable output budget.
     */
    fun computeReducedMaxTokens(statedLimit: Int): Int? {
        if (statedLimit <= 0) return null
        val margin = (statedLimit * 15 / 100).coerceIn(16, 256)
        val reduced = minOf(statedLimit - margin, statedLimit - 1)
        return if (reduced >= MIN_REDUCED_MAX_TOKENS) reduced else null
    }

    private fun isNoCreditsBody(bodyLower: String): Boolean {
        return NO_CREDITS_INDICATORS.any { it in bodyLower }
    }

    private fun isRequestTooLargeBody(bodyLower: String): Boolean {
        return REQUEST_TOO_LARGE_INDICATORS.any { it in bodyLower }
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
