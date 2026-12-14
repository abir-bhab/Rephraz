// app/src/main/java/com/abirhasanakib/rephraz/engine/ModelPreferences.kt
package com.abirhasanakib.rephraz.engine

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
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
 * Resolved single-model execution plan for a command on a given [provider].
 *
 * Manual selection only: [candidates] always contains exactly ONE model — either the
 * per-command pin (`isPinned = true`) or the active provider's selected model / starter default
 * (`isPinned = false`). No fallback candidates are ever appended.
 */
data class ModelResolutionPlan(
    val provider: Provider,
    val primaryModelId: String,
    val isPinned: Boolean,
    val candidates: List<ModelCandidate>
)

/**
 * Persisted model preferences, speed mode, trigger prefix, fetched provider model lists
 * (with offline built-in fallback), and per-command model pins.
 *
 * Precedence order (manual selection only — no Auto ranking, no fallback chains):
 * 1. Per-command pin (`commandOverrides`) — runs ONLY that pinned model (`pinned = true`).
 * 2. Active provider's manually selected model — runs ONLY that selected model (`pinned = false`).
 * 3. Active provider's starter default — `gemini-3.5-flash-lite` (Gemini), `allam-2-7b` (Groq),
 *    `gpt-4.1-mini` (hosted OpenAI), or local Ollama's own model list (no shipped cloud default).
 */
