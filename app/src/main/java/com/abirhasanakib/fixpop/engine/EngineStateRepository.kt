// app/src/main/java/com/abirhasanakib/fixpop/engine/EngineStateRepository.kt
package com.abirhasanakib.fixpop.engine

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Validation status of the active provider's API key (P6).
 */
enum class KeyStatus {
    NONE,
    UNVERIFIED,
    WORKING,
    INVALID
}

/**
 * Summary of the most recent successful text replacement (P6).
 */
data class LastReplacementInfo(
    val timestampMs: Long,
    val packageName: String,
    val trigger: String
)

/**
 * Bounded persisted history record for a completed replacement (P6 / Item 7).
 */
data class ReplacementHistoryEntry(
    val timestampMs: Long,
    val trigger: String,
    val packageName: String,
    val originalPreview: String,
    val resultPreview: String,
    val modelUsed: String? = null,
    val providerUsed: String? = null,
    val speedMode: SpeedMode? = null
)

/**
 * System health checks exposed to the Home Systems Check (P6 / Rule B).
 */
data class SystemsCheckState(
    val isAccessibilityEnabled: Boolean = false,
    val isAccessibilityRunning: Boolean = false,
    val isBatteryOptimizationExempt: Boolean = false,
    val isKeyValidPerLastTest: Boolean = false,
    val keyStatus: KeyStatus = KeyStatus.NONE,
    val isSideloaded: Boolean = false,
    val needsRestrictedSettingsStep: Boolean = false,
    val isSetupComplete: Boolean = false
)

/**
 * Single immutable engine state snapshot consumed by the UI (P6, Items 3, 7, 9, 10, 12, 18).
 */
data class EngineStateSnapshot(
    val isServiceRunning: Boolean = false,
    val activeProvider: Provider = Provider.GEMINI,
    val keyStatus: KeyStatus = KeyStatus.NONE,
    val activeKeyLast4: String? = null,
    val keySourceLabel: String = "no key",
    val speedMode: SpeedMode = SpeedMode.FAST,
    val pinnedModel: String? = null,
    val effectiveModel: String = ModelCatalog.DEFAULT_GEMINI_MODEL,
    val availableModels: List<ModelDescriptor> = emptyList(),
    val todayModelQuotas: Map<String, ModelQuotaInfo> = emptyMap(),
    val lastSuccessfulReplacement: LastReplacementInfo? = null,
    val systemsCheck: SystemsCheckState = SystemsCheckState(),
    val setupState: SetupState = SetupState(
        steps = emptyList(),
        totalSteps = 1,
        restrictedSettingsResolution = RestrictedSettingsResolution.NOT_APPLICABLE,
        isAccessibilityRunning = false,
        isSetupComplete = false,
        needsRestrictedSettingsStep = false
    ),
    val historyEntries: List<ReplacementHistoryEntry> = emptyList(),
    val weeklyCommandUsageCounts: Map<String, Int> = emptyMap(),
    val autoModel: String = ModelCatalog.DEFAULT_GEMINI_MODEL,
    val activeRuntimeModel: String = ModelCatalog.DEFAULT_GEMINI_MODEL,
    val isPinnedFallbackActive: Boolean = false,
    val triggerPrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
    val saveHistoryEnabled: Boolean = true
)

/**
 * Central state coordinator exposing [EngineStateSnapshot] as a single reactive [StateFlow] (P6).
 *
 * Persists history entries (bounded to 10 per Item 7), last successful replacement, rolling 7-day
 * per-command usage counts, save-history opt-out flag (Item 18), and per-provider key validation state.
 * Tracks active pinned-model fallback state (Item 3) and synchronizes [ServiceDiagnostics] provider summary.
 */
