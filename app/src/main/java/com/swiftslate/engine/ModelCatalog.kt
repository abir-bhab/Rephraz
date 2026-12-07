// app/src/main/java/com/swiftslate/engine/ModelCatalog.kt
package com.swiftslate.engine

import com.swiftslate.data.secure.KeyManager.Provider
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
 * Metadata for an available model, including its fallback class and known free-tier daily limit.
 * [dailyFreeLimit] is null for unknown models (UI shows count only, no total).
 */
data class ModelDescriptor(
    val id: String,
    val provider: Provider,
    val displayName: String,
    val modelClass: ModelClass,
    val dailyFreeLimit: Int?,
    val supportsThinkingControl: Boolean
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
        "gemini-2.5-flash" to 250,
        "gemini-2.0-flash" to 200,
        "gemini-3.5-pro" to 100,
        "gemini-2.5-pro" to 100,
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
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemini-2.5-flash-lite",
            provider = Provider.GEMINI,
            displayName = "Gemini 2.5 Flash-Lite",
            modelClass = ModelClass.LITE,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-2.5-flash-lite"],
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemini-2.0-flash-lite",
            provider = Provider.GEMINI,
            displayName = "Gemini 2.0 Flash-Lite",
            modelClass = ModelClass.LITE,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-2.0-flash-lite"],
            supportsThinkingControl = false
        ),
        ModelDescriptor(
            id = "gemini-3.5-flash",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.5 Flash",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.5-flash"],
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemini-2.5-flash",
            provider = Provider.GEMINI,
            displayName = "Gemini 2.5 Flash",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-2.5-flash"],
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemini-2.0-flash",
            provider = Provider.GEMINI,
            displayName = "Gemini 2.0 Flash",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-2.0-flash"],
            supportsThinkingControl = false
        ),
        ModelDescriptor(
            id = "gemini-3.5-pro",
            provider = Provider.GEMINI,
            displayName = "Gemini 3.5 Pro",
            modelClass = ModelClass.PRO,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-3.5-pro"],
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemini-2.5-pro",
            provider = Provider.GEMINI,
            displayName = "Gemini 2.5 Pro",
            modelClass = ModelClass.PRO,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemini-2.5-pro"],
            supportsThinkingControl = true
        ),
        ModelDescriptor(
            id = "gemma-3-27b-it",
            provider = Provider.GEMINI,
            displayName = "Gemma 3 27B",
            modelClass = ModelClass.GEMMA,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemma-3-27b-it"],
            supportsThinkingControl = false
        ),
        ModelDescriptor(
            id = "gemma-3-12b-it",
            provider = Provider.GEMINI,
            displayName = "Gemma 3 12B",
            modelClass = ModelClass.GEMMA,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["gemma-3-12b-it"],
            supportsThinkingControl = false
        )
    )

    private val BUILT_IN_GROQ: List<ModelDescriptor> = listOf(
        ModelDescriptor(
            id = DEFAULT_GROQ_MODEL,
            provider = Provider.GROQ,
            displayName = "Llama 3.1 8B Instant",
            modelClass = ModelClass.LITE,
            dailyFreeLimit = KNOWN_DAILY_LIMITS[DEFAULT_GROQ_MODEL],
            supportsThinkingControl = false
        ),
        ModelDescriptor(
            id = "llama-3.3-70b-versatile",
            provider = Provider.GROQ,
            displayName = "Llama 3.3 70B Versatile",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = KNOWN_DAILY_LIMITS["llama-3.3-70b-versatile"],
            supportsThinkingControl = false
        )
    )

    private val BUILT_IN_OPENAI: List<ModelDescriptor> = listOf(
        ModelDescriptor(
            id = DEFAULT_OPENAI_MODEL,
            provider = Provider.OPENAI,
            displayName = "Llama 3 (Default)",
            modelClass = ModelClass.FLASH,
            dailyFreeLimit = null,
            supportsThinkingControl = false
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

    fun supportsThinkingControl(modelId: String, provider: Provider): Boolean {
        if (provider != Provider.GEMINI) return false
        val id = normalizeModelId(modelId).lowercase()
        if (id.startsWith("gemma")) return false
        if (id.startsWith("gemini-1.") || id.startsWith("gemini-2.0")) return false
        return id.startsWith("gemini-2.5") || id.startsWith("gemini-3") || id.contains("thinking")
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
            lower.contains("lite") || lower.contains("instant") || lower.contains("8b") || lower.contains("mini") -> ModelClass.LITE
            lower.contains("pro") || lower.contains("ultra") -> ModelClass.PRO
            else -> ModelClass.FLASH
        }
        return ModelDescriptor(
            id = id,
            provider = provider,
            displayName = displayName?.takeIf { it.isNotBlank() } ?: id,
            modelClass = modelClass,
            dailyFreeLimit = knownDailyLimit(id),
            supportsThinkingControl = supportsThinkingControl(id, provider)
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
     * On [SpeedMode.FAST] for Gemini, order strictly follows P5:
     * default Lite (`gemini-3.5-flash-lite`) -> other Lite -> Flash -> Gemma.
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
            // Within FAST mode, keep Pro out of routine daily-quota fallback chain when Lite/Flash/Gemma exist
            // unless nothing else is available; actually P5 says: other Lite -> Flash -> Gemma-class.
            if (speedMode == SpeedMode.FAST && targetClass == ModelClass.PRO) continue

            val classModels = pool
                .filter { it.modelClass == targetClass && it.id !in addedIds }
                .sortedWith(modelPreferenceComparator(provider))
            for (model in classModels) {
                ordered.add(model)
                addedIds.add(model.id)
            }
        }

        // If pool only contained Pro models on FAST mode, include them as last resort
        if (ordered.isEmpty()) {
            ordered.addAll(pool)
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
     * Sort models within the same class so newer stable versions (3.5 > 2.5 > 2.0 > 1.5)
     * and non-preview/non-exp models rank ahead of older or experimental variants.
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
        val match = Regex("(\\d+)\\.(\\d+)").find(modelId) ?: return 0
        val major = match.groupValues[1].toIntOrNull() ?: 0
        val minor = match.groupValues[2].toIntOrNull() ?: 0
        return major * 100 + minor
    }

    private fun isPreviewOrExp(modelId: String): Boolean {
        val lower = modelId.lowercase()
        return "preview" in lower || "exp" in lower || "experimental" in lower
    }
}
