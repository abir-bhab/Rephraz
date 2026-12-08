// app/src/main/java/com/abirhasanakib/fixpop/engine/ModelCatalog.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Speed/quality tier controlling thinking depth on the chosen model (pinned or Auto).
 */
enum class SpeedMode(val displayName: String, val subtitle: String) {
    FAST("Fast", "Quickest replies, minimal thinking"),
    BALANCED("Balanced", "Light reasoning, quick replies"),
    QUALITY("Quality", "Deepest reasoning for best results");

    val thinkingOff: Boolean
        get() = this == FAST || this == BALANCED

    companion object {
        fun fromName(name: String?): SpeedMode =
            entries.find { it.name.equals(name?.trim(), ignoreCase = true) } ?: FAST
    }
}

/**
 * Defensive JSON value extractors shared across persisted engine state stores (Item 0).
 *
 * Defends against Android libcore's `org.json.JSONObject.optString` returning literal `"null"`
 * for JSON `null`, `optInt` returning `0` on malformed strings, and out-of-range epoch timestamps
 * throwing `DateTimeException` in `Instant.ofEpochMilli`.
 */
internal object SafeJson {
    private const val ONE_YEAR_MS = 365L * 24L * 60L * 60L * 1000L

    fun optCleanString(obj: JSONObject, key: String): String? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key)
        if (raw == null || raw === JSONObject.NULL || raw !is String) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null
        return trimmed
    }

    fun optCleanString(arr: JSONArray, index: Int): String? {
        if (index < 0 || index >= arr.length() || arr.isNull(index)) return null
        val raw = arr.opt(index)
        if (raw == null || raw === JSONObject.NULL || raw !is String) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.equals("null", ignoreCase = true)) return null
        return trimmed
    }

    fun optStringOrEmpty(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val raw = obj.opt(key)
        if (raw == null || raw === JSONObject.NULL || raw !is String) return ""
        return if (raw.trim().equals("null", ignoreCase = true)) "" else raw
    }

    fun optNonNegativeIntOrNull(obj: JSONObject, key: String): Int? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        if (raw === JSONObject.NULL) return null
        val value: Int? = when (raw) {
            is Int -> raw
            is Long -> if (raw in 0L..Int.MAX_VALUE.toLong()) raw.toInt() else null
            is Number -> {
                val d = raw.toDouble()
                if (d.isFinite() && d >= 0.0 && d <= Int.MAX_VALUE.toDouble() && d == Math.floor(d)) {
                    d.toInt()
                } else {
                    null
                }
            }
            is String -> raw.trim().toIntOrNull()
            else -> null
        }
        return value?.takeIf { it >= 0 }
    }

    fun optPositiveIntOrNull(obj: JSONObject, key: String): Int? =
        optNonNegativeIntOrNull(obj, key)?.takeIf { it > 0 }

    fun optNonNegativeDoubleOrNull(obj: JSONObject, key: String): Double? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        if (raw === JSONObject.NULL) return null
        val value: Double? = when (raw) {
            is Number -> raw.toDouble()
            is String -> raw.trim().toDoubleOrNull()
            else -> null
        }
        return value?.takeIf { it.isFinite() && it >= 0.0 }
    }

    fun optSaneEpochMs(
        obj: JSONObject,
        key: String,
        nowMs: Long = System.currentTimeMillis(),
        maxFutureMs: Long = ONE_YEAR_MS
    ): Long? {
        if (!obj.has(key) || obj.isNull(key)) return null
        val raw = obj.opt(key) ?: return null
        if (raw === JSONObject.NULL) return null
        val value: Long? = when (raw) {
            is Long -> raw
            is Int -> raw.toLong()
            is Number -> {
                val d = raw.toDouble()
                if (d.isFinite() && d > 0.0 && d <= Long.MAX_VALUE.toDouble()) d.toLong() else null
            }
            is String -> raw.trim().toLongOrNull()
            else -> null
        }
        if (value == null || value <= 0L) return null
        val maxAllowed = if (nowMs > Long.MAX_VALUE - maxFutureMs) Long.MAX_VALUE else nowMs + maxFutureMs
        if (value > maxAllowed) return null
        return if (runCatching { Instant.ofEpochMilli(value) }.isSuccess) value else null
    }
}

