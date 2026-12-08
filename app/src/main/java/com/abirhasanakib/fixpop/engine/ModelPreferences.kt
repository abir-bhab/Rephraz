// app/src/main/java/com/abirhasanakib/fixpop/engine/ModelPreferences.kt
package com.abirhasanakib.fixpop.engine

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A single concrete model execution candidate in a routing plan.
 */
data class ModelCandidate(
    val modelId: String,
    val thinkingOff: Boolean,
    val isCommandOverride: Boolean = false,
    val family: ModelFamily = ModelCatalog.modelFamily(modelId, Provider.GEMINI),
    val speedMode: SpeedMode = SpeedMode.FAST,
    val pinned: Boolean = false
)

/**
 * Resolved candidate list for executing a request on a given [provider].
 */
data class ModelResolutionPlan(
    val provider: Provider,
    val primaryModelId: String,
    val isPinned: Boolean,
    val candidates: List<ModelCandidate>
)

/**
 * Persisted model preferences, speed mode, trigger prefix, fetched provider model lists
 * (with offline built-in fallback), and Rule A per-command overrides.
 *
 * Precedence order:
 * 1. Per-command override (Rule A) — tried first for that single command, with Auto fallback behind it.
 * 2. Manual pinned model — tried first (with active [SpeedMode] thinking control), with ranked Auto
 *    fallback candidates behind it so a dead pin never hard-blocks the app (Item 3).
 * 3. Auto mode — adaptively ranked from the install's catalog by reliability, speed, and remaining
 *    quota (Item 9), applying active [SpeedMode] thinking control without switching model class (Items 1 & 2).
 */
