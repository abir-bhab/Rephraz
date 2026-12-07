// app/src/main/java/com/abirhasanakib/fixpop/engine/ModelPreferences.kt
package com.abirhasanakib.fixpop.engine

import android.content.Context
import android.content.SharedPreferences
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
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
    val family: ModelFamily = ModelCatalog.modelFamily(modelId, Provider.GEMINI)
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
 * Persisted model preferences, speed mode, fetched provider model lists (with offline built-in fallback),
 * and Rule A per-command overrides.
 *
 * Precedence order (Rule A + P2 + P5):
 * 1. Per-command override (Rule A) — always wins for that single command.
 * 2. Manual pinned model — respected strictly (no silent fallback on exhaustion or unavailability).
 * 3. Auto mode via [SpeedMode] — Lite (Fast) / Flash (Balanced) / Pro (Quality), with
 *    automatic daily-quota and 404-unavailable fallback (other Lite -> Flash -> Gemma).
 */
class ModelPreferences private constructor(
    private val prefs: SharedPreferences?,
    initialSpeedMode: SpeedMode = SpeedMode.FAST,
    initialPinnedModels: Map<Provider, String> = emptyMap(),
    initialFetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
    initialCommandOverrides: Map<String, CommandModelOverride> = emptyMap()
) {
    constructor(context: Context) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    )

    companion object {
        private const val PREFS_NAME = "fixpop_model_prefs"
        private const val KEY_SPEED_MODE = "speed_mode"
        private const val KEY_PINNED_PREFIX = "pinned_model_"
        private const val KEY_FETCHED_PREFIX = "fetched_models_"

        fun createForTesting(
            speedMode: SpeedMode = SpeedMode.FAST,
            pinnedModels: Map<Provider, String> = emptyMap(),
            fetchedModels: Map<Provider, List<ModelDescriptor>> = emptyMap(),
            commandOverrides: Map<String, CommandModelOverride> = emptyMap()
        ): ModelPreferences = ModelPreferences(
            prefs = null,
            initialSpeedMode = speedMode,
            initialPinnedModels = pinnedModels,
            initialFetchedModels = fetchedModels,
            initialCommandOverrides = commandOverrides
        )

        private fun normalizeTrigger(trigger: String): String {
            val clean = trigger.trim().lowercase().trimStart('?', '/')
            return if (clean.isEmpty()) "" else "?$clean"
        }

        /**
         * Only [ModelFamily.GEMINI_2_5] supports disabling thinking via `thinkingBudget = 0`.
         * Modern [ModelFamily.GEMINI_3], [ModelFamily.GEMINI_LEGACY], [ModelFamily.GEMMA],
         * and non-Gemini models must never send `thinkingBudget`.
         */
        private fun effectiveThinkingOff(requestedThinkingOff: Boolean, family: ModelFamily): Boolean =
            requestedThinkingOff && family == ModelFamily.GEMINI_2_5
    }

    private val lock = Any()

    @Volatile
    private var cachedSpeedMode: SpeedMode = initialSpeedMode
    private val pinnedModels = mutableMapOf<Provider, String>()
    private val fetchedModels = mutableMapOf<Provider, List<ModelDescriptor>>()
    private val commandOverrides = mutableMapOf<String, CommandModelOverride>()

    private val _speedModeFlow = MutableStateFlow(initialSpeedMode)
    val speedModeFlow: StateFlow<SpeedMode> = _speedModeFlow.asStateFlow()

    private val _pinnedModelsFlow = MutableStateFlow<Map<Provider, String?>>(emptyMap())
    val pinnedModelsFlow: StateFlow<Map<Provider, String?>> = _pinnedModelsFlow.asStateFlow()

    private val _availableModelsFlow = MutableStateFlow<Map<Provider, List<ModelDescriptor>>>(emptyMap())
    val availableModelsFlow: StateFlow<Map<Provider, List<ModelDescriptor>>> = _availableModelsFlow.asStateFlow()

    init {
        synchronized(lock) {
            if (prefs != null) {
                cachedSpeedMode = SpeedMode.fromName(prefs.getString(KEY_SPEED_MODE, SpeedMode.FAST.name))
                for (provider in Provider.entries) {
                    val pinned = prefs.getString(KEY_PINNED_PREFIX + provider.name, null)
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    if (pinned != null) {
                        pinnedModels[provider] = ModelCatalog.normalizeModelId(pinned)
                    }
                    val fetched = readFetchedModelsLocked(provider)
                    if (fetched.isNotEmpty()) {
                        fetchedModels[provider] = fetched
                    }
                }
            } else {
                cachedSpeedMode = initialSpeedMode
                initialPinnedModels.forEach { (p, m) ->
                    pinnedModels[p] = ModelCatalog.normalizeModelId(m)
                }
                initialFetchedModels.forEach { (p, list) ->
                    if (list.isNotEmpty()) fetchedModels[p] = list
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
     * Get the user's manually pinned model for [provider], or null when in Auto (SpeedMode) mode.
     */
    fun getPinnedModel(provider: Provider): String? = synchronized(lock) {
        pinnedModels[provider]
    }

    /**
     * Pin a specific model for [provider], or pass null to return to Auto mode.
     */
    fun setPinnedModel(provider: Provider, modelId: String?) {
        synchronized(lock) {
            val normalized = modelId?.trim()?.takeIf { it.isNotEmpty() }?.let { ModelCatalog.normalizeModelId(it) }
            if (normalized == null) {
                pinnedModels.remove(provider)
                runCatching { prefs?.edit()?.remove(KEY_PINNED_PREFIX + provider.name)?.apply() }
            } else {
                pinnedModels[provider] = normalized
                runCatching { prefs?.edit()?.putString(KEY_PINNED_PREFIX + provider.name, normalized)?.apply() }
            }
            publishLocked()
        }
    }

    /**
     * Persist models fetched from the provider's API, dropping any model marked unavailable in
     * [dropUnavailable] for the active key. If the resulting list is empty, keeps existing/built-in fallback.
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
            dropUnavailable.map { ModelCatalog.normalizeModelId(it) }.toSet()
        }
        val filtered = if (normalizedUnavailable.isEmpty()) {
            models
        } else {
            models.filterNot { ModelCatalog.normalizeModelId(it.id) in normalizedUnavailable }
        }
        if (filtered.isEmpty()) return
        synchronized(lock) {
            fetchedModels[provider] = filtered
            saveFetchedModelsLocked(provider, filtered)
            publishLocked()
        }
    }

    /**
     * Return available models for [provider]: fetched list if available, else built-in offline fallback.
     */
    fun getAvailableModels(provider: Provider): List<ModelDescriptor> = synchronized(lock) {
        getAvailableModelsLocked(provider)
    }

    /**
     * Effective default model shown in UI/diagnostics for [provider] when no per-command override applies.
     */
    fun getEffectiveModel(provider: Provider): String = synchronized(lock) {
        pinnedModels[provider]
            ?: ModelCatalog.defaultModelFor(provider, cachedSpeedMode, getAvailableModelsLocked(provider)).id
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
     * Build the ordered execution plan for [provider], optional [trigger], and per-key [unavailableModels].
     *
     * - In Auto mode, any model in [unavailableModels] is excluded from `candidates`.
     * - In Pinned mode, the pinned model is kept as the sole candidate so the client respects
     *   the user's pin and surfaces unavailable / limit-0 errors plainly.
     */
    fun resolvePlan(
        provider: Provider,
        trigger: String? = null,
        unavailableModels: Set<String> = emptySet()
    ): ModelResolutionPlan = synchronized(lock) {
        val speedMode = cachedSpeedMode
        val available = getAvailableModelsLocked(provider)
        val unavailable = if (unavailableModels.isEmpty()) {
            emptySet()
        } else {
            unavailableModels.map { ModelCatalog.normalizeModelId(it) }.toSet()
        }
        val override = trigger?.let {
            val norm = normalizeTrigger(it)
            if (norm.isEmpty()) null else commandOverrides[norm]
        }
        val pinned = pinnedModels[provider]

        // 1. Per-command override (Rule A) always wins over SpeedMode & pin
        if (override != null) {
            val eligibleForOverride = if (pinned == null && unavailable.isNotEmpty()) {
                available.filterNot { ModelCatalog.normalizeModelId(it.id) in unavailable }.ifEmpty { available }
            } else {
                available
            }
            val overrideDescriptor = resolveOverrideDescriptor(provider, override, eligibleForOverride)
            val overrideFamily = ModelCatalog.modelFamily(overrideDescriptor.id, provider)
            val primaryCandidate = ModelCandidate(
                modelId = overrideDescriptor.id,
                thinkingOff = effectiveThinkingOff(override.thinkingOff, overrideFamily),
                isCommandOverride = true,
                family = overrideFamily
            )
            if (pinned != null) {
                return@synchronized ModelResolutionPlan(
                    provider = provider,
                    primaryModelId = primaryCandidate.modelId,
                    isPinned = true,
                    candidates = listOf(primaryCandidate)
                )
            }
            val fallbackList = ModelCatalog.fallbackOrderFor(provider, speedMode, available)
                .filterNot { desc ->
                    desc.id == primaryCandidate.modelId ||
                        ModelCatalog.normalizeModelId(desc.id) in unavailable
                }
                .map { desc ->
                    val family = ModelCatalog.modelFamily(desc.id, provider)
                    ModelCandidate(
                        modelId = desc.id,
                        thinkingOff = effectiveThinkingOff(speedMode.thinkingOff, family),
                        isCommandOverride = false,
                        family = family
                    )
                }
            val candidates = buildList {
                if (ModelCatalog.normalizeModelId(primaryCandidate.modelId) !in unavailable) {
                    add(primaryCandidate)
                }
                addAll(fallbackList)
            }
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = candidates.firstOrNull()?.modelId ?: primaryCandidate.modelId,
                isPinned = false,
                candidates = candidates
            )
        }

        // 2. Manual pin — strictly respected, no automatic substitution on daily quota exhaustion or 404
        if (pinned != null) {
            val descriptor = available.find { it.id == pinned }
                ?: ModelCatalog.classifyModel(pinned, provider)
            val family = ModelCatalog.modelFamily(descriptor.id, provider)
            val candidate = ModelCandidate(
                modelId = descriptor.id,
                thinkingOff = effectiveThinkingOff(speedMode.thinkingOff, family),
                isCommandOverride = false,
                family = family
            )
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = descriptor.id,
                isPinned = true,
                candidates = listOf(candidate)
            )
        }

        // 3. Auto mode — ordered by SpeedMode + 3.x-first fallback order, excluding per-key unavailable models
        val ordered = ModelCatalog.fallbackOrderFor(provider, speedMode, available)
        val filtered = if (unavailable.isEmpty()) {
            ordered
        } else {
            ordered.filterNot { ModelCatalog.normalizeModelId(it.id) in unavailable }
        }
        val candidates = filtered.map { desc ->
            val family = ModelCatalog.modelFamily(desc.id, provider)
            ModelCandidate(
                modelId = desc.id,
                thinkingOff = effectiveThinkingOff(speedMode.thinkingOff, family),
                isCommandOverride = false,
                family = family
            )
        }
        val primaryId = candidates.firstOrNull()?.modelId
            ?: ordered.firstOrNull()?.id
            ?: ModelCatalog.defaultModelFor(provider, speedMode, available).id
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

    private fun getAvailableModelsLocked(provider: Provider): List<ModelDescriptor> {
        val base = fetchedModels[provider]?.takeIf { it.isNotEmpty() }
            ?: ModelCatalog.builtInModels(provider)
        val pinned = pinnedModels[provider]
        return if (pinned != null && base.none { it.id == pinned }) {
            listOf(ModelCatalog.classifyModel(pinned, provider)) + base
        } else {
            base
        }
    }

    private fun publishLocked() {
        _speedModeFlow.value = cachedSpeedMode
        _pinnedModelsFlow.value = Provider.entries.associateWith { pinnedModels[it] }
        _availableModelsFlow.value = Provider.entries.associateWith { getAvailableModelsLocked(it) }
    }

    private fun saveFetchedModelsLocked(provider: Provider, models: List<ModelDescriptor>) {
        val localPrefs = prefs ?: return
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
        runCatching { localPrefs.edit().putString(KEY_FETCHED_PREFIX + provider.name, arr.toString()).apply() }
    }

    private fun readFetchedModelsLocked(provider: Provider): List<ModelDescriptor> {
        val raw = runCatching { prefs?.getString(KEY_FETCHED_PREFIX + provider.name, null) }.getOrNull()
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "").trim()
                    if (id.isEmpty()) continue
                    val displayName = obj.optString("displayName", id).ifBlank { id }
                    val modelClass = ModelClass.fromName(obj.optString("modelClass", ""))
                    val dailyLimit = ModelCatalog.knownDailyLimit(id) ?: if (
                        obj.has("dailyFreeLimit") && !obj.isNull("dailyFreeLimit")
                    ) {
                        obj.optInt("dailyFreeLimit")
                    } else {
                        null
                    }
                    val supportsThinking = ModelCatalog.supportsThinkingControl(id, provider)
                    val family = ModelCatalog.modelFamily(id, provider)
                    add(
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
                }
            }
        }.getOrDefault(emptyList())
    }
}
