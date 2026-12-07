// app/src/main/java/com/swiftslate/data/network/AiProviderClient.kt
package com.swiftslate.data.network

import android.util.Log
import com.swiftslate.data.secure.KeyManager
import com.swiftslate.data.secure.KeyManager.Provider
import com.swiftslate.engine.ModelCandidate
import com.swiftslate.engine.ModelCatalog
import com.swiftslate.engine.ModelDescriptor
import com.swiftslate.engine.ModelPreferences
import com.swiftslate.engine.QuotaTracker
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
 * - Default Gemini model is `gemini-3.5-flash-lite` (Fast / Lite-class, thinking OFF) per Rule A & P2.
 * - Counts per-model requests locally in [QuotaTracker] and stops sending to daily-exhausted models (P1).
 * - Fetches available models from Google's `/v1beta/models` (or OpenAI `/models`) with offline fallback (P2).
 * - Distinguishes daily-quota 429 (0 retries, fail fast, mark exhausted) from per-minute 429
 *   (at most 2 short backoff retries) while preserving bounded retry for 5xx/timeouts (P4).
 * - Automatically falls back across models (`other Lite -> Flash -> Gemma`) and across other
 *   providers with keys when unpinned, while strictly respecting manual model pins (P5).
 * - Trims request payloads and disables Gemini thinking on Fast/Balanced modes for minimal latency (P8).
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

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Concise system guardrail enforced once in system_instruction (trimmed for latency, P8).
         */
        private const val SYSTEM_GUARDRAIL =
            "Text transformation engine. Return ONLY the transformed text. " +
                "No quotes, markdown, code fences, intros, or explanations. " +
                "If input is empty or cannot be processed, return it unchanged."

        private val LONG_OUTPUT_TRIGGERS = setOf(
            "?expand", "?outline", "?steps", "?explain", "?debug",
            "?brainstorm", "?youtube", "?linkedin", "?compare", "?proscons", "?table"
        )

        private val SHORT_OUTPUT_TRIGGERS = setOf(
            "?fix", "?grammar", "?shorten", "?short", "?tldr", "?tweet"
        )

        private val REDUNDANT_OUTPUT_SUFFIX_REGEX = Regex(
            """\s*Output ONLY the final[^.]*\.(?:\s*Do not include explanations[^.]*\.)?$""",
            RegexOption.IGNORE_CASE
        )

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

        /**
         * Strip redundant output-only boilerplate from per-command instructions when the same
         * constraint is already carried in [SYSTEM_GUARDRAIL] (P8 payload trimming).
         */
        internal fun trimInstructionForRequest(instruction: String): String {
            val trimmed = instruction.trim()
            val stripped = REDUNDANT_OUTPUT_SUFFIX_REGEX.replace(trimmed, "").trim()
            return if (stripped.length >= 12) stripped else trimmed
        }

        /**
         * Compute a tight `maxOutputTokens` budget sized to the payload and command type (P8).
         */
        internal fun computeMaxOutputTokens(payloadText: String, trigger: String?): Int {
            val normTrigger = trigger?.trim()?.lowercase()
            val approxInputTokens = (payloadText.length / 3).coerceAtLeast(32)
            return when {
                normTrigger in SHORT_OUTPUT_TRIGGERS ->
                    (approxInputTokens * 2 + 128).coerceIn(256, 1536)
                normTrigger in LONG_OUTPUT_TRIGGERS ->
                    (approxInputTokens * 4 + 512).coerceIn(1024, 4096)
                else ->
                    (approxInputTokens * 3 + 256).coerceIn(512, 2048)
            }
        }
    }

    private sealed class SingleRequestOutcome {
        data class Success(val text: String) : SingleRequestOutcome()
        data class DailyQuota429(val message: String, val resetEpochMs: Long) : SingleRequestOutcome()
        data class PerMinute429(val message: String) : SingleRequestOutcome()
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
                    modelPreferences.updateFetchedModels(provider, parsed)
                    onDiagnostic?.invoke("MODELS_OK", "${provider.name} count=${parsed.size}")
                    parsed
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

        val primaryPlan = modelPreferences.resolvePlan(activeProvider, trigger)

        // Pinned model: strictly respect the user's pin and never silently fall back (P5)
        if (primaryPlan.isPinned) {
            val pinnedCandidate = primaryPlan.candidates.first()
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
        var exhaustedResetMs: Long? = null
        var allDailyExhausted = true

        for (candidate in primaryPlan.candidates) {
            if (quotaTracker.isExhausted(candidate.modelId)) {
                if (switchedFromModel == null && candidate.modelId == primaryPlan.primaryModelId) {
                    switchedFromModel = candidate.modelId
                    exhaustedResetMs = quotaTracker.getExhaustedUntilMs(candidate.modelId)
                }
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
                        exhaustedResetTimeMs = exhaustedResetMs
                    )
                }
                is AiResult.NoKeysConfigured -> return@withContext result
                is AiResult.Error -> {
                    if (result.kind == AiErrorKind.DAILY_QUOTA_EXHAUSTED) {
                        if (switchedFromModel == null) {
                            switchedFromModel = candidate.modelId
                            exhaustedResetMs = result.resetTimeMs
                        }
                        continue
                    } else {
                        allDailyExhausted = false
                        return@withContext result
                    }
                }
            }
        }

        // Cross-provider fallback when active provider is completely daily-quota exhausted (P5)
        if (allDailyExhausted) {
            val otherProviders = keyManager.getOtherProvidersWithKeys(exclude = activeProvider)
            for (fallbackProvider in otherProviders) {
                val fbPlan = modelPreferences.resolvePlan(fallbackProvider, trigger)
                for (fbCandidate in fbPlan.candidates) {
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
                                exhaustedResetTimeMs = exhaustedResetMs
                            )
                        }
                        is AiResult.NoKeysConfigured -> break
                        is AiResult.Error -> {
                            if (fbResult.kind == AiErrorKind.DAILY_QUOTA_EXHAUSTED) {
                                continue
                            } else {
                                return@withContext fbResult
                            }
                        }
                    }
                }
            }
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

            when (val outcome = executeSingleRequest(provider, candidate, apiKey, payloadText, instruction, trigger)) {
                is SingleRequestOutcome.Success -> {
                    onKeyValidationResult?.invoke(provider, true)
                    return AiResult.Success(
                        text = outcome.text,
                        modelUsed = candidate.modelId,
                        providerUsed = provider
                    )
                }

                is SingleRequestOutcome.DailyQuota429 -> {
                    // P1 + P4: Daily-quota 429 -> NO retry, fail fast, record exhausted state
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
        instruction: String,
        trigger: String?
    ): SingleRequestOutcome {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(candidate, apiKey, payloadText, instruction, trigger)
                Provider.GROQ -> buildGroqRequest(candidate, apiKey, payloadText, instruction, trigger)
                Provider.OPENAI -> buildOpenAiRequest(candidate, apiKey, payloadText, instruction, trigger)
            }

            val response = httpClient.executeAsync(request)

            response.use { resp ->
                val responseBody = resp.body?.string()

                // Count every request that reached the provider (excluding auth rejection)
                if (resp.code != 401 && resp.code != 403) {
                    quotaTracker.recordRequest(candidate.modelId)
                }

                if (!resp.isSuccessful) {
                    val errorMsg = parseErrorMessage(responseBody) ?: resp.message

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
                            "${provider.name}/${candidate.modelId} type=$limitType: ${errorMsg.take(100)}"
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
                            "${provider.name} HTTP ${resp.code}: ${errorMsg.take(100)}"
                        )
                        return SingleRequestOutcome.AuthFailure(
                            code = resp.code,
                            message = "HTTP ${resp.code}: $errorMsg"
                        )
                    }

                    val isHttpTimeout = resp.code == 408 || resp.code == 504
                    val isServerError = resp.code in 500..599
                    onDiagnostic?.invoke(
                        if (isHttpTimeout) "NET_TIMEOUT" else "NET_HTTP_ERR",
                        "${provider.name}/${candidate.modelId} HTTP ${resp.code}: ${errorMsg.take(100)}"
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
    // Request Builders (P8 trimmed payloads + thinking OFF)
    // ──────────────────────────────────────────────

    private fun buildGeminiRequest(
        candidate: ModelCandidate,
        apiKey: String,
        payloadText: String,
        instruction: String,
        trigger: String?
    ): Request {
        val url = geminiUrlBuilder?.invoke(apiKey)
            ?: geminiModelUrlBuilder(candidate.modelId, apiKey)
        val trimmedInstruction = trimInstructionForRequest(instruction)
        val isGemma = ModelCatalog.isGemmaModel(candidate.modelId)
        val maxTokens = computeMaxOutputTokens(payloadText, trigger)

        val payload = JSONObject().apply {
            if (!isGemma) {
                put("system_instruction", JSONObject().apply {
                    put("parts", JSONArray().apply {
                        put(JSONObject().put("text", SYSTEM_GUARDRAIL))
                    })
                })
            }

            val userPrompt = if (isGemma) {
                "$SYSTEM_GUARDRAIL\n\n$trimmedInstruction\n\n---\n\n$payloadText"
            } else {
                "$trimmedInstruction\n\n---\n\n$payloadText"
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
                put("temperature", 0.2)
                put("maxOutputTokens", maxTokens)
                if (candidate.thinkingOff && !isGemma) {
                    put("thinkingConfig", JSONObject().put("thinkingBudget", 0))
                }
            })
        }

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
        trigger: String?
    ): Request {
        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction,
            trigger = trigger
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
        trigger: String?
    ): Request {
        val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
        val url = "$baseUrl/chat/completions"

        val payload = buildChatCompletionPayload(
            model = candidate.modelId,
            payloadText = payloadText,
            instruction = instruction,
            trigger = trigger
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
        trigger: String?
    ): JSONObject {
        val trimmedInstruction = trimInstructionForRequest(instruction)
        val maxTokens = computeMaxOutputTokens(payloadText, trigger)
        return JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", SYSTEM_GUARDRAIL)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "$trimmedInstruction\n\n---\n\n$payloadText")
                })
            })
            put("temperature", 0.2)
            put("max_tokens", maxTokens)
        }
    }

    // ──────────────────────────────────────────────
    // Response Parsers
    // ──────────────────────────────────────────────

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

    private fun parseErrorMessage(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null

        return try {
            val json = JSONObject(responseBody)
            val errorObj = json.optJSONObject("error")
            val nestedMessage = errorObj?.optString("message", "")?.takeIf { it.isNotBlank() }
            if (nestedMessage != null) return nestedMessage

            val directError = json.opt("error") as? String
            directError?.takeIf { it.isNotBlank() } ?: responseBody.take(200)
        } catch (e: Exception) {
            responseBody.take(200)
        }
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