/**
 * Capability & fallback tier for an LLM model.
 */
enum class ModelClass {
    LITE,
    FLASH,
    PRO,
    GEMMA;

    companion object {
        fun fromName(name: String?): ModelClass =
            entries.find { it.name.equals(name, ignoreCase = true) } ?: FLASH
    }
}

/**
 * Model family classification used for per-family request shaping (e.g., thinkingConfig rules).
 */
enum class ModelFamily {
    GEMINI_3,
    GEMINI_2_5,
    GEMINI_LEGACY,
    GEMMA,
    OTHER
}

/**
 * Metadata for an available model, including its fallback class, family, and known free-tier daily limit.
 * [dailyFreeLimit] is null for unknown models (UI shows count only, no total).
 */
data class ModelDescriptor(
    val id: String,
    val provider: Provider,
    val displayName: String,
    val modelClass: ModelClass,
    val dailyFreeLimit: Int?,
    val supportsThinkingControl: Boolean,
    val family: ModelFamily = ModelCatalog.modelFamily(id, provider)
)

/**
 * Per-command routing override under Rule A: if a specific command needs a stronger
 * model class or explicit model, only that command moves without slowing down the rest of the app.
 */
data class CommandModelOverride(
    val targetClass: ModelClass? = null,
    val explicitModelId: String? = null,
    val thinkingOff: Boolean = true
)

/**
 * Built-in model definitions, free-tier daily quota limits, Google `/v1beta/models` parser,
 * and deterministic fallback ordering across model classes.
 */
object ModelCatalog {

    const val DEFAULT_GEMINI_MODEL = "gemini-3.5-flash-lite"
    const val DEFAULT_GROQ_MODEL = "llama-3.1-8b-instant"
    const val DEFAULT_OPENAI_MODEL = "llama3"

    /**
     * Known free-tier Requests-Per-Day (RPD) limits for listed models.
     * Any model absent from this map returns null (count only, no total).
     */
    val KNOWN_DAILY_LIMITS: Map<String, Int> = mapOf(
        "gemini-3.5-flash-lite" to 1000,
        "gemini-2.5-flash-lite" to 1000,
        "gemini-2.0-flash-lite" to 1000,
        "gemini-3.5-flash" to 250,
        "gemini-3.6-flash" to 250,
        "gemini-3.8-flash" to 250,
        "gemini-2.5-flash" to 250,
        "gemini-2.0-flash" to 200,
        "gemini-3.5-pro" to 0,
        "gemini-3.1-pro" to 0,
        "gemini-2.5-pro" to 0,
        "gemma-3-27b-it" to 14400,
        "gemma-3-12b-it" to 14400,
        "llama-3.1-8b-instant" to 14400,
        "llama-3.3-70b-versatile" to 1000
    )

