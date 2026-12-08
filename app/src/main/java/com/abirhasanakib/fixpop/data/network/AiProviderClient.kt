// app/src/main/java/com/abirhasanakib/fixpop/data/network/AiProviderClient.kt
package com.abirhasanakib.fixpop.data.network

import android.util.Log
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCandidate
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelFailureKind
import com.abirhasanakib.fixpop.engine.ModelFamily
import com.abirhasanakib.fixpop.engine.ModelPreferences
import com.abirhasanakib.fixpop.engine.QuotaTracker
import com.abirhasanakib.fixpop.engine.UserMessages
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
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Generic OkHttp-based LLM client supporting Google Gemini, Groq, and
 * OpenAI-compatible endpoints (Ollama, LM Studio, etc.).
 *
 * Key behaviors:
 * - Applies per-family thinking control according to active [SpeedMode] on the chosen model
 *   (pinned or Auto, without switching model class — Items 1 & 2):
 *   - `GEMINI_3`: always sends `generationConfig.thinkingConfig.thinkingLevel` (`minimal`/`low`/`high`
 *     for Flash/Lite; `low`/`medium`/`high` for Pro), NEVER `thinkingBudget`.
 *   - `GEMINI_2_5`: sends `thinkingConfig.thinkingBudget = 0` on Fast/Balanced, omits on Quality.
 *   - `GEMMA` / `GEMINI_LEGACY` / `OTHER`: omits `thinkingConfig`.
 * - Enforces bounded timeouts (`CONNECT=5s`, `READ=8s`, `CALL=9s`), `MAX_RETRIES=2` (1 initial + 1 retry
 *   for transient 429-RPM/5xx/timeout), and an overall `15_000ms` deadline budget per command (Item 3).
 * - Fails fast with 0 retries on daily-quota 429, 404 model-unavailable, unsupported model type,
 *   unreachable server, and single-key auth errors (Items 3 & 12).
 * - Never hard-blocks on a dead pinned model: falls back through ranked Auto candidates and other
 *   configured providers, invoking [onPinnedFallback] / [onPinnedRecovered] (Item 3).
 * - Records honest success/failure telemetry and latency into [QuotaTracker] while preserving
 *   attempt-based internal quota protection (Items 9 & 12).
 * - Enforces output faithfulness, same-language/same-script parity (including Bangla), and
 *   multi-language translation accuracy in [SYSTEM_GUARDRAIL] (Item 15).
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
    private val onDiagnostic: ((tag: String, detail: String) -> Unit)? = null,
    private val overallBudgetMs: Long = OVERALL_BUDGET_MS,
    private val onPinnedFallback: ((fromModel: String, toModel: String) -> Unit)? = null,
    private val onPinnedRecovered: (() -> Unit)? = null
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

        // Bounded retry limits & total command deadline budget (Item 3)
        internal const val MAX_RETRIES = 2 // 1 initial + at most 1 retry for transient 429-RPM/5xx/timeout/IO
        internal const val MAX_RPM_RETRIES = 1 // at most 1 short backoff retry for per-minute 429
        private const val MAX_RPM_BACKOFF_MS = 1_500L
        private const val MAX_TRANSIENT_FALLBACKS = 2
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
         * Build the default OkHttpClient tuned for mobile LLM latency with
         * tight bounded timeouts, HTTP/2 ping keepalive, and modest connection pooling (Item 3).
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

        internal fun mapToModelFailureKind(kind: AiErrorKind): ModelFailureKind = when (kind) {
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
            resetTimeMs: Long? = null,
            isPinnedModel: Boolean = false
        ): String = when (kind) {
            AiErrorKind.UNSUPPORTED_MODEL_TYPE -> UserMessages.UNSUPPORTED_MODEL_TYPE
            AiErrorKind.SERVER_UNREACHABLE -> UserMessages.SERVER_UNREACHABLE
            AiErrorKind.MODEL_UNAVAILABLE ->
                if (isPinnedModel) UserMessages.MODEL_UNAVAILABLE_PINNED else UserMessages.MODEL_UNAVAILABLE_ALL
            AiErrorKind.DAILY_QUOTA_EXHAUSTED -> {
                if (isPinnedModel && !modelId.isNullOrBlank()) {
                    UserMessages.dailyLimitPinned(modelId, resetTimeMs)
                } else {
                    UserMessages.dailyLimitAllExhausted(resetTimeMs)
                }
            }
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
        data class DailyQuota429(val message: String, val resetEpochMs: Long) : SingleRequestOutcome()
        data class PerMinute429(val message: String) : SingleRequestOutcome()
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
        val unavailableModels = activeKeyFp?.let { quotaTracker.getUnavailableModelsForKey(it) }.orEmpty()
        val primaryPlan = modelPreferences.resolvePlan(
            provider = activeProvider,
            trigger = trigger,
            unavailableModels = unavailableModels,
            quotaTracker = quotaTracker,
            keyFingerprint = activeKeyFp
        )

        val planWasPinned = primaryPlan.isPinned
        val pinnedModelId = if (planWasPinned) primaryPlan.primaryModelId else null

        var switchedFromModel: String? = null
        var switchedFromPinnedModel = false
        var switchedBecauseUnavailable = false
        var exhaustedResetMs: Long? = null
        var sawAnyDailyExhausted = false
        var sawAnyUnavailable = unavailableModels.isNotEmpty() && primaryPlan.candidates.isEmpty()
        var lastFallbackError: AiResult.Error? = null
        var canCrossProviderFallback = true
        var attemptedAnyHttp = false
        var transientFallbacksUsed = 0

        // Iterate ordered candidates: pinned first (if pinned) followed by adaptively ranked Auto fallbacks (Item 3).
        // Never hard-block on a dead pinned model!
        for (candidate in primaryPlan.candidates) {
            if (attemptedAnyHttp && remainingBudgetMs(deadlineNanos) <= 0L) {
                break
            }

            if (activeKeyFp != null && quotaTracker.isUnavailableForKey(activeKeyFp, candidate.modelId)) {
                if (candidate.pinned) {
                    onDiagnostic?.invoke("MODEL_UNAVAILABLE", "${activeProvider.name}/${candidate.modelId} pinned=true cached=true")
                    switchedFromModel = candidate.modelId
                    switchedFromPinnedModel = true
                    switchedBecauseUnavailable = true
                } else if (switchedFromModel == null && candidate.modelId == primaryPlan.primaryModelId) {
                    switchedFromModel = candidate.modelId
                    switchedBecauseUnavailable = true
                }
                sawAnyUnavailable = true
                continue
            }

            if (quotaTracker.isExhausted(candidate.modelId)) {
                val resetMs = quotaTracker.getExhaustedUntilMs(candidate.modelId)
                if (candidate.pinned) {
                    onDiagnostic?.invoke("QUOTA_BLOCKED", "${activeProvider.name}/${candidate.modelId} pinned=true cached=true")
                    switchedFromModel = candidate.modelId
                    switchedFromPinnedModel = true
                    exhaustedResetMs = resetMs
                    switchedBecauseUnavailable = false
                } else if (switchedFromModel == null && candidate.modelId == primaryPlan.primaryModelId) {
                    switchedFromModel = candidate.modelId
                    exhaustedResetMs = resetMs
                    switchedBecauseUnavailable = false
                }
                sawAnyDailyExhausted = true
                continue
            }

            attemptedAnyHttp = true
            val result = executeModelWithRetries(
                provider = activeProvider,
                candidate = candidate,
                payloadText = text,
                instruction = instruction,
                trigger = trigger,
                isPinned = candidate.pinned,
                deadlineNanos = deadlineNanos
            )

            when (result) {
                is AiResult.Success -> {
                    if (planWasPinned && pinnedModelId != null) {
                        if (candidate.pinned) {
                            onPinnedRecovered?.invoke()
                        } else {
                            onPinnedFallback?.invoke(pinnedModelId, candidate.modelId)
                        }
                    }
                    return@withContext result.copy(
                        switchedFromModel = switchedFromModel,
                        exhaustedResetTimeMs = exhaustedResetMs,
                        switchedBecauseUnavailable = switchedBecauseUnavailable,
                        switchedFromPinnedModel = switchedFromPinnedModel
                    )
                }
                is AiResult.NoKeysConfigured -> return@withContext result
                is AiResult.Error -> {
                    lastFallbackError = result
                    when (result.kind) {
                        AiErrorKind.MODEL_UNAVAILABLE -> {
                            sawAnyUnavailable = true
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                switchedBecauseUnavailable = true
                            }
                            if (candidate.pinned) {
                                switchedFromPinnedModel = true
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
                            if (candidate.pinned) {
                                switchedFromPinnedModel = true
                            }
                            continue
                        }
                        AiErrorKind.UNSUPPORTED_MODEL_TYPE -> {
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                switchedBecauseUnavailable = true
                            }
                            if (candidate.pinned) {
                                switchedFromPinnedModel = true
                            }
                            continue
                        }
                        AiErrorKind.SERVER_UNREACHABLE -> {
                            // Whole provider endpoint is unreachable -> stop trying models on this provider
                            // and fall back immediately to other configured providers (Item 3).
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                switchedBecauseUnavailable = true
                            }
                            if (candidate.pinned) {
                                switchedFromPinnedModel = true
                            }
                            break
                        }
                        AiErrorKind.SERVER_ERROR,
                        AiErrorKind.TIMEOUT -> {
                            if (switchedFromModel == null) {
                                switchedFromModel = candidate.modelId
                                switchedBecauseUnavailable = true
                            }
                            if (candidate.pinned) {
                                switchedFromPinnedModel = true
                            }
                            transientFallbacksUsed++
                            if (transientFallbacksUsed <= MAX_TRANSIENT_FALLBACKS && remainingBudgetMs(deadlineNanos) > 0L) {
                                continue
                            }
                            break
                        }
                        AiErrorKind.RATE_LIMITED,
                        AiErrorKind.AUTH_INVALID,
                        AiErrorKind.BAD_REQUEST,
                        AiErrorKind.EMPTY_RESPONSE,
                        AiErrorKind.NETWORK,
                        AiErrorKind.UNKNOWN -> {
                            canCrossProviderFallback = false
                            return@withContext result
                        }
                    }
                }
            }
        }

        // Cross-provider fallback when active provider is unreachable or has no working models left (Item 3 / P5)
        if (canCrossProviderFallback && (!attemptedAnyHttp || remainingBudgetMs(deadlineNanos) > 0L)) {
            val otherProviders = keyManager.getOtherProvidersWithKeys(exclude = activeProvider)
            for (fallbackProvider in otherProviders) {
                if (attemptedAnyHttp && remainingBudgetMs(deadlineNanos) <= 0L) break

                val fbKeyFp = keyManager.getActiveKeyFingerprint(fallbackProvider)
                val fbUnavailable = fbKeyFp?.let { quotaTracker.getUnavailableModelsForKey(it) }.orEmpty()
                val fbPlan = modelPreferences.resolvePlan(
                    provider = fallbackProvider,
                    trigger = trigger,
                    unavailableModels = fbUnavailable,
                    quotaTracker = quotaTracker,
                    keyFingerprint = fbKeyFp
                )
                for (fbCandidate in fbPlan.candidates) {
                    if (attemptedAnyHttp && remainingBudgetMs(deadlineNanos) <= 0L) break
                    if (fbKeyFp != null && quotaTracker.isUnavailableForKey(fbKeyFp, fbCandidate.modelId)) continue
                    if (quotaTracker.isExhausted(fbCandidate.modelId)) continue

                    onDiagnostic?.invoke(
                        "PROVIDER_FALLBACK",
                        "${activeProvider.name}->${fallbackProvider.name}/${fbCandidate.modelId}"
                    )
                    attemptedAnyHttp = true
                    val fbResult = executeModelWithRetries(
                        provider = fallbackProvider,
                        candidate = fbCandidate,
                        payloadText = text,
                        instruction = instruction,
                        trigger = trigger,
                        isPinned = false,
                        deadlineNanos = deadlineNanos
                    )
                    when (fbResult) {
                        is AiResult.Success -> {
                            val fromModel = switchedFromModel ?: primaryPlan.primaryModelId
                            if (planWasPinned && pinnedModelId != null) {
                                onPinnedFallback?.invoke(pinnedModelId, fbCandidate.modelId)
                            }
                            return@withContext fbResult.copy(
                                switchedFromModel = fromModel,
                                exhaustedResetTimeMs = exhaustedResetMs,
                                switchedBecauseUnavailable = switchedBecauseUnavailable,
                                switchedFromPinnedModel = planWasPinned
                            )
                        }
                        is AiResult.NoKeysConfigured -> break
                        is AiResult.Error -> {
                            lastFallbackError = fbResult
                            when (fbResult.kind) {
                                AiErrorKind.SERVER_UNREACHABLE -> break
                                AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                                AiErrorKind.MODEL_UNAVAILABLE,
                                AiErrorKind.UNSUPPORTED_MODEL_TYPE,
                                AiErrorKind.SERVER_ERROR,
                                AiErrorKind.TIMEOUT,
                                AiErrorKind.RATE_LIMITED -> continue
                                else -> return@withContext fbResult
                            }
                        }
                    }
                }
            }
        }

        // Surface the most specific real failure reason (Item 12)
        val specificError = lastFallbackError
        if (specificError != null &&
            specificError.kind !in setOf(AiErrorKind.DAILY_QUOTA_EXHAUSTED, AiErrorKind.MODEL_UNAVAILABLE)
        ) {
            return@withContext specificError
        }

        val onlySinglePinnedCandidate = planWasPinned && primaryPlan.candidates.size <= 1
        if (!sawAnyDailyExhausted && sawAnyUnavailable) {
            return@withContext AiResult.Error(
                message = if (onlySinglePinnedCandidate) {
                    "Model ${primaryPlan.primaryModelId} is not available for your API key"
                } else {
                    "No available models for your API key"
                },
                code = 404,
                kind = AiErrorKind.MODEL_UNAVAILABLE,
                modelId = primaryPlan.primaryModelId,
                isPinnedModel = onlySinglePinnedCandidate,
                userMessage = buildUserMessage(
                    kind = AiErrorKind.MODEL_UNAVAILABLE,
                    modelId = primaryPlan.primaryModelId,
                    isPinnedModel = onlySinglePinnedCandidate
                )
            )
        }

        val finalResetMs = exhaustedResetMs ?: quotaTracker.nextResetEpochMs()
        AiResult.Error(
            message = if (onlySinglePinnedCandidate) {
                "Daily quota exhausted for pinned model ${primaryPlan.primaryModelId}"
            } else {
                "Daily quota exhausted for all available models"
            },
            code = 429,
            kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
            modelId = primaryPlan.primaryModelId,
            resetTimeMs = finalResetMs,
            isPinnedModel = onlySinglePinnedCandidate,
            userMessage = buildUserMessage(
                kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
                modelId = primaryPlan.primaryModelId,
                resetTimeMs = finalResetMs,
                isPinnedModel = onlySinglePinnedCandidate
            )
        )
    }

    private fun remainingBudgetMs(deadlineNanos: Long): Long =
        ((deadlineNanos - System.nanoTime()) / 1_000_000L).coerceAtLeast(0L)

    // ──────────────────────────────────────────────
    // Per-Model Execution with Bounded Retry & Deadline Policy (Item 3)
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
        var rpmRetriesUsed = 0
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
            Log.d(
                TAG,
                "Attempt $attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} " +
                    "mode=${candidate.speedMode.name} thinking=$thinkingDesc pinned=$isPinned"
            )
            onDiagnostic?.invoke(
                "NET_REQ",
                "${provider.name}/${candidate.modelId} mode=${candidate.speedMode.name} " +
                    "thinking=$thinkingDesc pinned=$isPinned attempt=$attempt/$MAX_RETRIES"
            )

            when (val outcome = executeSingleRequest(provider, candidate, apiKey, payloadText, instruction, deadlineNanos)) {
                is SingleRequestOutcome.Success -> {
                    quotaTracker.recordSuccess(candidate.modelId, outcome.latencyMs, keyFingerprint = keyFp)
                    onKeyValidationResult?.invoke(provider, true)
                    return AiResult.Success(
                        text = outcome.text,
                        modelUsed = candidate.modelId,
                        providerUsed = provider
                    )
                }

                is SingleRequestOutcome.DailyQuota429 -> {
                    // Item 3 + P1/P4: Daily-quota / limit-0 429 -> 0 retries, fail fast, record exhausted state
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
                            resetTimeMs = recordedReset,
                            isPinnedModel = isPinned
                        )
                    )
                }

                is SingleRequestOutcome.ModelUnavailable -> {
                    // Item 3 + 12: HTTP 404 / deprecated model -> 0 retries, persist per-key unavailability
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
                        userMessage = buildUserMessage(
                            kind = AiErrorKind.MODEL_UNAVAILABLE,
                            provider = provider,
                            modelId = candidate.modelId,
                            isPinnedModel = isPinned
                        )
                    )
                }

                is SingleRequestOutcome.UnsupportedModelType -> {
                    // Item 3 + 12: Non-text / speech / TTS / modality error -> 0 retries, NEVER daily quota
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
                        userMessage = UserMessages.UNSUPPORTED_MODEL_TYPE
                    )
                }

                is SingleRequestOutcome.ServerUnreachable -> {
                    // Item 3 + 12: Connection refused / DNS failure / no route -> 0 retries, trigger provider fallback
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
                        userMessage = UserMessages.SERVER_UNREACHABLE
                    )
                }

                is SingleRequestOutcome.PerMinute429 -> {
                    // Item 3: Per-minute rate limit -> at most 1 short backoff retry within budget
                    quotaTracker.recordFailure(candidate.modelId, ModelFailureKind.RATE_LIMITED, keyFingerprint = keyFp)
                    val error = AiResult.Error(
                        message = outcome.message,
                        code = 429,
                        isTimeout = false,
                        kind = AiErrorKind.RATE_LIMITED,
                        modelId = candidate.modelId,
                        isPinnedModel = isPinned,
                        userMessage = UserMessages.RATE_LIMITED
                    )
                    lastError = error
                    val remaining = remainingBudgetMs(deadlineNanos)
                    if (rpmRetriesUsed < MAX_RPM_RETRIES && attempt < MAX_RETRIES && remaining > 0L) {
                        rpmRetriesUsed++
                        onDiagnostic?.invoke(
                            "NET_RETRY",
                            "attempt=$attempt/$MAX_RETRIES provider=${provider.name} model=${candidate.modelId} code=429 type=RPM"
                        )
                        val backoffMs = minOf(retryDelayMs(attempt), MAX_RPM_BACKOFF_MS, remaining)
                        if (backoffMs > 0L) delay(backoffMs)
                        continue
                    }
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
                        userMessage = UserMessages.AUTH_INVALID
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
                        userMessage = outcome.error.userMessage ?: buildUserMessage(
                            kind = outcome.error.kind,
                            provider = provider,
                            modelId = candidate.modelId,
                            code = outcome.error.code,
                            detail = outcome.error.message,
                            isPinnedModel = isPinned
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
                        userMessage = outcome.error.userMessage ?: buildUserMessage(
                            kind = outcome.error.kind,
                            provider = provider,
                            modelId = candidate.modelId,
                            code = outcome.error.code,
                            detail = outcome.error.message,
                            isPinnedModel = isPinned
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
            userMessage = UserMessages.REQUEST_TIMED_OUT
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
        deadlineNanos: Long
    ): SingleRequestOutcome {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(candidate, apiKey, payloadText, instruction)
                Provider.GROQ -> buildGroqRequest(candidate, apiKey, payloadText, instruction)
                Provider.OPENAI -> buildOpenAiRequest(candidate, apiKey, payloadText, instruction)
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
                        userMessage = UserMessages.REQUEST_TIMED_OUT
                    )
                )
            }

            response.use { resp ->
                val responseBody = resp.body?.string()
                val latencyMs = ((System.nanoTime() - reqStartNanos) / 1_000_000L).coerceAtLeast(1L)

                // Count every request that reached the provider (excluding auth/404 rejections)
                // Internal quota protection stays attempt-based (Item 12).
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