class EngineStateRepository private constructor(
    private val prefs: SharedPreferences?,
    private val keyManager: KeyManager,
    private val quotaTracker: QuotaTracker,
    private val modelPreferences: ModelPreferences,
    private val setupManager: SetupManager,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val zoneId: ZoneId = ZoneId.systemDefault()
) {
    constructor(
        context: Context,
        keyManager: KeyManager,
        quotaTracker: QuotaTracker,
        modelPreferences: ModelPreferences,
        setupManager: SetupManager,
        clockMs: () -> Long = { System.currentTimeMillis() },
        zoneId: ZoneId = ZoneId.systemDefault()
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        keyManager = keyManager,
        quotaTracker = quotaTracker,
        modelPreferences = modelPreferences,
        setupManager = setupManager,
        clockMs = clockMs,
        zoneId = zoneId
    )

    companion object {
        private const val TAG = "EngineStateRepository"
        private const val PREFS_NAME = "fixpop_engine_state"
        private const val KEY_HISTORY_JSON = "history_entries"
        private const val KEY_WEEKLY_USAGE_JSON = "weekly_usage_buckets"
        private const val KEY_LAST_REPLACEMENT_JSON = "last_replacement"
        private const val KEY_SAVE_HISTORY_ENABLED = "save_history_enabled"
        private const val KEY_KEY_STATUS_PREFIX = "key_status_"
        private const val KEY_KEY_FINGERPRINT_PREFIX = "key_fp_"
        internal const val MAX_HISTORY_ENTRIES = 10
        private const val MAX_PREVIEW_CHARS = 180
        private const val WEEKLY_WINDOW_DAYS = 7L
        // Upper bound year 2100-01-01T00:00:00Z for safe Instant.ofEpochMilli parsing
        private const val MAX_SANE_EPOCH_MS = 4_102_444_800_000L

        fun createForTesting(
            keyManager: KeyManager,
            quotaTracker: QuotaTracker = QuotaTracker.createForTesting(),
            modelPreferences: ModelPreferences = ModelPreferences.createForTesting(),
            setupManager: SetupManager = SetupManager.createForTesting(),
            clockMs: () -> Long = { System.currentTimeMillis() },
            zoneId: ZoneId = ZoneId.of("UTC")
        ): EngineStateRepository = EngineStateRepository(
            prefs = null,
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            setupManager = setupManager,
            clockMs = clockMs,
            zoneId = zoneId
        )

        internal fun createWithPrefsForTesting(
            prefs: SharedPreferences,
            keyManager: KeyManager,
            quotaTracker: QuotaTracker = QuotaTracker.createForTesting(),
            modelPreferences: ModelPreferences = ModelPreferences.createForTesting(),
            setupManager: SetupManager = SetupManager.createForTesting(),
            clockMs: () -> Long = { System.currentTimeMillis() },
            zoneId: ZoneId = ZoneId.of("UTC")
        ): EngineStateRepository = EngineStateRepository(
            prefs = prefs,
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            setupManager = setupManager,
            clockMs = clockMs,
            zoneId = zoneId
        )

        private fun logDiscard(detail: String) {
            runCatching { Log.w(TAG, "STATE_DISCARD: $detail") }
            ServiceDiagnostics.log("STATE_DISCARD", detail)
        }

        private fun parseSaneHistoryEpochMs(obj: JSONObject, key: String): Long? {
            if (!obj.has(key) || obj.isNull(key)) return null
            val raw = obj.opt(key) ?: return null
            if (raw === JSONObject.NULL) return null
            val value: Long? = when (raw) {
                is Long -> raw
                is Int -> raw.toLong()
                is Number -> {
                    val d = raw.toDouble()
                    if (d.isFinite() && d > 0.0 && d <= MAX_SANE_EPOCH_MS.toDouble()) d.toLong() else null
                }
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
            if (value == null || value <= 0L || value > MAX_SANE_EPOCH_MS) return null
            return if (runCatching { Instant.ofEpochMilli(value) }.isSuccess) value else null
        }

        internal fun serializeHistoryEntries(entries: Iterable<ReplacementHistoryEntry>): String {
            return JSONArray().apply {
                for (entry in entries) {
                    put(JSONObject().apply {
                        put("ts", entry.timestampMs)
                        put("trigger", entry.trigger)
                        put("pkg", entry.packageName)
                        put("orig", entry.originalPreview)
                        put("res", entry.resultPreview)
                        if (entry.modelUsed != null) put("model", entry.modelUsed)
                        if (entry.providerUsed != null) put("provider", entry.providerUsed)
                        if (entry.speedMode != null) put("speedMode", entry.speedMode.name)
                    })
                }
            }.toString()
        }

        internal fun deserializeHistoryEntries(raw: String): List<ReplacementHistoryEntry> {
            val arr = runCatching { JSONArray(raw) }
                .onFailure { logDiscard("history_malformed_json err=${it.javaClass.simpleName}") }
                .getOrNull() ?: return emptyList()

            val result = ArrayList<ReplacementHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                runCatching {
                    val obj = arr.optJSONObject(i)
                    if (obj == null) {
                        logDiscard("history_non_object idx=$i")
                        return@runCatching
                    }
                    val ts = parseSaneHistoryEpochMs(obj, "ts")
                    if (ts == null) {
                        logDiscard("history_invalid_ts idx=$i val=${obj.opt("ts")}")
                        return@runCatching
                    }
                    val trigger = SafeJson.optCleanString(obj, "trigger")
                    if (trigger == null) {
                        logDiscard("history_invalid_trigger idx=$i")
                        return@runCatching
                    }
                    val speedRaw = SafeJson.optCleanString(obj, "speedMode")
                    val parsedSpeed = speedRaw?.let { name ->
                        SpeedMode.entries.find { it.name.equals(name, ignoreCase = true) }
                    }
                    result.add(
                        ReplacementHistoryEntry(
                            timestampMs = ts,
                            trigger = trigger,
                            packageName = SafeJson.optStringOrEmpty(obj, "pkg"),
                            originalPreview = SafeJson.optStringOrEmpty(obj, "orig"),
                            resultPreview = SafeJson.optStringOrEmpty(obj, "res"),
                            modelUsed = SafeJson.optCleanString(obj, "model"),
                            providerUsed = SafeJson.optCleanString(obj, "provider"),
                            speedMode = parsedSpeed
                        )
                    )
                }.onFailure {
                    logDiscard("history_entry_err idx=$i err=${it.javaClass.simpleName}")
                }
            }
            return result
        }
    }

    private val lock = Any()

    private var isServiceRunning: Boolean = false
    private var isAccessibilityEnabled: Boolean = false
    private var isBatteryOptimizationExempt: Boolean = false
    private var saveHistoryEnabled: Boolean = true

    // Active pinned-model fallback state (Item 3)
    private var pinnedFallbackProvider: Provider? = null
    private var pinnedFallbackFromModel: String? = null
    private var pinnedFallbackActiveModel: String? = null

    private val keyStatuses = mutableMapOf<Provider, KeyStatus>()
    private val keyFingerprints = mutableMapOf<Provider, String>()
    private var lastReplacement: LastReplacementInfo? = null
    private val history = ArrayDeque<ReplacementHistoryEntry>()
    // dateString (YYYY-MM-DD) -> (normalizedTrigger -> count)
    private val dailyCommandBuckets = mutableMapOf<String, MutableMap<String, Int>>()

    private val _state = MutableStateFlow(EngineStateSnapshot())
    val state: StateFlow<EngineStateSnapshot> = _state.asStateFlow()

    init {
        synchronized(lock) {
            loadFromPrefsLocked()
            reconcileKeyStatusesLocked()
            syncProviderDiagnosticsLocked()
            _state.value = buildSnapshotLocked()
        }
        keyManager.addChangeListener {
            onKeysChanged()
        }
    }

    /**
     * Recompute and publish the current [EngineStateSnapshot].
     */
    fun refresh(): EngineStateSnapshot = synchronized(lock) {
        reconcileKeyStatusesLocked()
        syncProviderDiagnosticsLocked()
        val snap = buildSnapshotLocked()
        _state.value = snap
        snap
    }

    fun snapshot(): EngineStateSnapshot = refresh()

    /**
     * Record that the user's pinned model failed/was unavailable and FixPop auto-switched to [activeModel] (Item 3).
     * Surfaces `"Auto-switched · pinned model unavailable"` on Home while active.
     */
    fun recordPinnedFallback(fromPinnedModel: String, activeModel: String) {
        val normFrom = ModelCatalog.normalizeModelId(fromPinnedModel)
        val normActive = ModelCatalog.normalizeModelId(activeModel)
        if (normFrom.isEmpty() || normActive.isEmpty() || normFrom == normActive) return
        synchronized(lock) {
            pinnedFallbackProvider = keyManager.getActiveProvider()
            pinnedFallbackFromModel = normFrom
            pinnedFallbackActiveModel = normActive
            _state.value = buildSnapshotLocked()
        }
    }

    /**
     * Clear any active pinned-model fallback banner state (Item 3).
     */
    fun clearPinnedFallback() {
        synchronized(lock) {
            if (pinnedFallbackActiveModel != null || pinnedFallbackFromModel != null || pinnedFallbackProvider != null) {
                pinnedFallbackProvider = null
                pinnedFallbackFromModel = null
                pinnedFallbackActiveModel = null
                _state.value = buildSnapshotLocked()
            }
        }
    }

    /**
     * Returns whether new replacements should be recorded in History (Item 18, default true).
     */
    fun isSaveHistoryEnabled(): Boolean = synchronized(lock) { saveHistoryEnabled }

    /**
     * Enable or disable recording new replacements in History (Item 18).
     * Toggling off stops future recording without erasing existing entries.
     */
    fun setSaveHistoryEnabled(enabled: Boolean) {
        synchronized(lock) {
            saveHistoryEnabled = enabled
            runCatching { prefs?.edit()?.putBoolean(KEY_SAVE_HISTORY_ENABLED, enabled)?.apply() }
            _state.value = buildSnapshotLocked()
        }
    }

    /**
     * Update live AccessibilityService connection status (called from onServiceConnected/onUnbind/onDestroy).
     */
    fun updateServiceRunning(running: Boolean) {
        synchronized(lock) {
            isServiceRunning = running
            if (running) {
                isAccessibilityEnabled = true
            }
            syncProviderDiagnosticsLocked()
            _state.value = buildSnapshotLocked()
        }
    }

    /**
     * Refresh Android system-level checks (accessibility enabled/running, battery exemption).
     */
    fun refreshSystemChecks(
        isAccessibilityEnabled: Boolean,
        isAccessibilityRunning: Boolean,
        isBatteryOptimizationExempt: Boolean
    ): EngineStateSnapshot = synchronized(lock) {
        this.isAccessibilityEnabled = isAccessibilityEnabled
        this.isServiceRunning = isAccessibilityRunning
        this.isBatteryOptimizationExempt = isBatteryOptimizationExempt
        reconcileKeyStatusesLocked()
        syncProviderDiagnosticsLocked()
        val snap = buildSnapshotLocked()
        _state.value = snap
        snap
    }

    /**
     * Record the result of a live API request or model-fetch key validation for [provider].
     */
    fun recordKeyValidationResult(provider: Provider, isValid: Boolean) {
        synchronized(lock) {
            val keys = keyManager.getKeys(provider)
            if (keys.isEmpty()) {
                keyStatuses[provider] = KeyStatus.NONE
                keyFingerprints.remove(provider)
            } else {
                keyStatuses[provider] = if (isValid) KeyStatus.WORKING else KeyStatus.INVALID
                keyFingerprints[provider] = computeKeyFingerprint(keys)
            }
            saveKeyStatusLocked(provider)
            syncProviderDiagnosticsLocked()
            _state.value = buildSnapshotLocked()
        }
    }

    /**
     * Record a successful replacement (AI, static snippet, or local command) into last-replacement info,
     * rolling 7-day per-command usage counts, and (when [saveHistoryEnabled] is true) bounded history (max 10).
     */
    fun recordSuccessfulReplacement(
        trigger: String,
        packageName: String,
        originalText: String,
        resultText: String,
        modelUsed: String? = null,
        providerUsed: Provider? = null,
        speedMode: SpeedMode? = if (modelUsed != null || providerUsed != null) {
            modelPreferences.getSpeedMode()
        } else {
            null
        }
    ) {
        val normTrigger = normalizeTriggerKey(trigger)
        val now = clockMs()
        synchronized(lock) {
            val activeProvider = keyManager.getActiveProvider()
            val pinned = modelPreferences.getPinnedModel(activeProvider)
            if (pinned != null && modelUsed != null && ModelCatalog.normalizeModelId(modelUsed) == pinned) {
                pinnedFallbackProvider = null
                pinnedFallbackFromModel = null
                pinnedFallbackActiveModel = null
            }

            lastReplacement = LastReplacementInfo(
                timestampMs = now,
                packageName = packageName,
                trigger = normTrigger
            )
            if (saveHistoryEnabled) {
                history.addFirst(
                    ReplacementHistoryEntry(
                        timestampMs = now,
                        trigger = normTrigger,
                        packageName = packageName,
                        originalPreview = originalText.take(MAX_PREVIEW_CHARS),
                        resultPreview = resultText.take(MAX_PREVIEW_CHARS),
                        modelUsed = modelUsed,
                        providerUsed = providerUsed?.name,
                        speedMode = speedMode
                    )
                )
                while (history.size > MAX_HISTORY_ENTRIES) {
                    history.removeLast()
                }
            }

            val todayKey = localDateFor(now).toString()
            val bucket = dailyCommandBuckets.getOrPut(todayKey) { mutableMapOf() }
            bucket[normTrigger] = (bucket[normTrigger] ?: 0) + 1
            pruneOldBucketsLocked(now)

            saveReplacementStateLocked()
            _state.value = buildSnapshotLocked()
        }
    }

    fun clearHistory() {
        synchronized(lock) {
            history.clear()
            saveReplacementStateLocked()
            _state.value = buildSnapshotLocked()
        }
    }

    private fun onKeysChanged() {
        synchronized(lock) {
            reconcileKeyStatusesLocked()
            syncProviderDiagnosticsLocked()
            _state.value = buildSnapshotLocked()
        }
    }

    private fun reconcileKeyStatusesLocked() {
        for (provider in Provider.entries) {
            val keys = keyManager.getKeys(provider)
            if (keys.isEmpty()) {
                if (keyStatuses[provider] != KeyStatus.NONE) {
                    keyStatuses[provider] = KeyStatus.NONE
                    keyFingerprints.remove(provider)
                    saveKeyStatusLocked(provider)
                }
            } else {
                val fp = computeKeyFingerprint(keys)
                if (keyFingerprints[provider] != fp) {
                    keyFingerprints[provider] = fp
                    keyStatuses[provider] = KeyStatus.UNVERIFIED
                    saveKeyStatusLocked(provider)
                } else if (keyStatuses[provider] == null || keyStatuses[provider] == KeyStatus.NONE) {
                    keyStatuses[provider] = KeyStatus.UNVERIFIED
                    saveKeyStatusLocked(provider)
                }
            }
        }
    }

    private fun syncProviderDiagnosticsLocked() {
        val summary = keyManager.formatProviderDiagnosticsSummary()
        ServiceDiagnostics.updateHealth { it.copy(providerSummary = summary) }
    }

    private fun buildSnapshotLocked(): EngineStateSnapshot {
        val now = clockMs()
        pruneOldBucketsLocked(now)

        val activeProvider = keyManager.getActiveProvider()
        val keyStatus = keyStatuses[activeProvider] ?: if (keyManager.hasKeys(activeProvider)) {
            KeyStatus.UNVERIFIED
        } else {
            KeyStatus.NONE
        }
        val activeLast4 = keyManager.getPrimaryKeyLast4(activeProvider)
        val keySourceLabel = keyManager.formatKeySourceLabel(activeProvider)
        val setupState = setupManager.refresh()
        val running = isServiceRunning || setupState.isAccessibilityRunning
        val quotas = quotaTracker.snapshot()
        val weeklyCounts = aggregateWeeklyCountsLocked(now)

        val activeKeyFp = keyManager.getActiveKeyFingerprint(activeProvider)
        val unavailable = activeKeyFp?.let { quotaTracker.getUnavailableModelsForKey(it) }.orEmpty()
        val pinnedModel = modelPreferences.getPinnedModel(activeProvider)
        val autoModel = modelPreferences.getAutoModel(activeProvider, quotaTracker, unavailable, activeKeyFp)
        val effectiveModel = pinnedModel?.takeIf { it.isNotBlank() } ?: autoModel

        // Auto-clear stale fallback state if user unpinned, changed pin, or switched provider
        if (pinnedModel == null ||
            pinnedFallbackProvider != activeProvider ||
            pinnedFallbackFromModel != pinnedModel
        ) {
            pinnedFallbackProvider = null
            pinnedFallbackFromModel = null
            pinnedFallbackActiveModel = null
        }
        val fallbackActive = pinnedModel != null &&
            pinnedFallbackActiveModel != null &&
            pinnedFallbackFromModel == pinnedModel &&
            pinnedFallbackProvider == activeProvider
        val activeRuntimeModel = if (fallbackActive) pinnedFallbackActiveModel!! else effectiveModel

        val systemsCheck = SystemsCheckState(
            isAccessibilityEnabled = isAccessibilityEnabled || running,
            isAccessibilityRunning = running,
            isBatteryOptimizationExempt = isBatteryOptimizationExempt,
            isKeyValidPerLastTest = keyStatus == KeyStatus.WORKING,
            keyStatus = keyStatus,
            isSideloaded = setupState.needsRestrictedSettingsStep || setupState.restrictedSettingsResolution != RestrictedSettingsResolution.NOT_APPLICABLE,
            needsRestrictedSettingsStep = setupState.needsRestrictedSettingsStep,
            isSetupComplete = setupState.isSetupComplete || running
        )

        return EngineStateSnapshot(
            isServiceRunning = running,
            activeProvider = activeProvider,
            keyStatus = keyStatus,
            activeKeyLast4 = activeLast4,
            keySourceLabel = keySourceLabel,
            speedMode = modelPreferences.getSpeedMode(),
            pinnedModel = pinnedModel,
            effectiveModel = effectiveModel,
            availableModels = modelPreferences.getAvailableModels(activeProvider),
            todayModelQuotas = quotas,
            lastSuccessfulReplacement = lastReplacement,
            systemsCheck = systemsCheck,
            setupState = setupState,
            historyEntries = history.toList(),
            weeklyCommandUsageCounts = weeklyCounts,
            autoModel = autoModel,
            activeRuntimeModel = activeRuntimeModel,
            isPinnedFallbackActive = fallbackActive,
            triggerPrefix = modelPreferences.getTriggerPrefix(),
            saveHistoryEnabled = saveHistoryEnabled
        )
    }

    private fun localDateFor(epochMs: Long): LocalDate =
        Instant.ofEpochMilli(epochMs).atZone(zoneId).toLocalDate()

    private fun pruneOldBucketsLocked(nowMs: Long) {
        val cutoff = localDateFor(nowMs).minusDays(WEEKLY_WINDOW_DAYS - 1)
        val iter = dailyCommandBuckets.entries.iterator()
        while (iter.hasNext()) {
            val date = runCatching { LocalDate.parse(iter.next().key) }.getOrNull()
            if (date == null || date.isBefore(cutoff)) {
                iter.remove()
            }
        }
    }

    private fun aggregateWeeklyCountsLocked(nowMs: Long): Map<String, Int> {
        val cutoff = localDateFor(nowMs).minusDays(WEEKLY_WINDOW_DAYS - 1)
        val totals = LinkedHashMap<String, Int>()
        for ((dateStr, bucket) in dailyCommandBuckets) {
            val date = runCatching { LocalDate.parse(dateStr) }.getOrNull() ?: continue
            if (date.isBefore(cutoff)) continue
            for ((trigger, count) in bucket) {
                totals[trigger] = (totals[trigger] ?: 0) + count
            }
        }
        return totals
    }

    private fun normalizeTriggerKey(trigger: String): String {
        val trimmed = trigger.trim().lowercase()
        if (trimmed.isEmpty()) return ""
        val activePrefix = modelPreferences.getTriggerPrefix()
        return when {
            trimmed.startsWith(activePrefix.lowercase()) -> trimmed
            trimmed.startsWith("?") || trimmed.startsWith("/") || trimmed.startsWith("!") -> trimmed
            !trimmed.first().isLetterOrDigit() -> trimmed
            else -> "$activePrefix$trimmed"
        }
    }

    /**
     * Non-reversible fingerprint (length + hashCode + last4) to detect key changes without
     * ever writing the raw key into plain SharedPreferences.
     */
    private fun computeKeyFingerprint(keys: List<String>): String {
        return keys.joinToString(",") { k -> "${k.length}:${k.hashCode()}:${k.takeLast(4)}" }
    }

    private fun saveKeyStatusLocked(provider: Provider) {
        val localPrefs = prefs ?: return
        val status = keyStatuses[provider] ?: KeyStatus.NONE
        val fp = keyFingerprints[provider]
        runCatching {
            val editor = localPrefs.edit().putString(KEY_KEY_STATUS_PREFIX + provider.name, status.name)
            if (fp != null) {
                editor.putString(KEY_KEY_FINGERPRINT_PREFIX + provider.name, fp)
            } else {
                editor.remove(KEY_KEY_FINGERPRINT_PREFIX + provider.name)
            }
            editor.apply()
        }.onFailure {
            runCatching { Log.w(TAG, "Failed to persist key status for ${provider.name}: ${it.javaClass.simpleName}") }
        }
    }

    private fun saveReplacementStateLocked() {
        val localPrefs = prefs ?: return
        runCatching {
            val historyJson = serializeHistoryEntries(history)
            val weeklyObj = JSONObject().apply {
                for ((dateStr, bucket) in dailyCommandBuckets) {
                    put(dateStr, JSONObject().apply {
                        for ((trigger, count) in bucket) {
                            put(trigger, count)
                        }
                    })
                }
            }
            val lastObj = lastReplacement?.let {
                JSONObject().apply {
                    put("ts", it.timestampMs)
                    put("pkg", it.packageName)
                    put("trigger", it.trigger)
                }
            }
            val editor = localPrefs.edit()
                .putString(KEY_HISTORY_JSON, historyJson)
                .putString(KEY_WEEKLY_USAGE_JSON, weeklyObj.toString())
            if (lastObj != null) {
                editor.putString(KEY_LAST_REPLACEMENT_JSON, lastObj.toString())
            } else {
                editor.remove(KEY_LAST_REPLACEMENT_JSON)
            }
            editor.apply()
        }.onFailure {
            runCatching { Log.w(TAG, "Failed to persist replacement state: ${it.javaClass.simpleName}") }
        }
    }

    private fun loadFromPrefsLocked() {
        val localPrefs = prefs ?: return

        saveHistoryEnabled = runCatching {
            localPrefs.getBoolean(KEY_SAVE_HISTORY_ENABLED, true)
        }.onFailure {
            logDiscard("wrong_type key=$KEY_SAVE_HISTORY_ENABLED err=${it.javaClass.simpleName}")
        }.getOrDefault(true)

        for (provider in Provider.entries) {
            val statusStr = runCatching { localPrefs.getString(KEY_KEY_STATUS_PREFIX + provider.name, null) }
                .onFailure { logDiscard("wrong_type key=${KEY_KEY_STATUS_PREFIX}${provider.name} err=${it.javaClass.simpleName}") }
                .getOrNull()
            if (statusStr != null) {
                val parsed = KeyStatus.entries.find { it.name == statusStr }
                if (parsed != null) {
                    keyStatuses[provider] = parsed
                } else {
                    logDiscard("invalid_key_status provider=${provider.name} val=$statusStr")
                    keyStatuses[provider] = KeyStatus.NONE
                }
            }
            val fp = runCatching { localPrefs.getString(KEY_KEY_FINGERPRINT_PREFIX + provider.name, null) }
                .onFailure { logDiscard("wrong_type key=${KEY_KEY_FINGERPRINT_PREFIX}${provider.name} err=${it.javaClass.simpleName}") }
                .getOrNull()
            if (fp != null && fp.isNotBlank() && !fp.equals("null", ignoreCase = true)) {
                keyFingerprints[provider] = fp
            }
        }

        runCatching {
            val raw = runCatching { localPrefs.getString(KEY_LAST_REPLACEMENT_JSON, null) }
                .onFailure { logDiscard("wrong_type key=$KEY_LAST_REPLACEMENT_JSON err=${it.javaClass.simpleName}") }
                .getOrNull() ?: return@runCatching
            val obj = JSONObject(raw)
            val ts = parseSaneHistoryEpochMs(obj, "ts")
            val trigger = SafeJson.optCleanString(obj, "trigger")
            if (ts != null && trigger != null) {
                lastReplacement = LastReplacementInfo(
                    timestampMs = ts,
                    packageName = SafeJson.optStringOrEmpty(obj, "pkg"),
                    trigger = trigger
                )
            } else {
                logDiscard("invalid_last_replacement ts=$ts trigger=$trigger")
            }
        }.onFailure {
            logDiscard("malformed_last_replacement err=${it.javaClass.simpleName}")
        }

        var historyTrimmedOnLoad = false
        runCatching {
            val raw = runCatching { localPrefs.getString(KEY_HISTORY_JSON, null) }
                .onFailure { logDiscard("wrong_type key=$KEY_HISTORY_JSON err=${it.javaClass.simpleName}") }
                .getOrNull() ?: return@runCatching
            val loaded = deserializeHistoryEntries(raw)
            if (loaded.size > MAX_HISTORY_ENTRIES) {
                historyTrimmedOnLoad = true
            }
            for (entry in loaded.take(MAX_HISTORY_ENTRIES)) {
                history.addLast(entry)
            }
        }.onFailure {
            logDiscard("malformed_history err=${it.javaClass.simpleName}")
        }

        runCatching {
            val raw = runCatching { localPrefs.getString(KEY_WEEKLY_USAGE_JSON, null) }
                .onFailure { logDiscard("wrong_type key=$KEY_WEEKLY_USAGE_JSON err=${it.javaClass.simpleName}") }
                .getOrNull() ?: return@runCatching
            val root = JSONObject(raw)
            val dateKeys = root.keys()
            while (dateKeys.hasNext()) {
                val dateKey = dateKeys.next()
                runCatching {
                    if (runCatching { LocalDate.parse(dateKey) }.isFailure) {
                        logDiscard("weekly_invalid_date key=$dateKey")
                        return@runCatching
                    }
                    val dayObj = root.optJSONObject(dateKey)
                    if (dayObj == null) {
                        logDiscard("weekly_non_object date=$dateKey")
                        return@runCatching
                    }
                    val map = mutableMapOf<String, Int>()
                    val trigKeys = dayObj.keys()
                    while (trigKeys.hasNext()) {
                        val trig = trigKeys.next()
                        val cleanTrig = trig.trim()
                        val cnt = SafeJson.optPositiveIntOrNull(dayObj, trig)
                        if (cleanTrig.isNotEmpty() && !cleanTrig.equals("null", ignoreCase = true) && cnt != null) {
                            map[cleanTrig] = cnt
                        } else {
                            logDiscard("weekly_invalid_entry date=$dateKey trig=$trig val=${dayObj.opt(trig)}")
                        }
                    }
                    if (map.isNotEmpty()) dailyCommandBuckets[dateKey] = map
                }.onFailure {
                    logDiscard("weekly_date_err date=$dateKey err=${it.javaClass.simpleName}")
                }
            }
        }.onFailure {
            logDiscard("malformed_weekly_usage err=${it.javaClass.simpleName}")
        }

        if (historyTrimmedOnLoad) {
            saveReplacementStateLocked()
        }
    }
}