class ModelPreferences private constructor(
    private val prefs: SharedPreferences?,
    initialSpeedMode: SpeedMode = SpeedMode.FAST,
    initialPinnedModels: Map<Provider, String> = emptyMap(),
    initialFetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
    initialCommandOverrides: Map<String, CommandModelOverride> = emptyMap(),
    initialTriggerPrefix: String = DEFAULT_TRIGGER_PREFIX,
    initialShowFixingIndicator: Boolean = DEFAULT_SHOW_FIXING_INDICATOR,
    private val openAiBaseUrlProvider: () -> String? = { null }
) {
    constructor(
        context: Context,
        openAiBaseUrlProvider: () -> String? = { null }
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        openAiBaseUrlProvider = openAiBaseUrlProvider
    )

    private sealed class StoredPinResult {
        data class Explicit(val modelId: String) : StoredPinResult()
        data object LegacyAuto : StoredPinResult()
        data object CorruptOrNonText : StoredPinResult()
    }

    companion object {
        private const val TAG = "ModelPreferences"
        internal const val PREFS_NAME = "rephraz_model_prefs"
        private const val KEY_SPEED_MODE = "speed_mode"
        private const val KEY_PINNED_PREFIX = "pinned_model_"
        private const val KEY_FETCHED_PREFIX = "fetched_models_"
        internal const val KEY_TRIGGER_PREFIX = "trigger_prefix"
        internal const val KEY_SHOW_FIXING_INDICATOR = "show_fixing_indicator"
        internal const val KEY_MANUAL_MIGRATION_DONE = "manual_model_selection_migrated_v1"

        const val DEFAULT_TRIGGER_PREFIX = "?"
        const val DEFAULT_SHOW_FIXING_INDICATOR = true

        fun createForTesting(
            speedMode: SpeedMode = SpeedMode.FAST,
            pinnedModels: Map<Provider, String> = emptyMap(),
            fetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
            commandOverrides: Map<String, CommandModelOverride> = emptyMap(),
            triggerPrefix: String = DEFAULT_TRIGGER_PREFIX,
            showFixingIndicator: Boolean = DEFAULT_SHOW_FIXING_INDICATOR,
            openAiBaseUrl: String? = null
        ): ModelPreferences = ModelPreferences(
            prefs = null,
            initialSpeedMode = speedMode,
            initialPinnedModels = pinnedModels,
            initialFetchedModels = fetchedModels,
            initialCommandOverrides = commandOverrides,
            initialTriggerPrefix = triggerPrefix,
            initialShowFixingIndicator = showFixingIndicator,
            openAiBaseUrlProvider = { openAiBaseUrl }
        )

        internal fun createWithPrefsForTesting(
            prefs: SharedPreferences,
            openAiBaseUrl: String? = null
        ): ModelPreferences = ModelPreferences(
            prefs = prefs,
            openAiBaseUrlProvider = { openAiBaseUrl }
        )

        /**
         * Validate and sanitize a user-chosen trigger symbol prefix.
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
    @Volatile
    private var cachedShowFixingIndicator: Boolean = initialShowFixingIndicator

    private val pinnedModels = mutableMapOf<Provider, String>()
    private val fetchedModels = mutableMapOf<Provider, List<ModelDescriptor>>()
    private val commandOverrides = mutableMapOf<String, CommandModelOverride>()

    private val _speedModeFlow = MutableStateFlow(initialSpeedMode)
    val speedModeFlow: StateFlow<SpeedMode> = _speedModeFlow.asStateFlow()

    private val _triggerPrefixFlow = MutableStateFlow(cachedTriggerPrefix)
    val triggerPrefixFlow: StateFlow<String> = _triggerPrefixFlow.asStateFlow()

    private val _showFixingIndicatorFlow = MutableStateFlow(cachedShowFixingIndicator)
    val showFixingIndicatorFlow: StateFlow<Boolean> = _showFixingIndicatorFlow.asStateFlow()

    private val _pinnedModelsFlow = MutableStateFlow<Map<Provider, String?>>(emptyMap())
    val pinnedModelsFlow: StateFlow<Map<Provider, String?>> = _pinnedModelsFlow.asStateFlow()

    private val _availableModelsFlow = MutableStateFlow<Map<Provider, List<ModelDescriptor>>>(emptyMap())
    val availableModelsFlow: StateFlow<Map<Provider, List<ModelDescriptor>>> = _availableModelsFlow.asStateFlow()

    init {
        synchronized(lock) {
            val localPrefs = prefs
            if (localPrefs != null) {
                cachedSpeedMode = readSpeedModeLocked(localPrefs)
                cachedTriggerPrefix = readTriggerPrefixLocked(localPrefs)
                cachedShowFixingIndicator = readShowFixingIndicatorLocked(localPrefs)

                val alreadyMigrated = runCatching {
                    localPrefs.getBoolean(KEY_MANUAL_MIGRATION_DONE, false)
                }.getOrDefault(false)
                val openAiBaseUrl = runCatching { openAiBaseUrlProvider() }.getOrNull()

                for (provider in Provider.entries) {
                    val fetched = readFetchedModelsLocked(provider)
                    if (fetched.isNotEmpty()) {
                        fetchedModels[provider] = fetched
                    }
                    when (val stored = readPinnedModelLocked(localPrefs, provider)) {
                        is StoredPinResult.Explicit -> {
                            pinnedModels[provider] = stored.modelId
                        }
                        is StoredPinResult.LegacyAuto -> {
                            val hadExplicitAutoLiteral = runCatching {
                                localPrefs.getString(KEY_PINNED_PREFIX + provider.name, null)
                                    ?.trim()
                                    ?.equals("auto", ignoreCase = true) == true
                            }.getOrDefault(false)

                            if (!alreadyMigrated || hadExplicitAutoLiteral) {
                                val starter = ModelCatalog.starterDefaultFor(provider, openAiBaseUrl)
                                if (starter != null) {
                                    pinnedModels[provider] = starter
                                    runCatching {
                                        localPrefs.edit().putString(KEY_PINNED_PREFIX + provider.name, starter).apply()
                                    }
                                } else if (hadExplicitAutoLiteral) {
                                    // Local Ollama has no shipped cloud default; clear legacy "Auto" literal
                                    runCatching {
                                        localPrefs.edit().remove(KEY_PINNED_PREFIX + provider.name).apply()
                                    }
                                }
                            }
                        }
                        is StoredPinResult.CorruptOrNonText -> {
                            // Bad/non-text value was already removed and logged by readPinnedModelLocked.
                        }
                    }
                }

                if (!alreadyMigrated) {
                    runCatching {
                        localPrefs.edit().putBoolean(KEY_MANUAL_MIGRATION_DONE, true).apply()
                    }
                }
            } else {
                cachedSpeedMode = initialSpeedMode
                cachedTriggerPrefix = sanitizeTriggerPrefix(initialTriggerPrefix) ?: DEFAULT_TRIGGER_PREFIX
                cachedShowFixingIndicator = initialShowFixingIndicator
                initialPinnedModels.forEach { (p, m) ->
                    val normalized = ModelCatalog.normalizeModelId(m)
                    if (!normalized.equals("auto", ignoreCase = true) &&
                        ModelCatalog.isTextGenerationModel(normalized, p)
                    ) {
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

    fun setSpeedMode(mode: SpeedMode) {
        synchronized(lock) {
            cachedSpeedMode = mode
            runCatching { prefs?.edit()?.putString(KEY_SPEED_MODE, mode.name)?.apply() }
            publishLocked()
        }
    }

    /**
     * Get the user's active trigger symbol prefix (default `"?"`).
     */
    fun getTriggerPrefix(): String = cachedTriggerPrefix

    /**
     * Validate, persist, and publish the user's trigger symbol prefix.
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
     * Whether the small accessibility progress spinner appears beside the active text field
     * while an AI replacement is running (Item 1, default true).
     */
    fun isShowFixingIndicatorEnabled(): Boolean = cachedShowFixingIndicator

    /**
     * Persist and publish the user's "Show fixing indicator" toggle (Item 1).
     */
    fun setShowFixingIndicatorEnabled(enabled: Boolean) {
        synchronized(lock) {
            cachedShowFixingIndicator = enabled
            runCatching { prefs?.edit()?.putBoolean(KEY_SHOW_FIXING_INDICATOR, enabled)?.apply() }
            publishLocked()
        }
    }

    /**
     * Get the explicitly persisted model selection for [provider], or null if none is stored yet.
     */
    fun getPinnedModel(provider: Provider): String? = synchronized(lock) {
        pinnedModels[provider]
    }

    /**
     * Persist an explicit text-generation model selection for [provider].
     * Non-text, blank, or `"Auto"` IDs are rejected and logged via `PREFS_DISCARD`.
     */
    fun setSelectedModel(provider: Provider, modelId: String) {
        setPinnedModel(provider, modelId)
    }

    /**
     * Persist a text-generation model selection for [provider], or pass null to clear it back
     * to the provider's starter default. Non-text, blank, or `"Auto"` IDs are rejected and logged.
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
            if (normalized.equals("auto", ignoreCase = true) ||
                !ModelCatalog.isTextGenerationModel(normalized, provider)
            ) {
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
     * else built-in offline catalog.
     */
    fun getAvailableModels(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): List<ModelDescriptor> = synchronized(lock) {
        getAvailableModelsLocked(provider, openAiBaseUrl)
    }

    /**
     * Return the active selected model for [provider]: the user's explicit selection if set,
     * otherwise that provider's starter default (or local Ollama model list).
     * Guaranteed to always return a non-blank model ID.
     */
    fun getSelectedModel(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): String = synchronized(lock) {
        getSelectedModelLocked(provider, openAiBaseUrl)
    }

    /**
     * Effective model shown in UI/diagnostics for [provider] when no per-command pin applies.
     * Always resolves deterministically from explicit user selection -> starter default.
     * Quota/health history never influences which model is returned.
     */
    fun getEffectiveModel(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): String = synchronized(lock) {
        getSelectedModelLocked(provider, openAiBaseUrl)
    }

    /**
     * Configure a per-command model pin (or pass null to remove it).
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
     * Re-key per-command model pins when built-in triggers are renamed in place (e.g., `?answer` -> `?ans`).
     * Never overwrites an existing pin already bound to the target trigger.
     */
    fun rekeyCommandOverrides(renames: Map<String, String>) {
        if (renames.isEmpty()) return
        synchronized(lock) {
            for ((oldRaw, newRaw) in renames) {
                val oldNorm = normalizeTrigger(oldRaw)
                val newNorm = normalizeTrigger(newRaw)
                if (oldNorm.isEmpty() || newNorm.isEmpty() || oldNorm == newNorm) continue
                val existingPin = commandOverrides.remove(oldNorm) ?: continue
                if (!commandOverrides.containsKey(newNorm)) {
                    commandOverrides[newNorm] = existingPin
                }
            }
        }
    }

    /**
     * Build the single-model execution plan for [provider] and optional [trigger].
     *
     * Manual selection contract:
     * - Returns EXACTLY ONE [ModelCandidate]. No fallback candidates are ever appended.
     * - If a per-command pin exists for [trigger], runs ONLY that pinned model (`pinned = true`).
     * - Otherwise runs ONLY the user's selected model for [provider], or that provider's starter
     *   default (`pinned = false`).
     * - Active [SpeedMode] thinking control applies on the chosen model.
     */
    fun resolvePlan(
        provider: Provider,
        trigger: String? = null,
        openAiBaseUrl: String? = null
    ): ModelResolutionPlan = synchronized(lock) {
        val speedMode = cachedSpeedMode
        val effectiveBaseUrl = openAiBaseUrl ?: runCatching { openAiBaseUrlProvider() }.getOrNull()
        val available = getAvailableModelsLocked(provider, effectiveBaseUrl)
        val override = trigger?.let {
            val norm = normalizeTrigger(it)
            if (norm.isEmpty()) null else commandOverrides[norm]
        }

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

        // 1. Per-command pin always wins — runs ONLY that pinned model (pinned=true)
        if (override != null) {
            val overrideDescriptor = resolveOverrideDescriptor(provider, override, available, effectiveBaseUrl)
            val pinnedCandidate = buildCandidate(
                modelId = overrideDescriptor.id,
                isCommandOverride = true,
                isPinnedCandidate = true,
                requestedThinkingOff = override.thinkingOff
            )
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = pinnedCandidate.modelId,
                isPinned = true,
                candidates = listOf(pinnedCandidate)
            )
        }

        // 2. Active provider's selected model (or starter default) — runs ONLY that model (pinned=false)
        val selectedId = getSelectedModelLocked(provider, effectiveBaseUrl)
        val selectedCandidate = buildCandidate(
            modelId = selectedId,
            isCommandOverride = false,
            isPinnedCandidate = false
        )
        ModelResolutionPlan(
            provider = provider,
            primaryModelId = selectedCandidate.modelId,
            isPinned = false,
            candidates = listOf(selectedCandidate)
        )
    }

    private fun resolveOverrideDescriptor(
        provider: Provider,
        override: CommandModelOverride,
        available: List<ModelDescriptor>,
        openAiBaseUrl: String?
    ): ModelDescriptor {
        override.explicitModelId?.let { explicitId ->
            val norm = ModelCatalog.normalizeModelId(explicitId)
            return available.find { it.id == norm } ?: ModelCatalog.classifyModel(norm, provider)
        }
        val targetClass = override.targetClass ?: ModelClass.FLASH
        return available.firstOrNull { it.modelClass == targetClass }
            ?: ModelCatalog.builtInModels(provider, openAiBaseUrl).firstOrNull { it.modelClass == targetClass }
            ?: available.firstOrNull()
            ?: ModelCatalog.builtInModels(provider, openAiBaseUrl).first()
    }

    private fun getCatalogModelsLocked(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): List<ModelDescriptor> {
        val effectiveBaseUrl = openAiBaseUrl ?: runCatching { openAiBaseUrlProvider() }.getOrNull()
        val fetched = fetchedModels[provider]?.takeIf { it.isNotEmpty() }
        return fetched ?: ModelCatalog.builtInModels(provider, effectiveBaseUrl)
    }

    private fun getAvailableModelsLocked(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): List<ModelDescriptor> {
        val base = getCatalogModelsLocked(provider, openAiBaseUrl)
        val pinned = pinnedModels[provider]
        return if (pinned != null && base.none { it.id == pinned }) {
            listOf(ModelCatalog.classifyModel(pinned, provider)) + base
        } else {
            base
        }
    }

    private fun getSelectedModelLocked(
        provider: Provider,
        openAiBaseUrl: String? = null
    ): String {
        val effectiveBaseUrl = openAiBaseUrl ?: runCatching { openAiBaseUrlProvider() }.getOrNull()
        pinnedModels[provider]?.takeIf { it.isNotBlank() }?.let { return it }
        ModelCatalog.starterDefaultFor(provider, effectiveBaseUrl)?.let { return it }
        val catalog = getCatalogModelsLocked(provider, effectiveBaseUrl)
        return catalog.firstOrNull { ModelCatalog.isTextGenerationModel(it.id, provider, it.displayName) }
            ?.id?.takeIf { it.isNotBlank() }
            ?: ModelCatalog.builtInModels(provider, effectiveBaseUrl).first().id
    }

    private fun sanitizeModelList(provider: Provider, models: List<ModelDescriptor>): List<ModelDescriptor> {
        val seen = HashSet<String>()
        val result = ArrayList<ModelDescriptor>(models.size)
        for (m in models) {
            val normId = ModelCatalog.normalizeModelId(m.id)
            val cleanDisplay = m.displayName.trim().takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) } ?: normId
            if (!ModelCatalog.isTextGenerationModel(normId, provider, cleanDisplay)) continue
            if (seen.add(normId)) {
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
        _showFixingIndicatorFlow.value = cachedShowFixingIndicator
        _pinnedModelsFlow.value = Provider.entries.associateWith { pinnedModels[it] }
        _availableModelsFlow.value = Provider.entries.associateWith { getAvailableModelsLocked(it) }
    }

    private fun readShowFixingIndicatorLocked(localPrefs: SharedPreferences): Boolean {
        return runCatching {
            localPrefs.getBoolean(KEY_SHOW_FIXING_INDICATOR, DEFAULT_SHOW_FIXING_INDICATOR)
        }.onFailure {
            logDiscard("wrong_type key=$KEY_SHOW_FIXING_INDICATOR err=${it.javaClass.simpleName}")
            runCatching { localPrefs.edit().remove(KEY_SHOW_FIXING_INDICATOR).apply() }
        }.getOrDefault(DEFAULT_SHOW_FIXING_INDICATOR)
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

    private fun readPinnedModelLocked(localPrefs: SharedPreferences, provider: Provider): StoredPinResult {
        val key = KEY_PINNED_PREFIX + provider.name
        if (!localPrefs.contains(key)) {
            return StoredPinResult.LegacyAuto
        }
        val raw = runCatching { localPrefs.getString(key, null) }
            .onFailure {
                logDiscard("wrong_type key=$key err=${it.javaClass.simpleName}")
                runCatching { localPrefs.edit().remove(key).apply() }
            }
            .getOrElse { return StoredPinResult.CorruptOrNonText }
            ?: return StoredPinResult.LegacyAuto

        val trimmed = raw.trim()
        if (trimmed.equals("auto", ignoreCase = true)) {
            return StoredPinResult.LegacyAuto
        }

        val normalized = ModelCatalog.normalizeModelId(trimmed)
        if (!ModelCatalog.isTextGenerationModel(normalized, provider)) {
            logDiscard("invalid_or_nontext_pin key=$key raw=$raw")
            runCatching { localPrefs.edit().remove(key).apply() }
            return StoredPinResult.CorruptOrNonText
        }
        return StoredPinResult.Explicit(normalized)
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
                val displayName = SafeJson.optCleanString(obj, "displayName") ?: id
                if (!ModelCatalog.isTextGenerationModel(id, provider, displayName)) {
                    logDiscard("fetched_nontext_model provider=${provider.name} id=$id")
                    return@runCatching
                }
                if (!seen.add(id)) {
                    logDiscard("fetched_duplicate_id provider=${provider.name} id=$id")
                    return@runCatching
                }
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
