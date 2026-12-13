// app/src/main/java/com/abirhasanakib/rephraz/data/network/AiProviderClient.kt
package com.abirhasanakib.rephraz.data.network

import android.util.Log
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.ModelCandidate
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelDescriptor
import com.abirhasanakib.rephraz.engine.ModelFailureKind
import com.abirhasanakib.rephraz.engine.ModelFamily
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.UserMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Generic OkHttp-based LLM client supporting Google Gemini, Groq, and
 * OpenAI-compatible endpoints (Ollama, LM Studio, etc.).
 *
 * Key behaviors:
 * - Manual model selection only: executes strictly on the single model resolved by
 *   [ModelPreferences.resolvePlan] (per-command pin -> selected model -> starter default).
 *   Never falls back to another model or another provider.
 * - Applies per-family thinking control according to active [SpeedMode] on the chosen model:
 *   - `GEMINI_3`: always sends `generationConfig.thinkingConfig.thinkingLevel` (`minimal`/`low`/`high`
 *     for Flash/Lite; `low`/`medium`/`high` for Pro), NEVER `thinkingBudget`.
 *   - `GEMINI_2_5`: sends `thinkingConfig.thinkingBudget = 0` on Fast/Balanced, omits on Quality.
 *   - `GEMMA` / `GEMINI_LEGACY` / `OTHER`: omits `thinkingConfig`.
 * - Enforces bounded timeouts (`CONNECT=5s`, `READ=8s`, `CALL=9s`), `MAX_RETRIES=2` (1 initial + 1
 *   same-model retry for transient 429-RPM/5xx/timeout), and an overall `15_000ms` deadline budget.
 * - Fails fast with 0 retries on no-credits 429, daily-quota 429, 404 model-unavailable,
 *   unsupported model type, unreachable server, and single-key auth errors.
 * - Records honest success/failure telemetry and latency into [QuotaTracker] for display while
 *   preserving attempt-based internal quota protection.
 * - Enforces output faithfulness, same-language/same-script parity (including Bangla),
 *   multi-language translation accuracy in [SYSTEM_GUARDRAIL], and current-date grounding (Item 13).
 * - Never exposes full API keys in URLs, logs, or diagnostics (last 4 characters only).
 */
