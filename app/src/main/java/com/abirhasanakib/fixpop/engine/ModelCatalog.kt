// app/src/main/java/com/abirhasanakib/fixpop/engine/ModelCatalog.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import org.json.JSONObject

/**
 * Speed/quality tier controlling which model class is used in Auto mode
 * and whether Gemini thinking is disabled for low latency.
 */
enum class SpeedMode(val displayName: String, val subtitle: String) {
    FAST("Fast", "Lite-class, thinking off"),
    BALANCED("Balanced", "Flash-class, thinking off"),
    QUALITY("Quality", "Strongest available");

    val thinkingOff: Boolean
        get() = this == FAST || this == BALANCED

    companion object {
        fun fromName(name: String?): SpeedMode =
            entries.find { it.name.equals(name, ignoreCase = true) } ?: FAST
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
     * Excludes non-text / embedding / media-only models.
     */
    fun parseGoogleModelsResponse(responseBody: String): List<ModelDescriptor> {
        val json = runCatching { JSONObject(responseBody) }.getOrNull() ?: return emptyList()
        val modelsArray = json.optJSONArray("models") ?: return emptyList()
        val excludedSubstrings = listOf(
            "embedding", "aqa", "imagen", "veo", "tts", "audio",
            "speech", "vision", "robotics", "computer-use", "dialog",
            "live", "native-audio", "image-generation"
        )

        val result = mutableListOf<ModelDescriptor>()
        val seen = HashSet<String>()
        for (i in 0 until modelsArray.length()) {
            val obj = modelsArray.optJSONObject(i) ?: continue
            val rawName = obj.optString("name", "").trim()
            if (rawName.isEmpty()) continue
            val id = normalizeModelId(rawName)
            val lower = id.lowercase()

            if (!lower.startsWith("gemini-") && !lower.startsWith("gemma-")) continue
            if (excludedSubstrings.any { it in lower }) continue

            val methods = obj.optJSONArray("supportedGenerationMethods")
            var supportsGenerate = false
            if (methods != null) {
                for (j in 0 until methods.length()) {
                    if (methods.optString(j) == "generateContent") {
                        supportsGenerate = true
                        break
                    }
                }
            }
            if (!supportsGenerate) continue

            if (seen.add(id)) {
                val displayName = obj.optString("displayName", id).ifBlank { id }
                result.add(classifyModel(id, Provider.GEMINI, displayName))
            }
        }
        return result
    }

    /**
     * Parse OpenAI-compatible `GET /models` response (used by Groq and OpenAI/Ollama).
     */
    fun parseOpenAiModelsResponse(responseBody: String, provider: Provider): List<ModelDescriptor> {
        val json = runCatching { JSONObject(responseBody) }.getOrNull() ?: return emptyList()
        val dataArray = json.optJSONArray("data") ?: return emptyList()
        val excluded = listOf("whisper", "tts", "dall-e", "embedding", "moderation", "guard", "audio")
        val result = mutableListOf<ModelDescriptor>()
        val seen = HashSet<String>()
        for (i in 0 until dataArray.length()) {
            val obj = dataArray.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").trim()
            if (id.isEmpty()) continue
            val lower = id.lowercase()
            if (excluded.any { it in lower }) continue
            if (seen.add(id)) {
                result.add(classifyModel(id, provider, id))
            }
        }
        return result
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
