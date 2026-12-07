// app/src/main/java/com/abirhasanakib/fixpop/data/network/QuotaErrorClassifier.kt
package com.abirhasanakib.fixpop.data.network

import org.json.JSONObject

/**
 * Classification of HTTP 429 rate-limit / quota responses (P4).
 */
enum class RateLimitType {
    /** Daily quota exhausted (RPD / TPD / daily free tier) -> fail fast, 0 retries, mark exhausted. */
    DAILY_QUOTA,
    /** Short-window rate limit (RPM / TPM / burst) -> at most 2 short backoff retries. */
    PER_MINUTE
}

/**
 * Pure-Kotlin classifier that distinguishes daily-quota 429s from per-minute 429s
 * using response JSON details (`quotaId`, `quotaMetric`, `error.message`) and HTTP headers.
 */
object QuotaErrorClassifier {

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

    private val ZERO_LIMIT_REGEX = Regex("""\blimit\s*:\s*0\b""")
    private val ZERO_QUOTA_VALUE_REGEX = Regex(""""quotavalue"\s*:\s*"?0"?""")

    fun classify429(
        responseBody: String?,
        retryAfterHeader: String? = null,
        rateLimitResetHeader: String? = null
    ): RateLimitType {
        // 0. Zero-quota / free-tier disabled models (e.g., Pro with limit: 0 or quotaValue: "0")
        //    will never succeed on retry -> treat immediately as DAILY_QUOTA (0 retries, mark exhausted).
        if (!responseBody.isNullOrBlank()) {
            val bodyLower = responseBody.lowercase()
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

        // Google / OpenAI "You exceeded your current quota" without minute/RPM mention indicates daily/plan exhaustion
        if ("exceeded your current quota" in bodyLower || "free_tier_requests" in bodyLower) {
            return RateLimitType.DAILY_QUOTA
        }

        // Default ambiguous 429 (e.g. generic "Resource exhausted" / "Rate limit exceeded") to PER_MINUTE
        return RateLimitType.PER_MINUTE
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