    private val BUILT_IN_GEMINI: List<ModelDescriptor> = listOf(
        ModelDescriptor(
            id = "gemini-3.5-flash-lite",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.5 Flash-Lite",
            modelClass = ModelClass.LITE,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.5-flash-lite"],
            supportsThinkingControl = true,
            family = ModelFamily.GEMINI_3
        ),
        ModelDescriptor(
            id = "gemini-3.5-flash",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.5 Flash",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.5-flash"],
            supportsThinkingControl = true,
            family = ModelFamily.GEMINI_3
        ),
        ModelDescriptor(
            id = "gemini-3.8-flash",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.8 Flash",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.8-flash"],
            supportsThinkingControl = true,
            family = ModelFamily.GEMINI_3
        ),
        ModelDescriptor(
            id = "gemini-3.5-pro",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.5 Pro",
            modelClass = ModelClass.PRO,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.5-pro"],
            supportsThinkingControl = true,
            family = ModelFamily.GEMINI_3
        ),
        ModelDescriptor(
            id = "gemini-3.1-pro",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.1 Pro",
            modelClass = ModelClass.PRO,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.1-pro"],
            supportsThinkingControl = true,
            family = ModelFamily.GEMINI_3
        ),
        ModelDescriptor(
            id = "gemma-3-27b-it",
            provider = Provider.GEMINI,
            displayName = "Gemma 3 27B",
            modelClass = ModelClass.GEMMA,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemma-3-27b-it"],
            supportsThinkingControl = false,
            family = ModelFamily.GEMMA
        ),
        ModelDescriptor(
            id = "gemma-3-12b-it",
            provider = Provider.GEMINI,
            displayName = "Gemma 3 12B",
            modelClass = ModelClass.GEMMA,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemma-3-12b-it"],
            supportsThinkingControl = false,
            family = ModelFamily.GEMMA
        )
    )

    private val BUILT_IN_GROQ: List<ModelDescriptor> = listOf(
        ModelDescriptor(
            id = DEFAULT_GROQ_MODEL,
            provider = Provider.GROQ,
            displayName = "Llama 3.1 8B Instant",
            modelClass = ModelClass.LITE,
            dailyFreeLimit = KNOWN_DAILY_LIMITS[DEFAULT_GROQ_MODEL],
            supportsThinkingControl = false,
            family = ModelFamily.OTHER
        ),
        ModelDescriptor(
            id = "llama-3.3-70b-versatile",
            provider = Provider.GROQ,
            displayName = "Llama 3.3 70B Versatile",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["llama-3.3-70b-versatile"],
            supportsThinkingControl = false,
            family = ModelFamily.OTHER
        )
    )

    private val BUILT_IN_OPENAI: List<ModelDescriptor> = listOf(
        ModelDescriptor(
            id = DEFAULT_OPENAI_MODEL,
            provider = Provider.OPENAI,
            displayName = "Llama 3 (Default)",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = null,
            supportsThinkingControl = false,
            family = ModelFamily.OTHER
        )
    )

    fun builtInModels(provider: Provider): List<ModelDescriptor> = when (provider) {
        Provider.GEMINI -> BUILT_IN_GEMINI
        Provider.GROQ -> BUILT_IN_GROQ
        Provider.OPENAI -> BUILT_IN_OPENAI
    }

    fun knownDailyLimit(modelId: String): Int? {
        val normalized = normalizeModelId(modelId)
        return KNOWN_DAILY_LIMITS[normalized]
    }

    fun normalizeModelId(rawId: String): String =
        rawId.trim().removePrefix("models/")

    fun isGemmaModel(modelId: String): Boolean =
        normalizeModelId(modelId).startsWith("gemma", ignoreCase = true)

    /**
     * Classify [modelId] on [provider] into its [ModelFamily] for per-family request shaping.
     * For [ModelFamily.GEMINI_3] (modern Gemini 3+/4+ models), never send `thinkingBudget`.
     */
    fun modelFamily(modelId: String, provider: Provider): ModelFamily {
        if (provider != Provider.GEMINI) return ModelFamily.OTHER
        val id = normalizeModelId(modelId).lowercase()
        return when {
            id.startsWith("gemma") -> ModelFamily.GEMMA
            id.startsWith("gemini-2.5") -> ModelFamily.GEMINI_2_5
            id.startsWith("gemini-3") ||
                id.startsWith("gemini-4") ||
                id == "gemini-flash-latest" ||
                id == "gemini-pro-latest" ||
                id == "gemini-flash-lite-latest" -> ModelFamily.GEMINI_3
            id.startsWith("gemini-1.") || id.startsWith("gemini-2.0") -> ModelFamily.GEMINI_LEGACY
            else -> ModelFamily.OTHER
        }
    }

    fun supportsThinkingControl(modelId: String, provider: Provider): Boolean {
        return when (modelFamily(modelId, provider)) {
            ModelFamily.GEMINI_2_5, ModelFamily.GEMINI_3 -> true
            ModelFamily.GEMINI_LEGACY, ModelFamily.GEMMA, ModelFamily.OTHER -> false
        }
    }

    private val MINI_TOKEN_REGEX = Regex("""(?:^|[-_/.])mini(?:$|[-_/.])""")
    private val PRO_TOKEN_REGEX = Regex("""(?:^|[-_/.])pro(?:$|[-_/.])""")
    private val ULTRA_TOKEN_REGEX = Regex("""(?:^|[-_/.])ultra(?:$|[-_/.])""")

    private val NON_TEXT_SUBSTRINGS = listOf(
        "orpheus",
        "canopylabs",
        "whisper",
        "playai",
        "kokoro",
        "transcrib",
        "speech",
        "audio",
        "imagen",
        "dall-e",
        "embedding",
        "moderation",
        "rerank",
        "lyria",
        "music",
        "realtime",
        "live-",
        "native-audio",
        "image-generation",
        "vision",
        "video",
        "voice",
        "robotics",
        "computer-use",
        "dialog",
        "guard",
        "text-to-speech",
        "speech-to-text"
    )

    private val NON_TEXT_TOKEN_REGEX = Regex("""(?:^|[-_/.])(tts|stt|bark|veo|aqa|live)(?:$|[-_/.])""")

    /**
     * Map [speedMode] to the Gemini 3 `thinkingConfig.thinkingLevel` string for [modelId] (Items 1 & 2).
     *
     * - Gemini 3 Pro models: FAST -> `"low"`, BALANCED -> `"medium"`, QUALITY -> `"high"`.
     * - Other Gemini 3 models (Flash / Flash-Lite / etc.): FAST -> `"minimal"`, BALANCED -> `"low"`, QUALITY -> `"high"`.
     */
    fun gemini3ThinkingLevel(speedMode: SpeedMode, modelId: String): String {
        val normalized = normalizeModelId(modelId).lowercase()
        val isPro = PRO_TOKEN_REGEX.containsMatchIn(normalized)
        return if (isPro) {
            when (speedMode) {
                SpeedMode.FAST -> "low"
                SpeedMode.BALANCED -> "medium"
                SpeedMode.QUALITY -> "high"
            }
        } else {
            when (speedMode) {
                SpeedMode.FAST -> "minimal"
                SpeedMode.BALANCED -> "low"
                SpeedMode.QUALITY -> "high"
            }
        }
    }

    /**
     * Returns true iff [modelId] is eligible for text-generation commands on [provider] (Items 0 & 12).
     * Excludes blank/`"null"` IDs and speech, TTS, STT, audio, transcription, voice, image, video,
     * embedding, moderation, rerank, vision-only, realtime/live, and AQA models across all providers.
     */
    @Suppress("UNUSED_PARAMETER")
    fun isTextGenerationModel(modelId: String, provider: Provider): Boolean {
        val id = normalizeModelId(modelId)
        if (id.isEmpty() || id.equals("null", ignoreCase = true)) return false
        val lower = id.lowercase()
        if (NON_TEXT_SUBSTRINGS.any { it in lower }) return false
        if (NON_TEXT_TOKEN_REGEX.containsMatchIn(lower)) return false
        return true
    }

    fun classifyModel(
        rawId: String,
        provider: Provider,
        displayName: String? = null
    ): ModelDescriptor {
        val id = normalizeModelId(rawId)
        val lower = id.lowercase()
        val modelClass = when {
            lower.startsWith("gemma") -> ModelClass.GEMMA
            lower.contains("lite") ||
                lower.contains("instant") ||
                lower.contains("8b") ||
                MINI_TOKEN_REGEX.containsMatchIn(lower) -> ModelClass.LITE
            PRO_TOKEN_REGEX.containsMatchIn(lower) ||
                ULTRA_TOKEN_REGEX.containsMatchIn(lower) -> ModelClass.PRO
            else -> ModelClass.FLASH
        }
        val family = modelFamily(id, provider)
        return ModelDescriptor(
            id = id,
            provider = provider,
            displayName = displayName?.takeIf { it.isNotBlank() } ?: id,
            modelClass = modelClass,
            dailyFreeLimit = knownDailyLimit(id),
            supportsThinkingControl = supportsThinkingControl(id, provider),
            family = family
        )
    }

    /**
     * Parse Google's `GET /v1beta/models` response into usable text-generation [ModelDescriptor]s.
     * Excludes non-text / embedding / media-only / speech models.
     */
    fun parseGoogleModelsResponse(responseBody: String): List<ModelDescriptor> {
        val json = runCatching { JSONObject(responseBody) }.getOrNull() ?: return emptyList()
        val modelsArray = json.optJSONArray("models") ?: return emptyList()

        val result = mutableListOf<ModelDescriptor>()
        val seen = HashSet<String>()
        for (i in 0 until modelsArray.length()) {
            val obj = modelsArray.optJSONObject(i) ?: continue
            val rawName = SafeJson.optCleanString(obj, "name") ?: continue
            val id = normalizeModelId(rawName)
            val lower = id.lowercase()

            if (!lower.startsWith("gemini-") && !lower.startsWith("gemma-")) continue
            if (!isTextGenerationModel(id, Provider.GEMINI)) continue

            val methods = obj.optJSONArray("supportedGenerationMethods")
            var supportsGenerate = false
            if (methods != null) {
                for (j in 0 until methods.length()) {
                    if (SafeJson.optCleanString(methods, j) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
            }
            if (!supportsGenerate) continue

            if (seen.add(id)) {
                val displayName = SafeJson.optCleanString(obj, "displayName") ?: id
                result.add(classifyModel(id, Provider.GEMINI, displayName))
            }
        }
        return result
    }

    /**
     * Parse OpenAI-compatible `GET /models` response (used by Groq and OpenAI/Ollama).
     * Filters out speech, TTS/STT, transcription, audio, image, video, embedding, moderation, and rerank models.
     */
    fun parseOpenAiModelsResponse(responseBody: String, provider: Provider): List<ModelDescriptor> {
        val json = runCatching { JSONObject(responseBody) }.getOrNull() ?: return emptyList()
        val dataArray = json.optJSONArray("data") ?: return emptyList()
        val result = mutableListOf<ModelDescriptor>()
        val seen = HashSet<String>()
        for (i in 0 until dataArray.length()) {
            val obj = dataArray.optJSONObject(i) ?: continue
            val rawId = SafeJson.optCleanString(obj, "id") ?: continue
            val id = normalizeModelId(rawId)
            if (!isTextGenerationModel(id, provider)) continue
            if (seen.add(id)) {
                result.add(classifyModel(id, provider, id))
            }
        }
        return result
    }

    /**
     * Adaptively rank the install's available models for Auto mode (Item 9).
     *
     * Rules:
     * - Excludes non-text models ([isTextGenerationModel]) and per-key 404-unavailable models.
     * - Deduplicates by normalized model ID, preserving the install's catalog order.
     * - Ranks healthy, quota-available models ahead of degraded/failing, exhausted, or unproven
     *   zero-free-tier models.
     * - Among healthy quota-available models, ranks by observed reliability (smoothed success rate),
     *   remaining quota pressure (only demoting models running low < 20% remaining to avoid ping-pong),
     *   and observed speed (lower EWMA latency).
     * - With no runtime telemetry yet, falls back cleanly to the install's catalog order (no hardcoded hero).
     */
    fun rankAutoModels(
        models: List<ModelDescriptor>,
        quotaTracker: QuotaTracker? = null,
        unavailableModels: Set<String> = emptySet(),
        keyFingerprint: String? = null
    ): List<ModelDescriptor> {
        if (models.isEmpty()) return emptyList()
        val normalizedUnavailable = if (unavailableModels.isEmpty()) {
            emptySet()
        } else {
            unavailableModels.map { normalizeModelId(it) }.filter { it.isNotEmpty() }.toSet()
        }

        val deduped = mutableListOf<IndexedValue<ModelDescriptor>>()
        val seen = HashSet<String>()
        for ((idx, desc) in models.withIndex()) {
            val normId = normalizeModelId(desc.id)
            if (!isTextGenerationModel(normId, desc.provider)) continue
            if (normId in normalizedUnavailable) continue
            if (seen.add(normId)) {
                val cleanDesc = if (desc.id == normId) desc else desc.copy(id = normId)
                deduped.add(IndexedValue(idx, cleanDesc))
            }
        }
        if (deduped.isEmpty()) return emptyList()

        data class RankedEntry(
            val catalogIndex: Int,
            val descriptor: ModelDescriptor,
            val tier: Int,
            val score: Double
        )

        val scored = deduped.map { (catalogIdx, desc) ->
            val quota = quotaTracker?.getModelQuota(desc.id)
            val health = quotaTracker?.getModelHealth(desc.id, keyFingerprint)
            val isExhausted = quota?.isExhausted == true
            val totalSuccesses = health?.totalSuccesses ?: 0
            val totalFailures = health?.totalFailures ?: 0
            val consecutiveFailures = health?.consecutiveFailures ?: 0
            val effectiveDailyLimit = desc.dailyFreeLimit ?: quota?.dailyLimit
            val isZeroQuotaUnproven = effectiveDailyLimit == 0 && totalSuccesses == 0

            val tier = when {
                isExhausted || isZeroQuotaUnproven -> 3
                consecutiveFailures >= 3 -> 2
                consecutiveFailures > 0 -> 1
                else -> 0
            }

            // Smoothed reliability: neutral prior 0.80 when untested; proven reliable > untested > flaky
            val reliabilityScore = (totalSuccesses + 2.0) / (totalSuccesses + totalFailures + 2.5)

            // Quota score: full 1.0 when unknown or >= 20% remaining (prevents single-request ping-pong);
            // scales smoothly toward 0.0 when running low (< 20% remaining).
            val quotaScore = when {
                isExhausted -> 0.0
                effectiveDailyLimit == null -> 1.0
                effectiveDailyLimit <= 0 -> 0.0
                else -> {
                    val used = quota?.todayCount ?: 0
                    val remainingRatio = (effectiveDailyLimit - used).coerceAtLeast(0).toDouble() /
                        effectiveDailyLimit.toDouble()
                    if (remainingRatio >= 0.20) 1.0 else (remainingRatio / 0.20)
                }
            }

            // Speed score: neutral 0.50 when no latency measured; faster EWMA latency scores higher.
            val ewmaMs = health?.ewmaLatencyMs ?: 0.0
            val speedScore = if (ewmaMs <= 0.0) {
                0.50
            } else {
                1.0 / (1.0 + ewmaMs / 2000.0)
            }

            val compositeScore = (0.55 * reliabilityScore) + (0.25 * quotaScore) + (0.20 * speedScore)
            RankedEntry(
                catalogIndex = catalogIdx,
                descriptor = desc,
                tier = tier,
                score = compositeScore
            )
        }

        return scored
            .sortedWith(
                compareBy<RankedEntry> { it.tier }
                    .thenByDescending { it.score }
                    .thenBy { it.catalogIndex }
            )
            .map { it.descriptor }
    }

    /**
     * Compute deterministic model fallback order for [provider] and [speedMode].
     *
     * On [SpeedMode.FAST] for Gemini, effective order is 3.x-first:
     * `gemini-3.5-flash-lite` -> other Lite -> Flash (`gemini-3.5-flash` -> `gemini-3.8-flash` -> other Flash)
     * -> Gemma (`gemma-3-27b-it` -> `gemma-3-12b-it`), never ranking limit-0 Pro models into FAST fallback.
     */
    fun fallbackOrderFor(
        provider: Provider,
        speedMode: SpeedMode,
        availableModels: List<ModelDescriptor> = builtInModels(provider)
    ): List<ModelDescriptor> {
        val pool = availableModels.ifEmpty { builtInModels(provider) }

        val classPriority: List<ModelClass> = when (speedMode) {
            SpeedMode.FAST -> listOf(ModelClass.LITE, ModelClass.FLASH, ModelClass.GEMMA, ModelClass.PRO)
            SpeedMode.BALANCED -> listOf(ModelClass.FLASH, ModelClass.LITE, ModelClass.GEMMA, ModelClass.PRO)
            SpeedMode.QUALITY -> listOf(ModelClass.PRO, ModelClass.FLASH, ModelClass.LITE, ModelClass.GEMMA)
        }

        val ordered = mutableListOf<ModelDescriptor>()
        val addedIds = HashSet<String>()

        // In FAST mode on Gemini, prefer DEFAULT_GEMINI_MODEL first whenever present
        if (provider == Provider.GEMINI && speedMode == SpeedMode.FAST) {
            pool.find { it.id == DEFAULT_GEMINI_MODEL }?.let {
                ordered.add(it)
                addedIds.add(it.id)
            }
        }

        for (targetClass in classPriority) {
            // Within FAST mode, keep Pro out of routine daily-quota/unavailable fallback chain
            if (speedMode == SpeedMode.FAST && targetClass == ModelClass.PRO) continue

            val classModels = pool
                .filter { it.modelClass == targetClass && it.id !in addedIds }
                .sortedWith(modelPreferenceComparator(provider))
            for (model in classModels) {
                ordered.add(model)
                addedIds.add(model.id)
            }
        }

        // If pool only contained Pro models on FAST mode, never rank limit-0 Pro models into FAST fallback
        if (ordered.isEmpty()) {
            val eligibleFallback = if (speedMode == SpeedMode.FAST) {
                pool.filterNot { it.modelClass == ModelClass.PRO && it.dailyFreeLimit == 0 }
            } else {
                pool
            }
            ordered.addAll(eligibleFallback.sortedWith(modelPreferenceComparator(provider)))
        }

        return ordered
    }

    fun defaultModelFor(
        provider: Provider,
        speedMode: SpeedMode,
        availableModels: List<ModelDescriptor> = builtInModels(provider)
    ): ModelDescriptor {
        return fallbackOrderFor(provider, speedMode, availableModels).firstOrNull()
            ?: builtInModels(provider).first()
    }

    /**
     * Sort models within the same class so built-in 3.x-first models rank first, followed by
     * newer stable versions and non-preview/non-exp models ahead of older or experimental variants.
     */
    private fun modelPreferenceComparator(provider: Provider): Comparator<ModelDescriptor> {
        val builtInOrder = builtInModels(provider).mapIndexed { idx, d -> d.id to idx }.toMap()
        return Comparator { a, b ->
            val aBuiltIn = builtInOrder[a.id]
            val bBuiltIn = builtInOrder[b.id]
            if (aBuiltIn != null && bBuiltIn != null) return@Comparator aBuiltIn.compareTo(bBuiltIn)
            if (aBuiltIn != null) return@Comparator -1
            if (bBuiltIn != null) return@Comparator 1

            val aVersion = extractVersionScore(a.id)
            val bVersion = extractVersionScore(b.id)
            if (aVersion != bVersion) return@Comparator bVersion.compareTo(aVersion)

            val aPreview = isPreviewOrExp(a.id)
            val bPreview = isPreviewOrExp(b.id)
            if (aPreview != bPreview) return@Comparator if (aPreview) 1 else -1

            a.id.compareTo(b.id)
        }
    }

    private fun extractVersionScore(modelId: String): Int {
        val dotMatch = Regex("(\\d+)\\.(\\d+)").find(modelId)
        if (dotMatch != null) {
            val major = dotMatch.groupValues[1].toIntOrNull() ?: 0
            val minor = dotMatch.groupValues[2].toIntOrNull() ?: 0
            return major * 100 + minor
        }
        val singleMatch = Regex("(?:gemini|gemma)-(\\d+)", RegexOption.IGNORE_CASE).find(modelId)
        if (singleMatch != null) {
            val major = singleMatch.groupValues[1].toIntOrNull() ?: 0
            return major * 100
        }
        return 0
    }

    private fun isPreviewOrExp(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return "preview" in lower || "exp" in lower || "experimental" in lower
    }
}
