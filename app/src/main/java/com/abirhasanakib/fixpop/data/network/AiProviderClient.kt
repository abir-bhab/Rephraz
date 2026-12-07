// app/src/main/java/com/abirhasanakib/fixpop/data/network/AiProviderClient.kt
package com.abirhasanakib.fixpop.data.network

import android.util.Log
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCandidate
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelFamily
import com.abirhasanakib.fixpop.engine.ModelPreferences
import com.abirhasanakib.fixpop.engine.QuotaTracker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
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
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Generic OkHttp-based LLM client supporting Google Gemini, Groq, and
 * OpenAI-compatible endpoints (Ollama, LM Studio, etc.).
 *
 * Key behaviors:
 * - Default Gemini model is `gemini-3.5-flash-lite` (Fast / Lite-class) per Rule A & P2.
 * - Uses the live-proven Gemini request shape (`system_instruction`, full user instruction + payload,
 *   `temperature=0.3`, `maxOutputTokens=4096`, `topP=0.9`, `topK=40`) and applies per-family
 *   thinking rules (NEVER sends `thinkingBudget` on Gemini 3.x / 4.x / Gemma / Legacy; sends
 *   `thinkingBudget=0` only on Gemini 2.5 when `thinkingOff` is true).
 * - Counts per-model requests locally in [QuotaTracker], stops sending to daily-exhausted models (P1),
 *   and remembers 404/unavailable models per key fingerprint so they are skipped without retry.
 * - Fetches available models from Google's `/v1beta/models` (or OpenAI `/models`) with offline fallback (P2).
 * - Distinguishes daily-quota / limit-0 429 (0 retries, fail fast, mark exhausted) from per-minute 429
 *   (at most 2 short backoff retries) while preserving bounded retry for 5xx/timeouts (P4).
 * - Automatically falls back across models (`other Lite -> Flash -> Gemma`) and across other
 *   providers with keys when unpinned, while strictly respecting manual model pins (P5).
 * - Never exposes full API keys in URLs, logs, or diagnostics (last 4 characters only) (P3).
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
    private val onKeyValidationResult: ((Provider, Boolean) -> Unit)? = null,
    private val onDiagnostic: ((tag: String, detail: String) -> Unit)? = null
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

        // Bounded retry limits (P4)
        private const val MAX_RETRIES = 3 // 1 initial + up to 2 retries for transient 5xx/timeout/IO
        private const val MAX_RPM_RETRIES = 2 // at most 2 short backoff retries for per-minute 429
        private const val MAX_RPM_BACKOFF_MS = 1_500L

        // Bounded timeout configuration (seconds)
        private const val CONNECT_TIMEOUT = 10L
        private const val READ_TIMEOUT = 15L
        private const val WRITE_TIMEOUT = 10L
        private const val CALL_TIMEOUT = 20L
        private const val PING_INTERVAL = 20L
        private const val POOL_MAX_IDLE_CONNECTIONS = 4
        private const val POOL_KEEP_ALIVE_SECONDS = 90L

        private const val MAX_DIAGNOSTIC_ERROR_CHARS = 300

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val API_KEY_TOKEN_REGEX =
            Regex("""\b(?:AIza[A-Za-z0-9_-]{12,}|gsk_[A-Za-z0-9_-]{12,}|sk-[A-Za-z0-9_-]{12,})\b""")
        private val QUERY_KEY_REGEX =
            Regex("""([?&]key=)[^&\s"']+""", RegexOption.IGNORE_CASE)

        /**
         * Strict output-faithfulness system guardrail sent with EVERY command.
         * Enforces transforming only the user's original text while preserving meaning, facts,
         * names, numbers, and context, and returning ONLY the transformed text.
         */
        internal const val SYSTEM_GUARDRAIL =
            "You are a faithful text transformation engine. You receive an instruction and the user's original text. " +
                "Transform ONLY the user's original text and nothing else. " +
                "Preserve the original meaning, facts, names, numbers, and context. " +
                "Apply ONLY the exact change named by the instruction " +
                "(e.g., fix grammar/spelling only, shorten with the same content, or apply a formal tone with the same content). " +
                "Never invent new content, never add unrelated text, and never drift to a different message. " +
                "Output ONLY the transformed text with no quotes, backticks, markdown, code blocks, " +
                "conversational intros (e.g., 'Here is...', 'Sure!'), explanations, or disclaimers; " +
                "if empty or unprocessable, return the input unchanged."

        /**
         * Build the default OkHttpClient tuned for mobile LLM latency with
         * bounded call timeout, HTTP/2 ping keepalive, and modest connection pooling.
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
        data class Success(val text: String) : SingleRequestOutcome()
        data class DailyQuota429(val message: String, val resetEpochMs: Long) : SingleRequestOutcome()
        data class PerMinute429(val message: String) : SingleRequestOutcome()
        data class ModelUnavailable(val message: String, val code: Int = 404) : SingleRequestOutcome()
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
        val apiKey = keyManager.getKeys(provider).firstOrNull()
            ?: return@withContext modelPreferences.getAvailableModels(provider)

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
                    val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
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
                    return@withContext modelPreferences.getAvailableModels(provider)
                }
                if (!resp.isSuccessful || body.isNullOrBlank()) {
                    onDiagnostic?.invoke("MODELS_ERR", "${provider.name} HTTP ${resp.code}")
                    return@withContext modelPreferences.getAvailableModels(provider)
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
                    val available = modelPreferences.getAvailableModels(provider)
                    val normUnavailable = unavailable.map { ModelCatalog.normalizeModelId(it) }.toSet()
                    val droppedCount = parsed.count { ModelCatalog.normalizeModelId(it.id) in normUnavailable }
                    onDiagnostic?.invoke("MODELS_OK", "${provider.name} count=${available.size} dropped=$droppedCount")
                    available
                } else {
                    modelPreferences.getAvailableModels(provider)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onDiagnostic?.invoke("MODELS_OFFLINE", "${provider.name} ${e.javaClass.simpleName}")
            modelPreferences.getAvailableModels(provider)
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

        val activeKeyFp = keyManager.getActiveKeyFingerprint(activeProvider)
        val unavailableModels = activeKeyFp?.let { quotaTracker.getUnavailableModelsForKey(it) }.orEmpty()
        val primaryPlan = modelPreferences.resolvePlan(activeProvider, trigger, unavailableModels)

        // Pinned model: strictly respect the user's pin and never silently fall back (P5)
        if (primaryPlan.isPinned) {
            val pinnedCandidate = primaryPlan.candidates.first()
            if (activeKeyFp != null && quotaTracker.isUnavailableForKey(activeKeyFp, pinnedCandidate.modelId)) {
                onDiagnostic?.invoke("MODEL_UNAVAILABLE", "${activeProvider.name}/${pinnedCandidate.modelId} pinned=true cached=true")
                return@withContext AiResult.Error(
                    message = "Model ${pinnedCandidate.modelId} is not available for your API key",
                    code = 404,
                    kind = AiErrorKind.MODEL_UNAVAILABLE,
                    modelId = pinnedCandidate.modelId,
                    isPinnedModel = true
                )
            }
            if (quotaTracker.isExhausted(pinnedCandidate.modelId)) {
                val resetMs = quotaTracker.getExhaustedUntilMs(pinnedCandidate.modelId)
                onDiagnostic?.invoke("QUOTA_BLOCKED", "${activeProvider.name}/${pinnedCandidate.modelId} pinned=true")
                return@withContext AiResult.Error(
                    message = "Daily quota exhausted for pinned model ${pinnedCandidate.modelId}",
                    code = 429,
                    kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                    modelId = pinnedCandidate.modelId,
                    resetTimeMs = resetMs,
                    isPinnedModel = true
                )
            }
            val outcome = executeModelWithRetries(
                provider = activeProvider,
                candidate = pinnedCandidate,
                payloadText = text,
                instruction = instruction,
                trigger = trigger,
                isPinned = true
            )
            return@withContext outcome
        }

        // Auto mode: iterate ordered candidates within active provider (other Lite -> Flash -> Gemma)
        var switchedFromModel: String? = null
        var switchedBecauseUnavailable = false
        var exhaustedResetMs: Long? = null
        var sawAnyDailyExhausted = false
        var sawAnyUnavailable = unavailableModels.isNotEmpty() && primaryPlan.candidates.isEmpty()
        var canCrossProviderFallback = true

        for (candidate in primaryPlan.candidates) {
            if (activeKeyFp != null && quotaTracker.isUnavailableForKey(activeKeyFp, candidate.modelId)) {
                if (switchedFromModel == null && candidate.modelId == primaryPlan.primaryModelId) {
                    switchedFromModel = candidate.modelId
                    switchedBecauseUnavailable = true
                }
                sawAnyUnavailable = true
                continue
            }

            if (quotaTracker.isExhausted(candidate.modelId)) {
                if (switchedFromModel == null && candidate.modelId == primaryPlan.primaryModelId) {
                    switchedFromModel = candidate.modelId
                    exhaustedResetMs = quotaTracker.getExhaustedUntilMs(candidate.modelId)
                    switchedBecauseUnavailable = false
                }
                sawAnyDailyExhausted = true
                continue
            }

            val result = executeModelWithRetries(
                provider = activeProvider,
                candidate = candidate,
                payloadText = text,
                instruction = instruction,
                trigger = trigger,
                isPinned = false
            )

            when (result) {
                is AiResult.Success -> {
                    return@withContext result.copy(
                        switchedFromModel = switchedFromModel,
                        exhaustedResetTimeMs = exhaustedResetMs,
                        switchedBecauseUnavailable = switchedBecauseUnavailable
                    )
                }
                is AiResult.NoKeysConfigured -> return@withContext result
                is AiResult.Error -> {
                    when (result.kind) {
                        AiErrorKind.MODEL_UNAVAILABLE -> {
                            sawAnyUnavailable = true
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                switchedBecauseUnavailable = true
                            }
                            continue
                        }
                        AiErrorKind.DAILY_QUOTA_EXHAUSTED -> {
                            sawAnyDailyExhausted = true
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                exhaustedResetMs = result.resetTimeMs
                                switchedBecauseUnavailable = false
                            }
                            continue
                        }
                        else -> {
                            canCrossProviderFallback = false
                            return@withContext result
                        }
                    }
                }
            }
        }

        // Cross-provider fallback when active provider has no usable models left (exhausted or unavailable) (P5)
        if (canCrossProviderFallback) {
            val otherProviders = keyManager.getOtherProvidersWithKeys(exclude = activeProvider)
            for (fallbackProvider in otherProviders) {
                val fbKeyFp = keyManager.getActiveKeyFingerprint(fallbackProvider)
                val fbUnavailable = fbKeyFp?.let { quotaTracker.getUnavailableModelsForKey(it) }.orEmpty()
                val fbPlan = modelPreferences.resolvePlan(fallbackProvider, trigger, fbUnavailable)
                for (fbCandidate in fbPlan.candidates) {
                    if (fbKeyFp != null && quotaTracker.isUnavailableForKey(fbKeyFp, fbCandidate.modelId)) continue
                    if (quotaTracker.isExhausted(fbCandidate.modelId)) continue

                    onDiagnostic?.invoke(
                        "PROVIDER_FALLBACK",
                        "${activeProvider.name}->${fallbackProvider.name}/${fbCandidate.modelId}"
                    )
                    val fbResult = executeModelWithRetries(
                        provider = fallbackProvider,
                        candidate = fbCandidate,
                        payloadText = text,
                        instruction = instruction,
                        trigger = trigger,
                        isPinned = false
                    )
                    when (fbResult) {
                        is AiResult.Success -> {
                            return@withContext fbResult.copy(
                                switchedFromModel = switchedFromModel ?: primaryPlan.primaryModelId,
                                exhaustedResetTimeMs = exhaustedResetMs,
                                switchedBecauseUnavailable = switchedBecauseUnavailable
                            )
                        }
                        is AiResult.NoKeysConfigured -> break
                        is AiResult.Error -> {
                            if (fbResult.kind == AiErrorKind.DAILY_QUOTA_EXHAUSTED ||
                                fbResult.kind == AiErrorKind.MODEL_UNAVAILABLE
                            ) {
                                continue
                            } else {
                                return@withContext fbResult
                            }
                        }
                    }
                }
            }
        }

        if (!sawAnyDailyExhausted && sawAnyUnavailable) {
            return@withContext AiResult.Error(
                message = "No available models for your API key",
                code = 404,
                kind = AiErrorKind.MODEL_UNAVAILABLE,
                modelId = primaryPlan.primaryModelId,
                isPinnedModel = false
            )
        }

        val finalResetMs = exhaustedResetMs ?: quotaTracker.nextResetEpochMs()
        AiResult.Error(
            message = "Daily quota exhausted for all available models",
            code = 429,
            kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
            modelId = primaryPlan.primaryModelId,
            resetTimeMs = finalResetMs,
            isPinnedModel = false
        )
    }

    // ──────────────────────────────────────────────
    // Per-Model Execution with P4 Retry Policy
    // ──────────────────────────────────────────────

    private suspend fun executeModelWithRetries(
        provider: Provider,
        candidate: ModelCandidate,
        payloadText: String,
        instruction: String,
        trigger: String?,
        isPinned: Boolean
    ): AiResult {
        val keys = keyManager.getKeys(provider)
        if (keys.isEmpty()) return AiResult.NoKeysConfigured

        val totalKeys = keys.size
        val triedKeys = mutableSetOf<String>()
        var rpmRetriesUsed = 0
        var lastError: AiResult.Error? = null

        for (attempt in 1..MAX_RETRIES) {
            val apiKey = keyManager.getNextKey(provider)
                ?: return AiResult.NoKeysConfigured
            triedKeys.add(apiKey)

            Log.d(TAG, "Attempt $attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId}")

            when (val outcome = executeSingleRequest(provider, candidate, apiKey, payloadText, instruction)) {
                is SingleRequestOutcome.Success -> {
                    onKeyValidationResult?.invoke(provider, true)
                    return AiResult.Success(
                        text = outcome.text,
                        modelUsed = candidate.modelId,
                        providerUsed = provider
                    )
                }

                is SingleRequestOutcome.DailyQuota429 -> {
                    // P1 + P4: Daily-quota / limit-0 429 -> NO retry, fail fast, record exhausted state
                    val recordedReset = quotaTracker.markExhausted(candidate.modelId, outcome.resetEpochMs)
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
                        isPinnedModel = isPinned
                    )
                }

                is SingleRequestOutcome.ModelUnavailable -> {
                    // Item 5: HTTP 404 / deprecated model -> 0 retries, persist per-key unavailability
                    val keyFp = KeyManager.keyFingerprint(apiKey)
                    quotaTracker.markUnavailableForKey(keyFp, candidate.modelId)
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
                        isPinnedModel = isPinned
                    )
                }

                is SingleRequestOutcome.PerMinute429 -> {
                    // P4: Per-minute rate limit -> at most 2 short backoff retries
                    val error = AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.RATE_LIMITED,
                        modelId = candidate.modelId
                    )
                    lastError = error
                    if (rpmRetriesUsed < MAX_RPM_RETRIES && attempt < MAX_RETRIES) {
                        rpmRetriesUsed++
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} code=429 type=RPM"
                        )
                        val backoffMs = minOf(retryDelayMs(attempt), MAX_RPM_BACKOFF_MS)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
                    return error
                }

                is SingleRequestOutcome.AuthFailure -> {
                    val error = AiResult.Error(
                        message = outcome.message,
                        code = outcome.code,
                        isTimeout = false,
                        kind = AiErrorKind.AUTH_INVALID,
                        modelId = candidate.modelId
                    )
                    lastError = error
                    val canRotate = triedKeys.size < totalKeys && attempt < MAX_RETRIES
                    if (canRotate) {
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} code=${outcome.code} rotate=true"
                        )
                        val backoffMs = retryDelayMs(attempt)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
                    onKeyValidationResult?.invoke(provider, false)
                    return error
                }

                is SingleRequestOutcome.TransientFailure -> {
                    val err = outcome.error
                    lastError = err
                    if (err.isTimeout || err.code == 0) {
                        val reason = if (err.isTimeout) "timeout" else "io_error"
                        resetClient("$reason(attempt=$attempt)")
                    }
                    if (attempt < MAX_RETRIES) {
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} code=${err.code} timeout=${err.isTimeout}"
                        )
                        val backoffMs = retryDelayMs(attempt)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
                    return err
                }

                is SingleRequestOutcome.PermanentFailure -> {
                    Log.e(TAG, "Non-retryable error: ${outcome.error.message}")
                    return outcome.error
                }
            }
        }

        return lastError ?: AiResult.Error(
            message = "All retry attempts exhausted",
            code = null,
            kind = AiErrorKind.UNKNOWN,
            modelId = candidate.modelId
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
        instruction: String
    ): SingleRequestOutcome {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(candidate, apiKey, payloadText, instruction)
                Provider.GROQ -> buildGroqRequest(candidate, apiKey, payloadText, instruction)
                Provider.OPENAI -> buildOpenAiRequest(candidate, apiKey, payloadText, instruction)
            }

            val response = httpClient.executeAsync(request)

            response.use { resp ->
                val responseBody = resp.body?.string()

                // Count every request that reached the provider (excluding auth/404 rejections)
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
                        onDiagnostic?.invoke(
                            "NET_HTTP_429",
                            "${provider.name}/${candidate.modelId} type=$limitType: ${errorMsg.take(MAX_DIAGNOSTIC_ERROR_CHARS)}"
                        )
                        return if (limitType == RateLimitType.DAILY_QUOTA) {
                            val resetMs = QuotaErrorClassifier.resolveResetEpochMs(
                                retryAfterHeader = retryAfter,
                                nowMs = clockMs(),
                                defaultResetEpochMs = quotaTracker.nextResetEpochMs()
                            )
                            SingleRequestOutcome.DailyQuota429(
                                message = "HTTP 429 (daily quota): $errorMsg",
                                resetEpochMs = resetMs
                            )
                        } else {
                            SingleRequestOutcome.PerMinute429(
                                message = "HTTP 429 (rate limit): $errorMsg"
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
                    val err = AiResult.Error(
                        message = "HTTP ${resp.code}: $errorMsg",
                        code = resp.code,
                        isTimeout = isHttpTimeout,
                        kind = when {
                            isHttpTimeout -> AiErrorKind.TIMEOUT
                            isServerError -> AiErrorKind.SERVER_ERROR
                            resp.code == 400 -> AiErrorKind.BAD_REQUEST
                            else -> AiErrorKind.UNKNOWN
                        },
                        modelId = candidate.modelId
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
                            modelId = candidate.modelId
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
                            modelId = candidate.modelId
                        )
                    )
                } else {
                    SingleRequestOutcome.Success(extractedText.trim())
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
                    modelId = candidate.modelId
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
            SingleRequestOutcome.TransientFailure(
                AiResult.Error(
                    message = if (timedOut) {
                        "Timeout (${e.javaClass.simpleName}): ${e.message ?: "Call timed out"}"
                    } else {
                        "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection interrupted"}"
                    },
                    code = 0,
                    isTimeout = timedOut,
                    kind = if (timedOut) AiErrorKind.TIMEOUT else AiErrorKind.NETWORK,
                    modelId = candidate.modelId
                )
            )
        } catch (e: IOException) {
            Log.e(TAG, "Network error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_IO_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Connection failed"}")
            SingleRequestOutcome.TransientFailure(
                AiResult.Error(
                    message = "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection failed"}",
                    code = 0,
                    isTimeout = false,
                    kind = AiErrorKind.NETWORK,
                    modelId = candidate.modelId
                )
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Unexpected error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Unknown"}")
            SingleRequestOutcome.PermanentFailure(
                AiResult.Error(
                    message = "Unexpected error (${e.javaClass.simpleName}): ${e.message ?: "Unknown"}",
                    code = null,
                    isTimeout = false,
                    kind = AiErrorKind.UNKNOWN,
                    modelId = candidate.modelId
                )
            )
        }
    }

    // ──────────────────────────────────────────────
    // Request Builders (live-proven 91a514d shape + per-family thinking rule)
    // ──────────────────────────────────────────────

    /**
     * Build the Gemini `generateContent` JSON request body for [candidate].
     *
     * Exposed as `internal` so contract tests can assert the exact serialized schema per model family:
     * - `GEMINI_3` (all Gemini 3.x / 4.x models): NEVER sends `thinkingBudget` / `thinkingConfig`.
     * - `GEMINI_2_5`: sends `thinkingConfig: { "thinkingBudget": 0 }` when `candidate.thinkingOff`
     *   (Fast/Balanced), omits on Quality.
     * - `GEMMA`: omits `system_instruction` (folds guardrail into user turn) and omits `thinkingConfig`.
     * - `GEMINI_LEGACY`: sends `system_instruction` and omits `thinkingConfig`.
     */
    internal fun buildGeminiRequestPayload(
        candidate: ModelCandidate,
        payloadText: String,
        instruction: String
    ): JSONObject {
        val family = ModelCatalog.modelFamily(candidate.modelId, Provider.GEMINI)
        val isGemma = family == ModelFamily.GEMMA

        return JSONObject().apply {
            if (!isGemma) {
                put("system_instruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", SYSTEM_GUARDRAIL))
                    })
                })
            }

            val userPrompt = if (isGemma) {
                "$SYSTEM_GUARDRAIL\n\n$instruction\n\n---\n\n$payloadText"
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
                put("maxOutputTokens", 4096)
                put("topP", 0.9)
                put("topK", 40)
                if (family == ModelFamily.GEMINI_2_5 && candidate.thinkingOff) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            })
        }
    }

    private fun buildGeminiRequest(
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String
    ): Request {
        val url = geminiUrlBuilder?.invoke(apiKey)
            ?: geminiModelUrlBuilder(candidate.modelId, apiKey)
        val payload = buildGeminiRequestPayload(candidate, payloadText, instruction)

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
        instruction: String
    ): Request {
        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction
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
        instruction: String
    ): Request {
        val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
        val url = "$baseUrl/chat/completions"

        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction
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
        instruction: String
    ): JSONObject {
        return JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", SYSTEM_GUARDRAIL)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "$instruction\n\n---\n\n$payloadText")
                })
            })
            put("temperature", 0.3)
            put("max_tokens", 4096)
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