class AiProviderClient(
    private val keyManager: KeyManager,
    private val quotaTracker: QuotaTracker = QuotaTracker.createForTesting(),
    private val modelPreferences: ModelPreferences = ModelPreferences.createForTesting(),
    private val clientFactory: () -> OkHttpClient = ::buildDefaultHttpClient,
    private val geminiUrlBuilder: ((String) -> String)? = null,
    private val geminiModelUrlBuilder: (modelId: String, apiKey: String) -> String = { modelId, _ ->
        "$GEMINI_BASE_URL/$modelId:generateContent"
    },
    private val geminiModelsListUrl: String = GEMINI_BASE_URL,
    private val groqChatUrl: String = GROQ_CHAT_URL,
    private val groqModelsListUrl: String = GROQ_MODELS_URL,
    private val retryDelayMs: (Int) -> Long = { attempt -> 300L * (1L shl (attempt - 1).coerceAtMost(2)) },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val currentDateProvider: () -> LocalDate = { LocalDate.now() },
    private val onKeyValidationResult: ((Provider, Boolean) -> Unit)? = null,
    private val onDiagnostic: ((tag: String, detail: String) -> Unit)? = null,
    private val overallBudgetMs: Long = OVERALL_BUDGET_MS
) : TextTransformClient {

    companion object {
        private const val TAG = "AiProviderClient"

        // Endpoint templates
        private const val GEMINI_BASE_URL =
            "https://generativelanguage.googleapis.com/v1beta/models"
        const val DEFAULT_GEMINI_MODEL = ModelCatalog.DEFAULT_GEMINI_MODEL
        private const val GROQ_CHAT_URL =
            "https://api.groq.com/openai/v1/chat/completions"
        private const val GROQ_MODELS_URL =
            "https://api.groq.com/openai/v1/models"

        // Bounded same-model retry limits & total command deadline budget
        internal const val MAX_RETRIES = 2 // 1 initial + at most 1 retry on the SAME model for transient 429-RPM/OTPM/5xx/timeout/IO
        internal const val MAX_RPM_RETRIES = 1 // at most 1 retry for per-minute 429
        internal const val MAX_REQUEST_TOO_LARGE_RETRIES = 1 // at most 1 reduced-max_tokens retry for OTPM / Request too large 429
        internal const val DEFAULT_MAX_OUTPUT_TOKENS = 4096
        internal const val PER_MINUTE_WAIT_BUFFER_MS = 300L // small safety buffer added to provider-stated per-minute wait
        private const val MIN_RETRY_EXECUTION_MARGIN_MS = 500L // leave room inside total budget for the retry round-trip
        private const val MAX_RPM_BACKOFF_MS = 1_500L
        internal const val OVERALL_BUDGET_MS = 15_000L // Hard wall-clock cap well under 25s

        // Bounded timeout configuration (seconds)
        internal const val CONNECT_TIMEOUT = 5L
        internal const val READ_TIMEOUT = 8L
        internal const val WRITE_TIMEOUT = 5L
        internal const val CALL_TIMEOUT = 9L
        private const val PING_INTERVAL = 20L
        private const val POOL_MAX_IDLE_CONNECTIONS = 4
        private const val POOL_KEEP_ALIVE_SECONDS = 90L

        private const val MAX_DIAGNOSTIC_ERROR_CHARS = 300

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val CURRENT_DATE_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.US)

        private val API_KEY_TOKEN_REGEX =
            Regex("""\b(?:AIza[A-Za-z0-9_-]{12,}|gsk_[A-Za-z0-9_-]{12,}|sk-[A-Za-z0-9_-]{12,})\b""")
        private val QUERY_KEY_REGEX =
            Regex("""([?&]key=)[^&\s"']+""", RegexOption.IGNORE_CASE)

        /**
         * Strict output-faithfulness, same-language/same-script, and translation-accuracy system guardrail
         * sent with EVERY command (Items 8 & 15).
         */
        internal const val SYSTEM_GUARDRAIL =
            "You are a faithful text transformation engine. You receive an instruction and the user's original text. " +
                "Transform ONLY the user's original text and nothing else. " +
                "Preserve the original meaning, facts, names, numbers, and context. " +
                "Apply ONLY the exact change named by the instruction " +
                "(e.g., fix grammar/spelling only, shorten with the same content, or apply a formal tone with the same content). " +
                "Never invent new content, never add unrelated text, and never drift to a different message. " +
                "SAME-LANGUAGE AND SAME-SCRIPT RULE: Always respond in the exact same language and script as the user's input text " +
                "(for example, Bangla text in Bangla script must return Bangla text in Bangla script — never silently translate to English " +
                "or transliterate to Latin/Banglish, and the same rule protects every other input language), " +
                "UNLESS the instruction explicitly asks to translate or transliterate into another target language or script. " +
                "TRANSLATION FAITHFULNESS RULE: When an instruction asks to translate, produce natural, accurate, idiomatic text " +
                "in the requested target language while preserving every fact, name, number, tone, and nuance without omitting or inventing details. " +
                "Output ONLY the transformed text with no quotes, backticks, markdown, code blocks, " +
                "conversational intros (e.g., 'Here is...', 'Sure!'), explanations, or disclaimers; " +
                "if empty or unprocessable, return the input unchanged."

        /**
         * Explicit current-date context line formatted strictly with [Locale.US] (Item 13).
         */
        internal fun formatCurrentDateContext(date: LocalDate): String {
            val formatted = CURRENT_DATE_FORMATTER.format(date)
            return "Current date: $formatted. For time-sensitive questions, answer as of this date. " +
                "Do not include or mention this date in rewrite or editing outputs unless the user's text asks for it."
        }

        /**
         * Full system context sent with every request across all providers (guardrail + current date).
         */
        internal fun buildSystemContext(date: LocalDate): String =
            "$SYSTEM_GUARDRAIL\n\n${formatCurrentDateContext(date)}"

        /**
         * Build the default OkHttpClient tuned for mobile LLM latency with
         * tight bounded timeouts, HTTP/2 ping keepalive, and modest connection pooling.
         */
        fun buildDefaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT, TimeUnit.SECONDS)
            .pingInterval(PING_INTERVAL, TimeUnit.SECONDS)
            .connectionPool(
                ConnectionPool(
                    POOL_MAX_IDLE_CONNECTIONS,
                    POOL_KEEP_ALIVE_SECONDS,
                    TimeUnit.SECONDS
                )
            )
            .retryOnConnectionFailure(true)
            .build()

        internal fun describeThinkingControl(candidate: ModelCandidate, provider: Provider): String {
            if (provider != Provider.GEMINI) return "none"
            return when (ModelCatalog.modelFamily(candidate.modelId, provider)) {
                ModelFamily.GEMINI_3 ->
                    "thinkingLevel=${ModelCatalog.gemini3ThinkingLevel(candidate.speedMode, candidate.modelId)}"
                ModelFamily.GEMINI_2_5 ->
                    if (candidate.thinkingOff) "thinkingBudget=0" else "none"
                ModelFamily.GEMMA, ModelFamily.GEMINI_LEGACY, ModelFamily.OTHER -> "none"
            }
        }

        internal fun formatWaitSeconds(ms: Long): String =
            String.format(java.util.Locale.US, "%.1fs", ms.coerceAtLeast(0L) / 1_000.0)

        internal fun mapToModelFailureKind(kind: AiErrorKind): ModelFailureKind = when (kind) {
            AiErrorKind.NO_CREDITS -> ModelFailureKind.NO_CREDITS
            AiErrorKind.REQUEST_TOO_LARGE -> ModelFailureKind.REQUEST_TOO_LARGE
            AiErrorKind.UNSUPPORTED_MODEL_TYPE -> ModelFailureKind.UNSUPPORTED_MODEL_TYPE
            AiErrorKind.MODEL_UNAVAILABLE -> ModelFailureKind.MODEL_GONE
            AiErrorKind.DAILY_QUOTA_EXHAUSTED -> ModelFailureKind.QUOTA_OVER
            AiErrorKind.SERVER_ERROR, AiErrorKind.TIMEOUT -> ModelFailureKind.SERVER_BUSY
            AiErrorKind.SERVER_UNREACHABLE -> ModelFailureKind.SERVER_UNREACHABLE
            AiErrorKind.RATE_LIMITED -> ModelFailureKind.RATE_LIMITED
            AiErrorKind.AUTH_INVALID -> ModelFailureKind.AUTH_ERROR
            AiErrorKind.NETWORK,
            AiErrorKind.BAD_REQUEST,
            AiErrorKind.EMPTY_RESPONSE,
            AiErrorKind.UNKNOWN -> ModelFailureKind.OTHER
        }

        internal fun buildUserMessage(
            kind: AiErrorKind,
            provider: Provider? = null,
            modelId: String? = null,
            code: Int? = null,
            detail: String? = null,
            resetTimeMs: Long? = null
        ): String = when (kind) {
            AiErrorKind.NO_CREDITS -> UserMessages.noCreditsMessage(provider)
            AiErrorKind.REQUEST_TOO_LARGE -> UserMessages.REQUEST_TOO_LARGE
            AiErrorKind.UNSUPPORTED_MODEL_TYPE -> UserMessages.UNSUPPORTED_MODEL_TYPE
            AiErrorKind.SERVER_UNREACHABLE -> UserMessages.SERVER_UNREACHABLE
            AiErrorKind.MODEL_UNAVAILABLE -> UserMessages.MODEL_UNAVAILABLE_SELECTED
            AiErrorKind.DAILY_QUOTA_EXHAUSTED -> UserMessages.dailyLimitReached(modelId, resetTimeMs)
            AiErrorKind.RATE_LIMITED -> UserMessages.RATE_LIMITED
            AiErrorKind.AUTH_INVALID -> UserMessages.AUTH_INVALID
            AiErrorKind.TIMEOUT -> UserMessages.REQUEST_TIMED_OUT
            AiErrorKind.NETWORK -> UserMessages.NETWORK_PROBLEM
            AiErrorKind.SERVER_ERROR -> UserMessages.SERVER_ERROR
            AiErrorKind.EMPTY_RESPONSE -> UserMessages.EMPTY_RESPONSE
            AiErrorKind.BAD_REQUEST -> {
                val cleanDetail = detail?.trim()?.take(140).orEmpty()
                val label = listOfNotNull(provider?.name, modelId).joinToString("/")
                when {
                    cleanDetail.isNotEmpty() && label.isNotEmpty() ->
                        "Request rejected by $label: $cleanDetail"
                    cleanDetail.isNotEmpty() ->
                        "Request rejected: $cleanDetail"
                    else ->
                        "Request rejected (HTTP ${code ?: 400}) — switch model or check input."
                }
            }
            AiErrorKind.UNKNOWN -> {
                val cleanDetail = detail?.trim()?.take(140).orEmpty()
                when {
                    cleanDetail.isNotEmpty() && code != null && code > 0 ->
                        "Request failed (HTTP $code): $cleanDetail"
                    cleanDetail.isNotEmpty() ->
                        "Request failed: $cleanDetail"
                    code != null && code > 0 ->
                        "Request failed with HTTP $code — try again or switch model."
                    else -> UserMessages.UNEXPECTED
                }
            }
        }

        internal fun sanitizeDiagnosticText(
            raw: String,
            apiKey: String? = null,
            maxChars: Int = MAX_DIAGNOSTIC_ERROR_CHARS
        ): String {
            var cleaned = raw.replace(Regex("""[\r\n\t]+"""), " ").trim()
            val trimmedKey = apiKey?.trim().orEmpty()
            if (trimmedKey.length >= 6 && cleaned.contains(trimmedKey)) {
                cleaned = cleaned.replace(trimmedKey, "…${trimmedKey.takeLast(4)}")
            }
            cleaned = API_KEY_TOKEN_REGEX.replace(cleaned) { match ->
                "…${match.value.takeLast(4)}"
            }
            cleaned = QUERY_KEY_REGEX.replace(cleaned) { match ->
                "${match.groupValues[1]}***"
            }
            return cleaned.take(maxChars)
        }
    }

    private sealed class SingleRequestOutcome {
        data class Success(val text: String, val latencyMs: Long) : SingleRequestOutcome()
        data class NoCredits429(val message: String) : SingleRequestOutcome()
        data class RequestTooLarge429(val message: String, val statedLimit: Int?) : SingleRequestOutcome()
        data class DailyQuota429(val message: String, val resetEpochMs: Long) : SingleRequestOutcome()
        data class PerMinute429(val message: String, val retryDelayMs: Long?) : SingleRequestOutcome()
        data class ModelUnavailable(val message: String, val code: Int = 404) : SingleRequestOutcome()
        data class UnsupportedModelType(val message: String, val code: Int) : SingleRequestOutcome()
        data class ServerUnreachable(val message: String) : SingleRequestOutcome()
        data class AuthFailure(val code: Int, val message: String) : SingleRequestOutcome()
        data class TransientFailure(val error: AiResult.Error) : SingleRequestOutcome()
        data class PermanentFailure(val error: AiResult.Error) : SingleRequestOutcome()
    }

    private val clientLock = Any()

    @Volatile
    private var httpClient: OkHttpClient = clientFactory()

    override fun resetClient(reason: String) {
        val oldClient = synchronized(clientLock) {
            val previous = httpClient
            httpClient = clientFactory()
            previous
        }
        runCatching { oldClient.connectionPool.evictAll() }
        onDiagnostic?.invoke("NET_RESET", reason)
        Log.w(TAG, "OkHttpClient reset ($reason)")
    }

    // ──────────────────────────────────────────────
    // Public API: Model Discovery (P2)
    // ──────────────────────────────────────────────

    /**
     * Fetch the models available to the user's configured key from the provider's API,
     * persisting them in [modelPreferences] and falling back to the built-in catalog offline.
     */
    suspend fun fetchAvailableModels(
        provider: Provider = keyManager.getActiveProvider()
    ): List<ModelDescriptor> = withContext(Dispatchers.IO) {
        val openAiBaseUrl = keyManager.getOpenAiBaseUrl()
        val apiKey = keyManager.getKeys(provider).firstOrNull()
            ?: return@withContext modelPreferences.getAvailableModels(provider, openAiBaseUrl)

        try {
            val request = when (provider) {
                Provider.GEMINI -> Request.Builder()
                    .url(geminiModelsListUrl)
                    .get()
                    .header("x-goog-api-key", apiKey)
                    .build()
                Provider.GROQ -> Request.Builder()
                    .url(groqModelsListUrl)
                    .get()
                    .header("Authorization", "Bearer $apiKey")
                    .build()
                Provider.OPENAI -> {
                    val baseUrl = openAiBaseUrl.trimEnd('/')
                    Request.Builder()
                        .url("$baseUrl/models")
                        .get()
                        .header("Authorization", "Bearer $apiKey")
                        .build()
                }
            }

            val response = httpClient.executeAsync(request)
            response.use { resp ->
                val body = resp.body?.string()
                if (resp.code == 401 || resp.code == 403) {
                    onKeyValidationResult?.invoke(provider, false)
                    onDiagnostic?.invoke("MODELS_ERR", "${provider.name} HTTP ${resp.code}")
                    return@withContext modelPreferences.getAvailableModels(provider, openAiBaseUrl)
                }
                if (!resp.isSuccessful || body.isNullOrBlank()) {
                    onDiagnostic?.invoke("MODELS_ERR", "${provider.name} HTTP ${resp.code}")
                    return@withContext modelPreferences.getAvailableModels(provider, openAiBaseUrl)
                }

                onKeyValidationResult?.invoke(provider, true)
                val parsed = when (provider) {
                    Provider.GEMINI -> ModelCatalog.parseGoogleModelsResponse(body)
                    Provider.GROQ, Provider.OPENAI -> ModelCatalog.parseOpenAiModelsResponse(body, provider)
                }
                if (parsed.isNotEmpty()) {
                    val keyFp = KeyManager.keyFingerprint(apiKey)
                    val unavailable = quotaTracker.getUnavailableModelsForKey(keyFp)
                    modelPreferences.updateFetchedModels(provider, parsed, dropUnavailable = unavailable)
                    val available = modelPreferences.getAvailableModels(provider, openAiBaseUrl)
                    val normUnavailable = unavailable.map { ModelCatalog.normalizeModelId(it) }.toSet()
                    val droppedCount = parsed.count { ModelCatalog.normalizeModelId(it.id) in normUnavailable }
                    onDiagnostic?.invoke("MODELS_OK", "${provider.name} count=${available.size} dropped=$droppedCount")
                    available
                } else {
                    modelPreferences.getAvailableModels(provider, openAiBaseUrl)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onDiagnostic?.invoke("MODELS_OFFLINE", "${provider.name} ${e.javaClass.simpleName}")
            modelPreferences.getAvailableModels(provider, openAiBaseUrl)
        }
    }

    /**
     * Honest result of validating a candidate API key before saving it.
     */
    sealed class KeyValidationOutcome {
        data class Valid(val models: List<ModelDescriptor>) : KeyValidationOutcome()
        data object InvalidKey : KeyValidationOutcome()
        data object NoCredits : KeyValidationOutcome()
        data object NoConnection : KeyValidationOutcome()
        data class OtherError(val message: String) : KeyValidationOutcome()
    }

    /**
     * Live-validate a candidate [apiKey] for [provider] BEFORE persisting it so bad keys are never
     * saved as working. Distinguishes invalid key (401/403), valid key with no credits (402 / billing 429),
     * and no connection / timeout cleanly.
     */
    suspend fun validateCandidateKey(
        provider: Provider,
        apiKey: String,
        openAiBaseUrl: String = keyManager.getOpenAiBaseUrl()
    ): KeyValidationOutcome = withContext(Dispatchers.IO) {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) return@withContext KeyValidationOutcome.InvalidKey

        try {
            val request = when (provider) {
                Provider.GEMINI -> Request.Builder()
                    .url(geminiModelsListUrl)
                    .get()
                    .header("x-goog-api-key", cleanKey)
                    .build()
                Provider.GROQ -> Request.Builder()
                    .url(groqModelsListUrl)
                    .get()
                    .header("Authorization", "Bearer $cleanKey")
                    .build()
                Provider.OPENAI -> {
                    val baseUrl = openAiBaseUrl.trimEnd('/')
                    Request.Builder()
                        .url("$baseUrl/models")
                        .get()
                        .header("Authorization", "Bearer $cleanKey")
                        .build()
                }
            }

            val response = httpClient.executeAsync(request)
            response.use { resp ->
                val body = resp.body?.string().orEmpty()
                when {
                    resp.code == 401 || resp.code == 403 -> {
                        onDiagnostic?.invoke("KEY_CHECK_INVALID", "${provider.name} HTTP ${resp.code}")
                        KeyValidationOutcome.InvalidKey
                    }
                    resp.code == 402 -> {
                        onDiagnostic?.invoke("KEY_CHECK_NO_CREDITS", "${provider.name} HTTP 402")
                        KeyValidationOutcome.NoCredits
                    }
                    resp.code == 429 -> {
                        val lower = body.lowercase(Locale.US)
                        val isCredits = "insufficient_quota" in lower ||
                            "billing" in lower ||
                            "credit" in lower ||
                            "exceeded your current quota" in lower
                        if (isCredits) {
                            onDiagnostic?.invoke("KEY_CHECK_NO_CREDITS", "${provider.name} HTTP 429 credits")
                            KeyValidationOutcome.NoCredits
                        } else {
                            // Rate-limited 429 on /models still proves auth passed
                            KeyValidationOutcome.Valid(modelPreferences.getAvailableModels(provider, openAiBaseUrl))
                        }
                    }
                    resp.isSuccessful -> {
                        val parsed = when (provider) {
                            Provider.GEMINI -> ModelCatalog.parseGoogleModelsResponse(body)
                            Provider.GROQ, Provider.OPENAI -> ModelCatalog.parseOpenAiModelsResponse(body, provider)
                        }
                        onDiagnostic?.invoke("KEY_CHECK_OK", "${provider.name} count=${parsed.size}")
                        KeyValidationOutcome.Valid(parsed)
                    }
                    else -> {
                        onDiagnostic?.invoke("KEY_CHECK_ERR", "${provider.name} HTTP ${resp.code}")
                        KeyValidationOutcome.OtherError("Could not verify key right now. Try again.")
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            onDiagnostic?.invoke("KEY_CHECK_OFFLINE", "${provider.name} ${e.javaClass.simpleName}")
            KeyValidationOutcome.NoConnection
        } catch (e: Exception) {
            onDiagnostic?.invoke("KEY_CHECK_ERR", "${provider.name} ${e.javaClass.simpleName}")
            KeyValidationOutcome.NoConnection
        }
    }

    // ──────────────────────────────────────────────
    // Public API: Text Transformation
    // ──────────────────────────────────────────────

    /**
     * Execute an AI text transformation using a command's predefined instruction and trigger.
     */
    suspend fun transform(payloadText: String, command: AiCommand): AiResult =
        transform(payloadText, command.instruction, command.trigger)

    /**
     * Execute an AI text transformation using a dynamically resolved command (e.g. `?translate:es`).
     */
    suspend fun transform(payloadText: String, command: DynamicAiCommand): AiResult =
        transform(payloadText, command.instruction, command.trigger)

    override suspend fun transform(text: String, instruction: String): AiResult =
        transform(text, instruction, trigger = null)

    override suspend fun transform(
        text: String,
        instruction: String,
        trigger: String?
    ): AiResult = withContext(Dispatchers.IO) {
        val activeProvider = keyManager.getActiveProvider()
        val activeKeys = keyManager.getKeys(activeProvider)
        if (activeKeys.isEmpty()) {
            return@withContext AiResult.NoKeysConfigured
        }

        val deadlineNanos = System.nanoTime() + overallBudgetMs.coerceAtLeast(1_000L) * 1_000_000L
        val activeKeyFp = keyManager.getActiveKeyFingerprint(activeProvider)
        val plan = modelPreferences.resolvePlan(
            provider = activeProvider,
            trigger = trigger,
            openAiBaseUrl = keyManager.getOpenAiBaseUrl()
        )
        // Manual selection only: run strictly on the single resolved model.
        // Never attempt a second model or a second provider.
        val candidate = plan.candidates.first()

        if (activeKeyFp != null && quotaTracker.isUnavailableForKey(activeKeyFp, candidate.modelId)) {
            onDiagnostic?.invoke(
                "MODEL_UNAVAILABLE",
                "${activeProvider.name}/${candidate.modelId} pinned=${candidate.pinned} cached=true"
            )
            return@withContext AiResult.Error(
                message = "Model ${candidate.modelId} is not available for your API key",
                code = 404,
                isTimeout = false,
                kind = AiErrorKind.MODEL_UNAVAILABLE,
                modelId = candidate.modelId,
                isPinnedModel = candidate.pinned,
                userMessage = UserMessages.MODEL_UNAVAILABLE_SELECTED,
                provider = activeProvider
            )
        }

        if (quotaTracker.isExhausted(candidate.modelId)) {
            val resetMs = quotaTracker.getExhaustedUntilMs(candidate.modelId)
                ?: quotaTracker.nextResetEpochMs()
            onDiagnostic?.invoke(
                "QUOTA_BLOCKED",
                "${activeProvider.name}/${candidate.modelId} pinned=${candidate.pinned} cached=true"
            )
            return@withContext AiResult.Error(
                message = "Daily quota exhausted for model ${candidate.modelId}",
                code = 429,
                isTimeout = false,
                kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                modelId = candidate.modelId,
                resetTimeMs = resetMs,
                isPinnedModel = candidate.pinned,
                userMessage = UserMessages.dailyLimitReached(candidate.modelId, resetMs),
                provider = activeProvider
            )
        }

        executeModelWithRetries(
            provider = activeProvider,
            candidate = candidate,
            payloadText = text,
            instruction = instruction,
            trigger = trigger,
            isPinned = candidate.pinned,
            deadlineNanos = deadlineNanos
        )
    }

    private fun remainingBudgetMs(deadlineNanos: Long): Long =
        ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

    // ──────────────────────────────────────────────
    // Single-Model Execution with Bounded Same-Model Retry & Deadline Policy
    // ──────────────────────────────────────────────

    private suspend fun executeModelWithRetries(
        provider: Provider,
        candidate: ModelCandidate,
        payloadText: String,
        instruction: String,
        trigger: String?,
        isPinned: Boolean,
        deadlineNanos: Long
    ): AiResult {
        val keys = keyManager.getKeys(provider)
        if (keys.isEmpty()) return AiResult.NoKeysConfigured

        val totalKeys = keys.size
        val triedKeys = mutableSetOf<String>()
        val learnedCap = quotaTracker.getLearnedOutputCap(provider, candidate.modelId)
        var activeMaxOutputTokens = learnedCap?.coerceIn(
            QuotaErrorClassifier.MIN_REDUCED_MAX_TOKENS,
            DEFAULT_MAX_OUTPUT_TOKENS
        ) ?: DEFAULT_MAX_OUTPUT_TOKENS
        var rpmRetriesUsed = 0
        var requestTooLargeRetriesUsed = 0
        var lastError: AiResult.Error? = null

        for (attempt in 1..MAX_RETRIES) {
            if (attempt > 1 && remainingBudgetMs(deadlineNanos) <= 0L) {
                break
            }

            val apiKey = keyManager.getNextKey(provider)
                ?: return AiResult.NoKeysConfigured
            val keyFp = KeyManager.keyFingerprint(apiKey)
            triedKeys.add(apiKey)

            val thinkingDesc = describeThinkingControl(candidate, provider)
            val capSuffix = if (activeMaxOutputTokens != DEFAULT_MAX_OUTPUT_TOKENS) {
                " max_tokens=$activeMaxOutputTokens"
            } else {
                ""
            }
            Log.d(
                TAG,
                "Attempt $attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                    "mode=${candidate.speedMode.name} thinking=$thinkingDesc pinned=$isPinned$capSuffix"
            )
            onDiagnostic?.invoke(
                "NET_REQ",
                "${provider.name}/${candidate.modelId} mode=${candidate.speedMode.name} " +
                    "thinking=$thinkingDesc pinned=$isPinned attempt=$attempt/$MAX_RETRIES$capSuffix"
            )

            when (
                val outcome = executeSingleRequest(
                    provider = provider,
                    candidate = candidate,
                    apiKey = apiKey,
                    payloadText = payloadText,
                    instruction = instruction,
                    deadlineNanos = deadlineNanos,
                    maxOutputTokens = activeMaxOutputTokens
                )
            ) {
                is SingleRequestOutcome.Success -> {
                    quotaTracker.recordSuccess(candidate.modelId, outcome.latencyMs, keyFingerprint = keyFp)
                    onKeyValidationResult?.invoke(provider, true)
                    return AiResult.Success(
                        text = outcome.text,
                        modelUsed = candidate.modelId,
                        providerUsed = provider
                    )
                }

                is SingleRequestOutcome.NoCredits429 -> {
                    // Account-dead / no-credits 429 -> 0 retries, fail fast, record honest NO_CREDITS reason
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.NO_CREDITS, keyFingerprint = keyFp)
                    onDiagnostic?.invoke(
                        "NO_CREDITS",
                        "${provider.name}/${candidate.modelId}"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.NO_CREDITS,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.noCreditsMessage(provider),
                        provider = provider
                    )
                }

                is SingleRequestOutcome.RequestTooLarge429 -> {
                    // Oversized request / OTPM 429 -> shrink maxOutputTokens under stated limit and retry ONCE.
                    // Never resend an identical oversized request and never apply per-minute wait behaviour.
                    val statedLimit = outcome.statedLimit
                    val reducedMaxTokens = statedLimit?.let { QuotaErrorClassifier.computeReducedMaxTokens(it) }
                    val remaining = remainingBudgetMs(deadlineNanos)
                    val canShrinkAndRetry = requestTooLargeRetriesUsed < MAX_REQUEST_TOO_LARGE_RETRIES &&
                        attempt < MAX_RETRIES &&
                        remaining > 0L &&
                        reducedMaxTokens != null &&
                        reducedMaxTokens < activeMaxOutputTokens

                    if (canShrinkAndRetry) {
                        val nextMaxTokens = reducedMaxTokens!!
                        requestTooLargeRetriesUsed++
                        val previousMaxTokens = activeMaxOutputTokens
                        activeMaxOutputTokens = nextMaxTokens
                        quotaTracker.recordLearnedOutputCap(provider, candidate.modelId, nextMaxTokens)
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                                "code=429 type=REQUEST_TOO_LARGE limit=$statedLimit max_tokens=$nextMaxTokens prev_max_tokens=$previousMaxTokens"
                        )
                        continue
                    }

                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.REQUEST_TOO_LARGE, keyFingerprint = keyFp)
                    onDiagnostic?.invoke(
                        "REQUEST_TOO_LARGE",
                        "${provider.name}/${candidate.modelId} type=REQUEST_TOO_LARGE limit=${statedLimit ?: "unknown"} max_tokens=$activeMaxOutputTokens"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.REQUEST_TOO_LARGE,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.REQUEST_TOO_LARGE,
                        provider = provider
                    )
                }

                is SingleRequestOutcome.DailyQuota429 -> {
                    // Daily-quota / limit-0 429 -> 0 retries, fail fast, record exhausted state
                    val recordedReset = quotaTracker.markExhausted(candidate.modelId, outcome.resetEpochMs)
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.QUOTA_OVER, keyFingerprint = keyFp)
                    onDiagnostic?.invoke(
                        "QUOTA_EXHAUSTED",
                        "${provider.name}/${candidate.modelId} reset=$recordedReset"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                        modelId = candidate.modelId,
                        resetTimeMs = recordedReset,
                        isPinnedModel = isPinned,
                        userMessage = buildUserMessage(
                            kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                            provider = provider,
                            modelId = candidate.modelId,
                            resetTimeMs = recordedReset
                        ),
                        provider = provider
                    )
                }

                is SingleRequestOutcome.ModelUnavailable -> {
                    // HTTP 404 / deprecated model -> 0 retries, persist per-key unavailability
                    quotaTracker.markUnavailableForKey(keyFp, candidate.modelId)
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.MODEL_GONE, keyFingerprint = keyFp)
                    val safeDetail = sanitizeDiagnosticText(outcome.message, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)
                    onDiagnostic?.invoke(
                        "MODEL_UNAVAILABLE",
                        "${provider.name}/${candidate.modelId} key=…${apiKey.takeLast(4)}: $safeDetail"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = 404,
                        isTimeout = false,
                        kind = AiErrorKind.MODEL_UNAVAILABLE,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.MODEL_UNAVAILABLE_SELECTED,
                        provider = provider
                    )
                }

                is SingleRequestOutcome.UnsupportedModelType -> {
                    // Non-text / speech / TTS / modality error -> 0 retries, NEVER daily quota
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.UNSUPPORTED_MODEL_TYPE, keyFingerprint = keyFp)
                    val safeDetail = sanitizeDiagnosticText(outcome.message, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)
                    onDiagnostic?.invoke(
                        "UNSUPPORTED_MODEL",
                        "${provider.name}/${candidate.modelId} HTTP ${outcome.code}: $safeDetail"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = outcome.code,
                        isTimeout = false,
                        kind = AiErrorKind.UNSUPPORTED_MODEL_TYPE,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.UNSUPPORTED_MODEL_TYPE,
                        provider = provider
                    )
                }

                is SingleRequestOutcome.ServerUnreachable -> {
                    // Connection refused / DNS failure / no route -> 0 retries, fail fast honestly
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.SERVER_UNREACHABLE, keyFingerprint = keyFp)
                    onDiagnostic?.invoke(
                        "NET_UNREACHABLE",
                        "${provider.name}/${candidate.modelId}: ${outcome.message.take(MAX_DIAGNOSTIC_ERROR_CHARS)}"
                    )
                    return AiResult.Error(
                        message = outcome.message,
                        code = 0,
                        isTimeout = false,
                        kind = AiErrorKind.SERVER_UNREACHABLE,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.SERVER_UNREACHABLE,
                        provider = provider
                    )
                }

                is SingleRequestOutcome.PerMinute429 -> {
                    // Genuine per-minute rate limit -> wait provider-stated delay (+buffer) within total budget,
                    // retry the SAME model once, and only mark failed if this command ultimately fails.
                    val error = AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.RATE_LIMITED,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.RATE_LIMITED,
                        provider = provider
                    )
                    lastError = error
                    val remaining = remainingBudgetMs(deadlineNanos)
                    if (rpmRetriesUsed < MAX_RPM_RETRIES && attempt < MAX_RETRIES && remaining > 0L) {
                        val statedDelayMs = outcome.retryDelayMs
                        if (statedDelayMs != null) {
                            val waitMs = statedDelayMs + PER_MINUTE_WAIT_BUFFER_MS
                            if (waitMs + MIN_RETRY_EXECUTION_MARGIN_MS > remaining) {
                                onDiagnostic?.invoke(
                                    "NET_RETRY_SKIP",
                                    "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                                        "code=429 wait=${formatWaitSeconds(statedDelayMs)} remaining=${formatWaitSeconds(remaining)} reason=PER_MINUTE"
                                )
                                quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.RATE_LIMITED, keyFingerprint = keyFp)
                                return error
                            }
                            rpmRetriesUsed++
                            onDiagnostic?.invoke(
                                "NET_RETRY",
                                "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                                    "code=429 wait=${formatWaitSeconds(statedDelayMs)} actualWait=${formatWaitSeconds(waitMs)} reason=PER_MINUTE"
                            )
                            delay(waitMs)
                            continue
                        } else {
                            rpmRetriesUsed++
                            val backoffMs = minOf(retryDelayMs(attempt), MAX_RPM_BACKOFF_MS, remaining)
                            onDiagnostic?.invoke(
                                "NET_RETRY",
                                "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                                    "code=429 wait=${formatWaitSeconds(backoffMs)} reason=PER_MINUTE"
                            )
                            if (backoffMs > 0L) delay(backoffMs)
                            continue
                        }
                    }
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.RATE_LIMITED, keyFingerprint = keyFp)
                    return error
                }

                is SingleRequestOutcome.AuthFailure -> {
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.AUTH_ERROR, keyFingerprint = keyFp)
                    val error = AiResult.Error(
                        message = outcome.message,
                        code = outcome.code,
                        isTimeout = false,
                        kind = AiErrorKind.AUTH_INVALID,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.AUTH_INVALID,
                        provider = provider
                    )
                    lastError = error
                    // Zero retries on a single invalid key; only rotate if another distinct key exists
                    val remaining = remainingBudgetMs(deadlineNanos)
                    val canRotate = triedKeys.size < totalKeys && attempt < MAX_RETRIES && remaining > 0L
                    if (canRotate) {
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} code=${outcome.code} rotate=true"
                        )
                        val backoffMs = minOf(retryDelayMs(attempt), remaining)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
                    onKeyValidationResult?.invoke(provider, false)
                    return error
                }

                is SingleRequestOutcome.TransientFailure -> {
                    val err = outcome.error.copy(
                        isPinnedModel = isPinned,
                        provider = provider,
                        userMessage = outcome.error.userMessage ?: buildUserMessage(
                            kind = outcome.error.kind,
                            provider = provider,
                            modelId = candidate.modelId,
                            code = outcome.error.code,
                            detail = outcome.error.message
                        )
                    )
                    quotaTracker.recordFailure(candidate.modelId, mapToModelFailureKind(err.kind), keyFingerprint = keyFp)
                    lastError = err
                    if (err.isTimeout || err.code == 0) {
                        val reason = if (err.isTimeout) "timeout" else "io_error"
                        resetClient("$reason(attempt=$attempt)")
                    }
                    val remaining = remainingBudgetMs(deadlineNanos)
                    if (attempt < MAX_RETRIES && remaining > 0L) {
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} code=${err.code} timeout=${err.isTimeout}"
                        )
                        val backoffMs = minOf(retryDelayMs(attempt), remaining)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
                    return err
                }

                is SingleRequestOutcome.PermanentFailure -> {
                    val err = outcome.error.copy(
                        isPinnedModel = isPinned,
                        provider = provider,
                        userMessage = outcome.error.userMessage ?: buildUserMessage(
                            kind = outcome.error.kind,
                            provider = provider,
                            modelId = candidate.modelId,
                            code = outcome.error.code,
                            detail = outcome.error.message
                        )
                    )
                    quotaTracker.recordFailure(candidate.modelId, mapToModelFailureKind(err.kind), keyFingerprint = keyFp)
                    Log.e(TAG, "Non-retryable error: ${err.message}")
                    return err
                }
            }
        }

        return lastError ?: AiResult.Error(
            message = "Request deadline exceeded (${overallBudgetMs}ms budget)",
            code = 0,
            isTimeout = true,
            kind = AiErrorKind.TIMEOUT,
            modelId = candidate.modelId,
            isPinnedModel = isPinned,
            userMessage = UserMessages.REQUEST_TIMED_OUT,
            provider = provider
        )
    }

    // ──────────────────────────────────────────────
    // Single Request Execution
    // ──────────────────────────────────────────────

    private suspend fun executeSingleRequest(
        provider: Provider,
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String,
        deadlineNanos: Long,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): SingleRequestOutcome {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(candidate, apiKey, payloadText, instruction, maxOutputTokens)
                Provider.GROQ -> buildGroqRequest(candidate, apiKey, payloadText, instruction, maxOutputTokens)
                Provider.OPENAI -> buildOpenAiRequest(candidate, apiKey, payloadText, instruction, maxOutputTokens)
            }

            val reqStartNanos = System.nanoTime()
            val budgetLeftMs = remainingBudgetMs(deadlineNanos)
            val response = if (budgetLeftMs <= 0L) {
                null
            } else {
                withTimeoutOrNull(budgetLeftMs) {
                    httpClient.executeAsync(request)
                }
            }

            if (response == null) {
                onDiagnostic?.invoke(
                    "NET_TIMEOUT",
                    "${provider.name}/${candidate.modelId} overallBudget(${overallBudgetMs}ms)"
                )
                return SingleRequestOutcome.TransientFailure(
                    AiResult.Error(
                        message = "Timeout (overallBudget): Request exceeded ${overallBudgetMs}ms budget",
                        code = 0,
                        isTimeout = true,
                        kind = AiErrorKind.TIMEOUT,
                        modelId = candidate.modelId,
                        userMessage = UserMessages.REQUEST_TIMED_OUT,
                        provider = provider
                    )
                )
            }

            response.use { resp ->
                val responseBody = resp.body?.string()
                val latencyMs = ((System.nanoTime() - reqStartNanos) / 1_000_000L).coerceAtLeast(1L)

                // Count every request that reached the provider (excluding auth/404 rejections)
                // Internal quota protection stays attempt-based.
                if (resp.code != 401 && resp.code != 403 && resp.code != 404) {
                    quotaTracker.recordRequest(candidate.modelId)
                }

                if (!resp.isSuccessful) {
                    val errorMsg = parseErrorMessage(responseBody, apiKey)
                        ?: sanitizeDiagnosticText(resp.message, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)

                    if (resp.code == 429) {
                        val retryAfter = resp.header("Retry-After")
                        val resetHeader = resp.header("x-ratelimit-reset-requests")
                        val limitType = QuotaErrorClassifier.classify429(
                            responseBody = responseBody,
                            retryAfterHeader = retryAfter,
                            rateLimitResetHeader = resetHeader
                        )
                        val parsedDelayMs = if (limitType == RateLimitType.PER_MINUTE) {
                            QuotaErrorClassifier.parseRetryDelayMs(responseBody, retryAfter)
                        } else {
                            null
                        }
                        val parsedTokenLimit = if (limitType == RateLimitType.REQUEST_TOO_LARGE) {
                            QuotaErrorClassifier.parseTokenLimit(responseBody)
                        } else {
                            null
                        }
                        val diagExtra = when (limitType) {
                            RateLimitType.REQUEST_TOO_LARGE -> " limit=${parsedTokenLimit ?: "unknown"}"
                            RateLimitType.PER_MINUTE -> parsedDelayMs?.let { " wait=${formatWaitSeconds(it)}" } ?: ""
                            else -> ""
                        }
                        onDiagnostic?.invoke(
                            "NET_HTTP_429",
                            "${provider.name}/${candidate.modelId} type=$limitType$diagExtra: ${errorMsg.take(MAX_DIAGNOSTIC_ERROR_CHARS)}"
                        )
                        return when (limitType) {
                            RateLimitType.NO_CREDITS -> SingleRequestOutcome.NoCredits429(
                                message = "HTTP 429 (no credits): $errorMsg"
                            )
                            RateLimitType.REQUEST_TOO_LARGE -> SingleRequestOutcome.RequestTooLarge429(
                                message = "HTTP 429 (request too large): $errorMsg",
                                statedLimit = parsedTokenLimit
                            )
                            RateLimitType.DAILY_QUOTA -> {
                                val resetMs = QuotaErrorClassifier.resolveResetEpochMs(
                                    retryAfterHeader = retryAfter,
                                    nowMs = clockMs(),
                                    defaultResetEpochMs = quotaTracker.nextResetEpochMs()
                                )
                                SingleRequestOutcome.DailyQuota429(
                                    message = "HTTP 429 (daily quota): $errorMsg",
                                    resetEpochMs = resetMs
                                )
                            }
                            RateLimitType.PER_MINUTE -> SingleRequestOutcome.PerMinute429(
                                message = "HTTP 429 (rate limit): $errorMsg",
                                retryDelayMs = parsedDelayMs
                            )
                        }
                    }

                    if (resp.code == 401 || resp.code == 403) {
                        onDiagnostic?.invoke(
                            "NET_AUTH_ERR",
                            "${provider.name} HTTP ${resp.code}: ${errorMsg.take(MAX_DIAGNOSTIC_ERROR_CHARS)}"
                        )
                        return SingleRequestOutcome.AuthFailure(
                            code = resp.code,
                            message = "HTTP ${resp.code}: $errorMsg"
                        )
                    }

                    if (QuotaErrorClassifier.isUnsupportedModelTypeError(
                            httpCode = resp.code,
                            errorMsg = errorMsg,
                            responseBody = responseBody,
                            modelId = candidate.modelId,
                            provider = provider
                        )
                    ) {
                        return SingleRequestOutcome.UnsupportedModelType(
                            message = "HTTP ${resp.code}: $errorMsg",
                            code = resp.code
                        )
                    }

                    if (isModelUnavailableError(resp.code, errorMsg, responseBody)) {
                        return SingleRequestOutcome.ModelUnavailable(
                            message = "HTTP ${resp.code}: $errorMsg",
                            code = resp.code
                        )
                    }

                    val isHttpTimeout = resp.code == 408 || resp.code == 504
                    val isServerError = resp.code in 500..599
                    onDiagnostic?.invoke(
                        if (isHttpTimeout) "NET_TIMEOUT" else "NET_HTTP_ERR",
                        "${provider.name}/${candidate.modelId} HTTP ${resp.code}: ${errorMsg.take(MAX_DIAGNOSTIC_ERROR_CHARS)}"
                    )
                    val errKind = when {
                        isHttpTimeout -> AiErrorKind.TIMEOUT
                        isServerError -> AiErrorKind.SERVER_ERROR
                        resp.code == 400 -> AiErrorKind.BAD_REQUEST
                        else -> AiErrorKind.UNKNOWN
                    }
                    val err = AiResult.Error(
                        message = "HTTP ${resp.code}: $errorMsg",
                        code = resp.code,
                        isTimeout = isHttpTimeout,
                        kind = errKind,
                        modelId = candidate.modelId,
                        userMessage = buildUserMessage(
                            kind = errKind,
                            provider = provider,
                            modelId = candidate.modelId,
                            code = resp.code,
                            detail = errorMsg
                        )
                    )
                    return if (isHttpTimeout || isServerError) {
                        SingleRequestOutcome.TransientFailure(err)
                    } else {
                        SingleRequestOutcome.PermanentFailure(err)
                    }
                }

                if (responseBody.isNullOrBlank()) {
                    return SingleRequestOutcome.PermanentFailure(
                        AiResult.Error(
                            message = "Empty response body from ${provider.name}",
                            code = resp.code,
                            kind = AiErrorKind.EMPTY_RESPONSE,
                            modelId = candidate.modelId,
                            userMessage = UserMessages.EMPTY_RESPONSE
                        )
                    )
                }

                val extractedText = when (provider) {
                    Provider.GEMINI -> parseGeminiResponse(responseBody)
                    Provider.GROQ, Provider.OPENAI -> parseChatCompletionResponse(responseBody)
                }

                if (extractedText.isNullOrBlank()) {
                    SingleRequestOutcome.PermanentFailure(
                        AiResult.Error(
                            message = "Failed to extract text from ${provider.name} response",
                            code = resp.code,
                            kind = AiErrorKind.EMPTY_RESPONSE,
                            modelId = candidate.modelId,
                            userMessage = UserMessages.EMPTY_RESPONSE
                        )
                    )
                } else {
                    SingleRequestOutcome.Success(extractedText.trim(), latencyMs)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "Socket timeout for ${provider.name}", e)
            onDiagnostic?.invoke("NET_TIMEOUT", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "timed out"}")
            SingleRequestOutcome.TransientFailure(
                AiResult.Error(
                    message = "Timeout (${e.javaClass.simpleName}): ${e.message ?: "Request timed out"}",
                    code = 0,
                    isTimeout = true,
                    kind = AiErrorKind.TIMEOUT,
                    modelId = candidate.modelId,
                    userMessage = UserMessages.REQUEST_TIMED_OUT
                )
            )
        } catch (e: InterruptedIOException) {
            val timedOut = e.message?.contains("timeout", ignoreCase = true) == true
            Log.e(TAG, "Interrupted I/O for ${provider.name} (timeout=$timedOut)", e)
            if (timedOut) {
                onDiagnostic?.invoke("NET_TIMEOUT", "${provider.name} callTimeout: ${e.message ?: "timed out"}")
            } else {
                onDiagnostic?.invoke("NET_IO_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "interrupted"}")
            }
            val kind = if (timedOut) AiErrorKind.TIMEOUT else AiErrorKind.NETWORK
            SingleRequestOutcome.TransientFailure(
                AiResult.Error(
                    message = if (timedOut) {
                        "Timeout (${e.javaClass.simpleName}): ${e.message ?: "Call timed out"}"
                    } else {
                        "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection interrupted"}"
                    },
                    code = 0,
                    isTimeout = timedOut,
                    kind = kind,
                    modelId = candidate.modelId,
                    userMessage = if (timedOut) UserMessages.REQUEST_TIMED_OUT else UserMessages.NETWORK_PROBLEM
                )
            )
        } catch (e: IOException) {
            if (QuotaErrorClassifier.isServerUnreachableException(e)) {
                Log.e(TAG, "Server unreachable for ${provider.name}", e)
                return SingleRequestOutcome.ServerUnreachable(
                    message = "Server unreachable (${e.javaClass.simpleName}): ${e.message ?: "Connection refused"}"
                )
            }
            Log.e(TAG, "Network error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_IO_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Connection failed"}")
            SingleRequestOutcome.TransientFailure(
                AiResult.Error(
                    message = "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection failed"}",
                    code = 0,
                    isTimeout = false,
                    kind = AiErrorKind.NETWORK,
                    modelId = candidate.modelId,
                    userMessage = UserMessages.NETWORK_PROBLEM
                )
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Unexpected error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Unknown"}")
            val detail = "${e.javaClass.simpleName}: ${e.message ?: "Unknown"}"
            SingleRequestOutcome.PermanentFailure(
                AiResult.Error(
                    message = "Unexpected error ($detail)",
                    code = null,
                    isTimeout = false,
                    kind = AiErrorKind.UNKNOWN,
                    modelId = candidate.modelId,
                    userMessage = buildUserMessage(
                        kind = AiErrorKind.UNKNOWN,
                        provider = provider,
                        modelId = candidate.modelId,
                        detail = detail
                    )
                )
            )
        }
    }

    // ──────────────────────────────────────────────
    // Request Builders (live-proven shape + per-family thinking rule, Items 1 & 2)
    // ──────────────────────────────────────────────

    /**
     * Build the Gemini `generateContent` JSON request body for [candidate].
     *
     * Exposed as `internal` so contract tests can assert the exact serialized schema per model family:
     * - `GEMINI_3` (all Gemini 3.x / 4.x models): ALWAYS sends
     *   `thinkingConfig: { "thinkingLevel": ModelCatalog.gemini3ThinkingLevel(speedMode, modelId) }`
     *   (Flash/Lite: FAST=`minimal`, BALANCED=`low`, QUALITY=`high`; Pro: FAST=`low`, BALANCED=`medium`, QUALITY=`high`).
     *   NEVER sends `thinkingBudget` to a `GEMINI_3` model.
     * - `GEMINI_2_5`: sends `thinkingConfig: { "thinkingBudget": 0 }` when `candidate.thinkingOff`
     *   (Fast/Balanced), omits `thinkingConfig` on Quality.
     * - `GEMMA`: omits `system_instruction` (folds guardrail into user turn) and omits `thinkingConfig`.
     * - `GEMINI_LEGACY` / `OTHER`: sends `system_instruction` and omits `thinkingConfig`.
     */
    internal fun buildGeminiRequestPayload(
        candidate: ModelCandidate,
        payloadText: String,
        instruction: String,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): JSONObject {
        val family = ModelCatalog.modelFamily(candidate.modelId, Provider.GEMINI)
        val isGemma = family == ModelFamily.GEMMA
        val systemContext = buildSystemContext(currentDateProvider())

        return JSONObject().apply {
            if (!isGemma) {
                put("system_instruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", systemContext))
                    })
                })
            }

            val userPrompt = if (isGemma) {
                "$systemContext\n\n$instruction\n\n---\n\n$payloadText"
            } else {
                "$instruction\n\n---\n\n$payloadText"
            }

            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", userPrompt))
                    })
                })
            })

            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
                put("maxOutputTokens", maxOutputTokens)
                put("topP", 0.9)
                put("topK", 40)
                when (family) {
                    ModelFamily.GEMINI_3 -> {
                        val level = ModelCatalog.gemini3ThinkingLevel(candidate.speedMode, candidate.modelId)
                        put("thinkingConfig", JSONObject().put("thinkingLevel", level))
                    }
                    ModelFamily.GEMINI_2_5 -> {
                        if (candidate.thinkingOff) {
                            put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                        }
                    }
                    ModelFamily.GEMMA,
                    ModelFamily.GEMINI_LEGACY,
                    ModelFamily.OTHER -> {
                        // Omit thinkingConfig completely
                    }
                }
            })
        }
    }

    private fun buildGeminiRequest(
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): Request {
        val url = geminiUrlBuilder?.invoke(apiKey)
            ?: geminiModelUrlBuilder(candidate.modelId, apiKey)
        val payload = buildGeminiRequestPayload(candidate, payloadText, instruction, maxOutputTokens)

        return Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .build()
    }

    private fun buildGroqRequest(
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): Request {
        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction,
            maxOutputTokens = maxOutputTokens
        )

        return Request.Builder()
            .url(groqChatUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    private fun buildOpenAiRequest(
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): Request {
        val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
        val url = "$baseUrl/chat/completions"

        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction,
            maxOutputTokens = maxOutputTokens
        )

        return Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    private fun buildChatCompletionPayload(
        model: String,
        payloadText: String,
        instruction: String,
        maxOutputTokens: Int = DEFAULT_MAX_OUTPUT_TOKENS
    ): JSONObject {
        val systemContext = buildSystemContext(currentDateProvider())
        return JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemContext)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "$instruction\n\n---\n\n$payloadText")
                })
            })
            put("temperature", 0.3)
            put("max_tokens", maxOutputTokens)
        }
    }

    // ──────────────────────────────────────────────
    // Response & Error Parsers
    // ──────────────────────────────────────────────

    private fun isModelUnavailableError(
        httpCode: Int,
        errorMsg: String,
        responseBody: String?
    ): Boolean {
        if (httpCode == 404) return true
        if (httpCode !in 400..499 || httpCode == 401 || httpCode == 403 || httpCode == 429) return false
        val combined = "$errorMsg ${responseBody.orEmpty()}".lowercase()
        return "is no longer available" in combined ||
            "not supported for generatecontent" in combined ||
            "not found" in combined
    }

    private fun parseGeminiResponse(responseBody: String): String? {
        return try {
            val json = JSONObject(responseBody)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                val promptFeedback = json.optJSONObject("promptFeedback")
                if (promptFeedback != null) {
                    val blockReason = promptFeedback.optString("blockReason", "")
                    if (blockReason.isNotEmpty()) {
                        Log.w(TAG, "Gemini blocked: $blockReason")
                        onDiagnostic?.invoke("GEMINI_BLOCK", blockReason)
                    }
                }
                return null
            }

            val firstCandidate = candidates.optJSONObject(0) ?: return null
            val finishReason = firstCandidate.optString("finishReason", "STOP")
            if (finishReason.isNotEmpty() && finishReason != "STOP") {
                Log.w(TAG, "Gemini non-STOP finishReason: $finishReason")
                onDiagnostic?.invoke("GEMINI_FINISH", finishReason)
                if (finishReason == "SAFETY" || finishReason == "PROHIBITED_CONTENT" || finishReason == "BLOCKLIST") {
                    return null
                }
            }

            val content = firstCandidate.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            buildString {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (part.optBoolean("thought", false)) continue
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) {
                        if (isNotEmpty()) append("\n")
                        append(text)
                    }
                }
            }.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse Gemini response", e)
            null
        }
    }

    private fun parseChatCompletionResponse(responseBody: String): String? {
        return try {
            val json = JSONObject(responseBody)
            val choices = json.optJSONArray("choices")
            if (choices == null || choices.length() == 0) return null

            val firstChoice = choices.optJSONObject(0) ?: return null
            val message = firstChoice.optJSONObject("message") ?: return null
            val content = message.optString("content", "")

            content.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse chat completion response", e)
            null
        }
    }

    internal fun parseErrorMessage(responseBody: String?, apiKey: String? = null): String? {
        if (responseBody.isNullOrBlank()) return null

        return try {
            val json = JSONObject(responseBody)
            val errorObj = json.optJSONObject("error")
            if (errorObj != null) {
                val status = errorObj.optString("status", "").trim().takeIf { it.isNotEmpty() }
                val message = errorObj.optString("message", "").trim().takeIf { it.isNotEmpty() }
                val detailParts = extractErrorDetails(errorObj.optJSONArray("details"), message)

                val head = when {
                    status != null && message != null -> "[$status] $message"
                    message != null -> message
                    status != null -> "[$status]"
                    else -> null
                }

                val combined = when {
                    head != null && detailParts.isNotEmpty() -> "$head | ${detailParts.joinToString("; ")}"
                    head != null -> head
                    detailParts.isNotEmpty() -> detailParts.joinToString("; ")
                    else -> null
                }
                if (combined != null) {
                    return sanitizeDiagnosticText(combined, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)
                }
            }

            val directError = json.opt("error") as? String
            val raw = directError?.takeIf { it.isNotBlank() } ?: responseBody
            sanitizeDiagnosticText(raw, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)
        } catch (e: Exception) {
            sanitizeDiagnosticText(responseBody, apiKey, MAX_DIAGNOSTIC_ERROR_CHARS)
        }
    }

    private fun extractErrorDetails(details: JSONArray?, baseMessage: String?): List<String> {
        if (details == null || details.length() == 0) return emptyList()
        val out = mutableListOf<String>()
        for (i in 0 until details.length()) {
            val detail = details.optJSONObject(i) ?: continue

            val fieldViolations = detail.optJSONArray("fieldViolations")
            if (fieldViolations != null) {
                for (j in 0 until fieldViolations.length()) {
                    val fv = fieldViolations.optJSONObject(j) ?: continue
                    val field = fv.optString("field", "").trim()
                    val desc = fv.optString("description", "").trim()
                    val entry = when {
                        field.isNotEmpty() && desc.isNotEmpty() && desc != baseMessage -> "$field: $desc"
                        field.isNotEmpty() && desc.isNotEmpty() -> "field=$field"
                        field.isNotEmpty() -> "field=$field"
                        desc.isNotEmpty() && desc != baseMessage -> desc
                        else -> ""
                    }
                    if (entry.isNotEmpty()) out.add(entry)
                }
            }

            val reason = detail.optString("reason", "").trim()
            val metadata = detail.optJSONObject("metadata")
            val metaEntries = mutableListOf<String>()
            if (metadata != null) {
                val keys = metadata.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val kLower = k.lowercase()
                    if ("key" in kLower || "secret" in kLower || "token" in kLower || "auth" in kLower) {
                        continue
                    }
                    val v = metadata.optString(k, "").trim()
                    if (v.isNotEmpty()) {
                        metaEntries.add("$k=$v")
                    }
                }
            }
            when {
                reason.isNotEmpty() && metaEntries.isNotEmpty() ->
                    out.add("reason=$reason (${metaEntries.joinToString(", ")})")
                reason.isNotEmpty() ->
                    out.add("reason=$reason")
                metaEntries.isNotEmpty() ->
                    out.add("metadata=(${metaEntries.joinToString(", ")})")
            }
        }
        return out
    }

    // ──────────────────────────────────────────────
    // OkHttp Coroutine Bridge
    // ──────────────────────────────────────────────

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = this.newCall(request)

            continuation.invokeOnCancellation {
                runCatching { call.cancel() }
            }

            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response) {
                            runCatching { response.close() }
                        }
                    } else {
                        runCatching { response.close() }
                    }
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
}