class ModelPreferences private constructor(
    private val prefs: SharedPreferences?,
    initialSpeedMode: SpeedMode = SpeedMode.FAST,
    initialPinnedModels: Map<Provider, String> = emptyMap(),
    initialFetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
    initialCommandOverrides: Map<String, CommandModelOverride> = emptyMap(),
    initialTriggerPrefix: String = DEFAULT_TRIGGER_PREFIX
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    companion object {
        private const val TAG = "ModelPreferences"
        internal const val PREFS_NAME = "fixpop_model_prefs"
        private const val KEY_SPEED_MODE = "speed_mode"
        private const val KEY_PINNED_PREFIX = "pinned_model_"
        private const val KEY_FETCHED_PREFIX = "fetched_models_"
        internal const val KEY_TRIGGER_PREFIX = "trigger_prefix"

        const val DEFAULT_TRIGGER_PREFIX = "?"

        fun createForTesting(
            speedMode: SpeedMode = SpeedMode.FAST,
            pinnedModels: Map<Provider, String> = emptyMap(),
            fetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
            commandOverrides: Map<String, CommandModelOverride> = emptyMap(),
            triggerPrefix: String = DEFAULT_TRIGGER_PREFIX
        ): ModelPreferences = ModelPreferences(
            prefs = null,
            initialSpeedMode = speedMode,
            initialPinnedModels = pinnedModels,
            initialFetchedModels = fetchedModels,
            initialCommandOverrides = commandOverrides,
            initialTriggerPrefix = triggerPrefix
        )

        internal fun createWithPrefsForTesting(prefs: SharedPreferences): ModelPreferences =
            ModelPreferences(prefs = prefs)

        /**
         * Validate and sanitize a user-chosen trigger symbol prefix (Item 10).
         * Accepts a 1–2 character non-whitespace, non-alphanumeric symbol (e.g. `?`, `!`, `/`, `@`, `::`).
         * Rejects blank, whitespace, letters, digits, `"null"`, or strings longer than 2 characters.
         */
        fun sanitizeTriggerPrefix(raw: String?): String? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.isEmpty() || trimmed.length > 2) return null
            if (trimmed.equals("null", ignoreCase = true)) return null
            if (trimmed.any { it.isWhitespace() || it.isLetterOrDigit() }) return null
            return trimmed
        }

        private fun normalizeTrigger(trigger: String): String {
            val clean = trigger.trim().lowercase().dropWhile { !it.isLetterOrDigit() }
            return if (clean.isEmpty()) "" else "?$clean"
        }

        /**
         * Only [ModelFamily.GEMINI_2_5] supports disabling thinking via `thinkingBudget = 0`.
         * Modern [ModelFamily.GEMINI_3] uses `thinkingLevel` via [ModelCandidate.speedMode], and
         * [ModelFamily.GEMINI_LEGACY], [ModelFamily.GEMMA], and non-Gemini models never send `thinkingBudget`.
         */
        private fun effectiveThinkingOff(requestedThinkingOff: Boolean, family: ModelFamily): Boolean =
            requestedThinkingOff && family == ModelFamily.GEMINI_2_5

        private fun logDiscard(detail: String) {
            runCatching { Log.w(TAG, "PREFS_DISCARD: $detail") }
            ServiceDiagnostics.log("PREFS_DISCARD", detail)
        }
    }

    private val lock = Any()

    @Volatile
    private var cachedSpeedMode: SpeedMode = initialSpeedMode
    @Volatile
    private var cachedTriggerPrefix: String = sanitizeTriggerPrefix(initialTriggerPrefix) ?: DEFAULT_TRIGGER_PREFIX

    private val pinnedModels = mutableMapOf<Provider, String>()
    private val fetchedModels = mutableMapOf<Provider, List<ModelDescriptor>>()
    private val commandOverrides = mutableMapOf<String, CommandModelOverride>()

    private val _speedModeFlow = MutableStateFlow(initialSpeedMode)
    val speedModeFlow: StateFlow<SpeedMode> = _speedModeFlow.asStateFlow()

    private val _triggerPrefixFlow = MutableStateFlow(cachedTriggerPrefix)
    val triggerPrefixFlow: StateFlow<String> = _triggerPrefixFlow.asStateFlow()

    private val _pinnedModelsFlow = MutableStateFlow<Map<Provider, String?>>(emptyMap())
    val pinnedModelsFlow: StateFlow<Map<Provider, String?>> = _pinnedModelsFlow.asStateFlow()

    private val _availableModelsFlow = MutableStateFlow<Map<Provider, List<ModelDescriptor>>>(emptyMap())
    val availableModelsFlow: StateFlow<Map<Provider, List<ModelDescriptor>>> = _availableModelsFlow.asStateFlow()

    init {
        synchronized(lock) {
            if (prefs != null) {
                cachedSpeedMode = readSpeedModeLocked(prefs)
                cachedTriggerPrefix = readTriggerPrefixLocked(prefs)

                for (provider in Provider.entries) {
                    readPinnedModelLocked(prefs, provider)?.let { validPin ->
                        pinnedModels[provider] = validPin
                    }
                    val fetched = readFetchedModelsLocked(provider)
                    if (fetched.isNotEmpty()) {
                        fetchedModels[provider] = fetched
                    }
                }
            } else {
                cachedSpeedMode = initialSpeedMode
                cachedTriggerPrefix = sanitizeTriggerPrefix(initialTriggerPrefix) ?: DEFAULT_TRIGGER_PREFIX
                initialPinnedModels.forEach { (p, m) ->
                    val normalized = ModelCatalog.normalizeModelId(m)
                    if (ModelCatalog.isTextGenerationModel(normalized, p)) {
                        pinnedModels[p] = normalized
                    }
                }
                initialFetchedModels.forEach { (p, list) ->
                    val cleaned = sanitizeModelList(p, list)
                    if (cleaned.isNotEmpty()) fetchedModels[p] = cleaned
                }
            }

            initialCommandOverrides.forEach { (trigger, override) ->
                val norm = normalizeTrigger(trigger)
                if (norm.isNotEmpty()) commandOverrides[norm] = override
            }

            publishLocked()
        }
    }

    fun getSpeedMode(): SpeedMode = cachedSpeedMode

    fun setSpeedMode(mode: SpeedMode, clearManualPinForProvider: Provider? = null) {
        synchronized(lock) {
            cachedSpeedMode = mode
            runCatching { prefs?.edit()?.putString(KEY_SPEED_MODE, mode.name)?.apply() }
            if (clearManualPinForProvider != null) {
                pinnedModels.remove(clearManualPinForProvider)
                runCatching {
                    prefs?.edit()?.remove(KEY_PINNED_PREFIX + clearManualPinForProvider.name)?.apply()
                }
            }
            publishLocked()
        }
    }

    /**
     * Get the user's active trigger symbol prefix (Item 10, default `"?"`).
     */
    fun getTriggerPrefix(): String = cachedTriggerPrefix

    /**
     * Validate, persist, and publish the user's trigger symbol prefix (Item 10).
     * Rejects blank/letters/digits/whitespace, falling back to [DEFAULT_TRIGGER_PREFIX].
     * Returns the effective sanitized prefix.
     */
    fun setTriggerPrefix(prefix: String): String {
        val sanitized = sanitizeTriggerPrefix(prefix) ?: DEFAULT_TRIGGER_PREFIX
        synchronized(lock) {
            cachedTriggerPrefix = sanitized
            runCatching { prefs?.edit()?.putString(KEY_TRIGGER_PREFIX, sanitized)?.apply() }
            publishLocked()
        }
        return sanitized
    }

    /**
     * Get the user's manually pinned model for [provider], or null when in Auto mode.
     */
    fun getPinnedModel(provider: Provider): String? = synchronized(lock) {
        pinnedModels[provider]
    }

    /**
     * Pin a specific text-generation model for [provider], or pass null to return to Auto mode.
     * Non-text or blank model IDs are rejected and logged via `PREFS_DISCARD`.
     */
    fun setPinnedModel(provider: Provider, modelId: String?) {
        synchronized(lock) {
            if (modelId == null) {
                pinnedModels.remove(provider)
                runCatching { prefs?.edit()?.remove(KEY_PINNED_PREFIX + provider.name)?.apply() }
                publishLocked()
                return
            }
            val normalized = ModelCatalog.normalizeModelId(modelId)
            if (!ModelCatalog.isTextGenerationModel(normalized, provider)) {
                logDiscard("rejected_pin provider=${provider.name} raw=$modelId")
                pinnedModels.remove(provider)
                runCatching { prefs?.edit()?.remove(KEY_PINNED_PREFIX + provider.name)?.apply() }
                publishLocked()
                return
            }
            pinnedModels[provider] = normalized
            runCatching { prefs?.edit()?.putString(KEY_PINNED_PREFIX + provider.name, normalized)?.apply() }
            publishLocked()
        }
    }

    /**
     * Persist models fetched from the provider's API, dropping any non-text model and any model
     * marked unavailable in [dropUnavailable] for the active key. If the resulting list is empty,
     * keeps existing/built-in fallback.
     */
    fun updateFetchedModels(
        provider: Provider,
        models: List<ModelDescriptor>,
        dropUnavailable: Set<String> = emptySet()
    ) {
        if (models.isEmpty()) return
        val normalizedUnavailable = if (dropUnavailable.isEmpty()) {
            emptySet()
        } else {
            dropUnavailable.map { ModelCatalog.normalizeModelId(it) }.filter { it.isNotEmpty() }.toSet()
        }
        val cleaned = sanitizeModelList(provider, models)
        val filtered = if (normalizedUnavailable.isEmpty()) {
            cleaned
        } else {
            cleaned.filterNot { ModelCatalog.normalizeModelId(it.id) in normalizedUnavailable }
        }
        if (filtered.isEmpty()) return
        synchronized(lock) {
            fetchedModels[provider] = filtered
            saveFetchedModelsLocked(provider, filtered)
            publishLocked()
        }
    }

    /**
     * Return available text-generation models for [provider]: fetched list if available,
     * else built-in offline fallback.
     */
    fun getAvailableModels(provider: Provider): List<ModelDescriptor> = synchronized(lock) {
        getAvailableModelsLocked(provider)
    }

    /**
     * Return the top model Auto mode will genuinely use right now for [provider] (Item 9).
     * NEVER returns [pinnedModels] by shortcut — always resolves from the install's catalog via
     * adaptive Auto ranking. Always returns a non-blank model ID.
     */
    fun getAutoModel(
        provider: Provider,
        quotaTracker: QuotaTracker? = null,
        unavailableModels: Set<String> = emptySet(),
        keyFingerprint: String? = null
    ): String = synchronized(lock) {
        getAutoModelLocked(provider, quotaTracker, unavailableModels, keyFingerprint)
    }

    /**
     * Effective default model shown in UI/diagnostics for [provider] when no per-command override applies.
     * Guaranteed to always return a non-blank model ID.
     */
    fun getEffectiveModel(
        provider: Provider,
        quotaTracker: QuotaTracker? = null,
        unavailableModels: Set<String> = emptySet(),
        keyFingerprint: String? = null
    ): String = synchronized(lock) {
        pinnedModels[provider]?.takeIf { it.isNotBlank() }
            ?: getAutoModelLocked(provider, quotaTracker, unavailableModels, keyFingerprint)
    }

    /**
     * Configure a Rule A per-command model override (or pass null to remove it).
     */
    fun setCommandOverride(trigger: String, override: CommandModelOverride?) {
        val norm = normalizeTrigger(trigger)
        if (norm.isEmpty()) return
        synchronized(lock) {
            if (override == null) {
                commandOverrides.remove(norm)
            } else {
                commandOverrides[norm] = override
            }
        }
    }

    fun getCommandOverride(trigger: String?): CommandModelOverride? {
        if (trigger.isNullOrBlank()) return null
        val norm = normalizeTrigger(trigger)
        if (norm.isEmpty()) return null
        return synchronized(lock) { commandOverrides[norm] }
    }

    fun getAllCommandOverrides(): Map<String, CommandModelOverride> = synchronized(lock) {
        commandOverrides.toMap()
    }

    /**
     * Build the ordered execution plan for [provider], optional [trigger], per-key [unavailableModels],
     * optional [quotaTracker], and optional [keyFingerprint] for per-key adaptive Auto ranking (Items 1, 2, 3, 9).
     *
     * - Every [ModelCandidate] carries the active [SpeedMode] so thinking control applies equally
     *   whether pinned or Auto (never switching model classes to simulate speed modes).
     * - When a model is pinned (or per-command override is pinned), the pinned candidate is placed
     *   FIRST (`pinned = true`) and the adaptively ranked Auto fallback candidates (`pinned = false`,
     *   deduplicated) are appended behind it so the network layer can fall back instead of hard-blocking.
     */
    fun resolvePlan(
        provider: Provider,
        trigger: String? = null,
        unavailableModels: Set<String> = emptySet(),
        quotaTracker: QuotaTracker? = null,
        keyFingerprint: String? = null
    ): ModelResolutionPlan = synchronized(lock) {
        val speedMode = cachedSpeedMode
        val available = getAvailableModelsLocked(provider)
        val catalogPool = getCatalogModelsLocked(provider)
        val unavailable = if (unavailableModels.isEmpty()) {
            emptySet()
        } else {
            unavailableModels.map { ModelCatalog.normalizeModelId(it) }.filter { it.isNotEmpty() }.toSet()
        }
        val override = trigger?.let {
            val norm = normalizeTrigger(it)
            if (norm.isEmpty()) null else commandOverrides[norm]
        }
        val pinned = pinnedModels[provider]
        val autoRanked = ModelCatalog.rankAutoModels(catalogPool, quotaTracker, unavailable, keyFingerprint)

        fun buildCandidate(
            modelId: String,
            isCommandOverride: Boolean,
            isPinnedCandidate: Boolean,
            requestedThinkingOff: Boolean = speedMode.thinkingOff
        ): ModelCandidate {
            val family = ModelCatalog.modelFamily(modelId, provider)
            return ModelCandidate(
                modelId = modelId,
                thinkingOff = effectiveThinkingOff(requestedThinkingOff, family),
                isCommandOverride = isCommandOverride,
                family = family,
                speedMode = speedMode,
                pinned = isPinnedCandidate
            )
        }

        // 1. Per-command override (Rule A) always wins as primary, with ranked Auto fallbacks behind it
        if (override != null) {
            val eligibleForOverride = if (pinned == null && unavailable.isNotEmpty()) {
                available.filterNot { ModelCatalog.normalizeModelId(it.id) in unavailable }.ifEmpty { available }
            } else {
                available
            }
            val overrideDescriptor = resolveOverrideDescriptor(provider, override, eligibleForOverride)
            val primaryCandidate = buildCandidate(
                modelId = overrideDescriptor.id,
                isCommandOverride = true,
                isPinnedCandidate = (pinned != null),
                requestedThinkingOff = override.thinkingOff
            )
            val fallbackCandidates = autoRanked
                .filterNot { it.id == primaryCandidate.modelId }
                .map { desc ->
                    buildCandidate(
                        modelId = desc.id,
                        isCommandOverride = false,
                        isPinnedCandidate = false
                    )
                }
            val candidates = buildList {
                if (pinned != null || ModelCatalog.normalizeModelId(primaryCandidate.modelId) !in unavailable) {
                    add(primaryCandidate)
                }
                addAll(fallbackCandidates)
            }
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = candidates.firstOrNull()?.modelId ?: primaryCandidate.modelId,
                isPinned = (pinned != null),
                candidates = candidates
            )
        }

        // 2. Manual pin — pinned candidate FIRST (pinned=true, active speedMode), followed by ranked Auto fallbacks (Item 3)
        if (pinned != null) {
            val descriptor = available.find { it.id == pinned }
                ?: ModelCatalog.classifyModel(pinned, provider)
            val pinnedCandidate = buildCandidate(
                modelId = descriptor.id,
                isCommandOverride = false,
                isPinnedCandidate = true
            )
            val fallbackCandidates = autoRanked
                .filterNot { it.id == descriptor.id }
                .map { desc ->
                    buildCandidate(
                        modelId = desc.id,
                        isCommandOverride = false,
                        isPinnedCandidate = false
                    )
                }
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = descriptor.id,
                isPinned = true,
                candidates = listOf(pinnedCandidate) + fallbackCandidates
            )
        }

        // 3. Auto mode — adaptively ranked from the install's catalog, carrying active SpeedMode on every candidate
        val candidates = autoRanked.map { desc ->
            buildCandidate(
                modelId = desc.id,
                isCommandOverride = false,
                isPinnedCandidate = false
            )
        }
        val primaryId = candidates.firstOrNull()?.modelId
            ?: getAutoModelLocked(provider, quotaTracker, unavailable, keyFingerprint)
        ModelResolutionPlan(
            provider = provider,
            primaryModelId = primaryId,
            isPinned = false,
            candidates = candidates
        )
    }

    private fun resolveOverrideDescriptor(
        provider: Provider,
        override: CommandModelOverride,
        available: List<ModelDescriptor>
    ): ModelDescriptor {
        override.explicitModelId?.let { explicitId ->
            val norm = ModelCatalog.normalizeModelId(explicitId)
            return available.find { it.id == norm } ?: ModelCatalog.classifyModel(norm, provider)
        }
        val targetClass = override.targetClass ?: ModelClass.FLASH
        val modeForClass = when (targetClass) {
            ModelClass.LITE -> SpeedMode.FAST
            ModelClass.FLASH -> SpeedMode.BALANCED
            ModelClass.PRO -> SpeedMode.QUALITY
            ModelClass.GEMMA -> SpeedMode.FAST
        }
        return available.firstOrNull { it.modelClass == targetClass }
            ?: ModelCatalog.defaultModelFor(provider, modeForClass, available)
    }

    private fun getCatalogModelsLocked(provider: Provider): List<ModelDescriptor> {
        val fetched = fetchedModels[provider]?.takeIf { it.isNotEmpty() }
        return fetched ?: ModelCatalog.builtInModels(provider)
    }

    private fun getAvailableModelsLocked(provider: Provider): List<ModelDescriptor> {
        val base = getCatalogModelsLocked(provider)
        val pinned = pinnedModels[provider]
        return if (pinned != null && base.none { it.id == pinned }) {
            listOf(ModelCatalog.classifyModel(pinned, provider)) + base
        } else {
            base
        }
    }

    private fun getAutoModelLocked(
        provider: Provider,
        quotaTracker: QuotaTracker?,
        unavailableModels: Set<String>,
        keyFingerprint: String? = null
    ): String {
        val catalog = getCatalogModelsLocked(provider)
        val ranked = ModelCatalog.rankAutoModels(catalog, quotaTracker, unavailableModels, keyFingerprint)
        return ranked.firstOrNull()?.id?.takeIf { it.isNotBlank() }
            ?: catalog.firstOrNull { ModelCatalog.isTextGenerationModel(it.id, provider) }?.id?.takeIf { it.isNotBlank() }
            ?: ModelCatalog.builtInModels(provider).first().id
    }

    private fun sanitizeModelList(provider: Provider, models: List<ModelDescriptor>): List<ModelDescriptor> {
        val seen = HashSet<String>()
        val result = ArrayList<ModelDescriptor>(models.size)
        for (m in models) {
            val normId = ModelCatalog.normalizeModelId(m.id)
            if (!ModelCatalog.isTextGenerationModel(normId, provider)) continue
            if (seen.add(normId)) {
                val cleanDisplay = m.displayName.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) } ?: normId
                result.add(
                    m.copy(
                        id = normId,
                        provider = provider,
                        displayName = cleanDisplay,
                        supportsThinkingControl = ModelCatalog.supportsThinkingControl(normId, provider),
                        family = ModelCatalog.modelFamily(normId, provider)
                    )
                )
            }
        }
        return result
    }

    private fun publishLocked() {
        _speedModeFlow.value = cachedSpeedMode
        _triggerPrefixFlow.value = cachedTriggerPrefix
        _pinnedModelsFlow.value = Provider.entries.associateWith { pinnedModels[it] }
        _availableModelsFlow.value = Provider.entries.associateWith { getAvailableModelsLocked(it) }
    }

    private fun readSpeedModeLocked(localPrefs: SharedPreferences): SpeedMode {
        val raw = runCatching { localPrefs.getString(KEY_SPEED_MODE, null) }
            .onFailure {
                logDiscard("wrong_type key=$KEY_SPEED_MODE err=${it.javaClass.simpleName}")
                runCatching { localPrefs.edit().remove(KEY_SPEED_MODE).apply() }
            }
            .getOrNull() ?: return SpeedMode.FAST
        val match = SpeedMode.entries.find { it.name.equals(raw.trim(), ignoreCase = true) }
        if (match == null) {
            logDiscard("invalid_speed_mode val=$raw")
            return SpeedMode.FAST
        }
        return match
    }

    private fun readTriggerPrefixLocked(localPrefs: SharedPreferences): String {
        val raw = runCatching { localPrefs.getString(KEY_TRIGGER_PREFIX, null) }
            .onFailure {
                logDiscard("wrong_type key=$KEY_TRIGGER_PREFIX err=${it.javaClass.simpleName}")
                runCatching { localPrefs.edit().remove(KEY_TRIGGER_PREFIX).apply() }
            }
            .getOrNull() ?: return DEFAULT_TRIGGER_PREFIX
        val sanitized = sanitizeTriggerPrefix(raw)
        if (sanitized == null) {
            logDiscard("invalid_trigger_prefix val=$raw")
            runCatching { localPrefs.edit().remove(KEY_TRIGGER_PREFIX).apply() }
            return DEFAULT_TRIGGER_PREFIX
        }
        return sanitized
    }

    private fun readPinnedModelLocked(localPrefs: SharedPreferences, provider: Provider): String? {
        val key = KEY_PINNED_PREFIX + provider.name
        val raw = runCatching { localPrefs.getString(key, null) }
            .onFailure {
                logDiscard("wrong_type key=$key err=${it.javaClass.simpleName}")
                runCatching { localPrefs.edit().remove(key).apply() }
            }
            .getOrNull() ?: return null

        val normalized = ModelCatalog.normalizeModelId(raw)
        if (!ModelCatalog.isTextGenerationModel(normalized, provider)) {
            logDiscard("invalid_or_nontext_pin key=$key raw=$raw")
            runCatching { localPrefs.edit().remove(key).apply() }
            return null
        }
        return normalized
    }

    private fun saveFetchedModelsLocked(provider: Provider, models: List<ModelDescriptor>) {
        val localPrefs = prefs ?: return
        runCatching {
            val arr = JSONArray()
            for (m in models) {
                arr.put(JSONObject().apply {
                    put("id", m.id)
                    put("displayName", m.displayName)
                    put("modelClass", m.modelClass.name)
                    if (m.dailyFreeLimit != null) put("dailyFreeLimit", m.dailyFreeLimit)
                    put("supportsThinkingControl", m.supportsThinkingControl)
                })
            }
            localPrefs.edit().putString(KEY_FETCHED_PREFIX + provider.name, arr.toString()).apply()
        }.onFailure {
            runCatching { Log.w(TAG, "Failed to save fetched models for ${provider.name}: ${it.javaClass.simpleName}") }
        }
    }

    private fun readFetchedModelsLocked(provider: Provider): List<ModelDescriptor> {
        val key = KEY_FETCHED_PREFIX + provider.name
        val raw = runCatching { prefs?.getString(key, null) }
            .onFailure { logDiscard("wrong_type key=$key err=${it.javaClass.simpleName}") }
            .getOrNull() ?: return emptyList()

        val arr = runCatching { JSONArray(raw) }
            .onFailure { logDiscard("malformed_json key=$key err=${it.javaClass.simpleName}") }
            .getOrNull() ?: return emptyList()

        val seen = HashSet<String>()
        val result = ArrayList<ModelDescriptor>()
        for (i in 0 until arr.length()) {
            runCatching {
                val obj = arr.optJSONObject(i)
                if (obj == null) {
                    logDiscard("fetched_non_object provider=${provider.name} idx=$i")
                    return@runCatching
                }
                val rawId = SafeJson.optCleanString(obj, "id")
                if (rawId == null) {
                    logDiscard("fetched_missing_or_null_id provider=${provider.name} idx=$i")
                    return@runCatching
                }
                val id = ModelCatalog.normalizeModelId(rawId)
                if (!ModelCatalog.isTextGenerationModel(id, provider)) {
                    logDiscard("fetched_nontext_model provider=${provider.name} id=$id")
                    return@runCatching
                }
                if (!seen.add(id)) {
                    logDiscard("fetched_duplicate_id provider=${provider.name} id=$id")
                    return@runCatching
                }
                val displayName = SafeJson.optCleanString(obj, "displayName") ?: id
                val modelClass = SafeJson.optCleanString(obj, "modelClass")
                    ?.let { ModelClass.fromName(it) }
                    ?: ModelCatalog.classifyModel(id, provider).modelClass
                val parsedLimit = SafeJson.optNonNegativeIntOrNull(obj, "dailyFreeLimit")
                if (obj.has("dailyFreeLimit") && !obj.isNull("dailyFreeLimit") && parsedLimit == null) {
                    logDiscard("fetched_bad_dailyFreeLimit provider=${provider.name} id=$id raw=${obj.opt("dailyFreeLimit")}")
                }
                val dailyLimit = ModelCatalog.knownDailyLimit(id) ?: parsedLimit
                val supportsThinking = ModelCatalog.supportsThinkingControl(id, provider)
                val family = ModelCatalog.modelFamily(id, provider)
                result.add(
                    ModelDescriptor(
                        id = id,
                        provider = provider,
                        displayName = displayName,
                        modelClass = modelClass,
                        dailyFreeLimit = dailyLimit,
                        supportsThinkingControl = supportsThinking,
                        family = family
                    )
                )
            }.onFailure {
                logDiscard("fetched_entry_error provider=${provider.name} idx=$i err=${it.javaClass.simpleName}")
            }
        }
        return result
    }
}
