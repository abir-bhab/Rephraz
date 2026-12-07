// app/src/main/java/com/swiftslate/engine/ModelPreferences.kt
package com.swiftslate.engine

import android.content.Context
import android.content.SharedPreferences
import com.swiftslate.data.secure.KeyManager.Provider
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
    val isCommandOverride: Boolean = false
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
 * 2. Manual pinned model — respected strictly (no silent fallback on exhaustion).
 * 3. Auto mode via [SpeedMode] — Lite (Fast) / Flash (Balanced) / Pro (Quality), with
 *    automatic daily-quota fallback (other Lite -> Flash -> Gemma).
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
        private const val PREFS_NAME = "textfix_model_prefs"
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
     * Persist models fetched from the provider's API. If [models] is empty, keeps existing/built-in fallback.
     */
    fun updateFetchedModels(provider: Provider, models: List<ModelDescriptor>) {
        if (models.isEmpty()) return
        synchronized(lock) {
            fetchedModels[provider] = models
            saveFetchedModelsLocked(provider, models)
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
     * Build the ordered execution plan for [provider] and optional [trigger].
     */
    fun resolvePlan(provider: Provider, trigger: String? = null): ModelResolutionPlan = synchronized(lock) {
        val speedMode = cachedSpeedMode
        val available = getAvailableModelsLocked(provider)
        val override = trigger?.let {
            val norm = normalizeTrigger(it)
            if (norm.isEmpty()) null else commandOverrides[norm]
        }
        val pinned = pinnedModels[provider]

        // 1. Per-command override (Rule A) always wins over SpeedMode & pin
        if (override != null) {
            val overrideDescriptor = resolveOverrideDescriptor(provider, override, available)
            val overrideThinkingOff = override.thinkingOff && overrideDescriptor.supportsThinkingControl
            val primaryCandidate = ModelCandidate(
                modelId = overrideDescriptor.id,
                thinkingOff = overrideThinkingOff,
                isCommandOverride = true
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
                .filterNot { it.id == primaryCandidate.modelId }
                .map { desc ->
                    ModelCandidate(
                        modelId = desc.id,
                        thinkingOff = speedMode.thinkingOff && desc.supportsThinkingControl,
                        isCommandOverride = false
                    )
                }
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = primaryCandidate.modelId,
                isPinned = false,
                candidates = listOf(primaryCandidate) + fallbackList
            )
        }

        // 2. Manual pin — strictly respected, no automatic substitution on daily quota exhaustion
        if (pinned != null) {
            val descriptor = available.find { it.id == pinned }
                ?: ModelCatalog.classifyModel(pinned, provider)
            val candidate = ModelCandidate(
                modelId = descriptor.id,
                thinkingOff = speedMode.thinkingOff && descriptor.supportsThinkingControl,
                isCommandOverride = false
            )
            return@synchronized ModelResolutionPlan(
                provider = provider,
                primaryModelId = descriptor.id,
                isPinned = true,
                candidates = listOf(candidate)
            )
        }

        // 3. Auto mode — ordered by SpeedMode + P5 fallback order
        val ordered = ModelCatalog.fallbackOrderFor(provider, speedMode, available)
        val candidates = ordered.map { desc ->
            ModelCandidate(
                modelId = desc.id,
                thinkingOff = speedMode.thinkingOff && desc.supportsThinkingControl,
                isCommandOverride = false
            )
        }
        ModelResolutionPlan(
            provider = provider,
            primaryModelId = candidates.first().modelId,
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
                    val dailyLimit = if (obj.has("dailyFreeLimit") && !obj.isNull("dailyFreeLimit")) {
                        obj.optInt("dailyFreeLimit")
                    } else {
                        ModelCatalog.knownDailyLimit(id)
                    }
                    val supportsThinking = obj.optBoolean(
                        "supportsThinkingControl",
                        ModelCatalog.supportsThinkingControl(id, provider)
                    )
                    add(
                        ModelDescriptor(
                            id = id,
                            provider = provider,
                            displayName = displayName,
                            modelClass = modelClass,
                            dailyFreeLimit = dailyLimit,
                            supportsThinkingControl = supportsThinking
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
