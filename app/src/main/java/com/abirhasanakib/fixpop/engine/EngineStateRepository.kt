// app/src/main/java/com/abirhasanakib/fixpop/engine/EngineStateRepository.kt
package com.abirhasanakib.fixpop.engine

import android.content.Context
import android.content.SharedPreferences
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
 * Bounded persisted history record for a completed replacement (P6).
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
 * Single immutable engine state snapshot consumed by the future UI (P6).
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
    val weeklyCommandUsageCounts: Map<String, Int> = emptyMap()
)

/**
 * Central state coordinator exposing [EngineStateSnapshot] as a single reactive [StateFlow] (P6).
 *
 * Persists history entries (bounded to 50), last successful replacement, rolling 7-day
 * per-command usage counts, and per-provider key validation state.
 * Synchronizes [ServiceDiagnostics] provider summary whenever keys or provider change (P3).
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
        private const val PREFS_NAME = "fixpop_engine_state"
        private const val KEY_HISTORY_JSON = "history_entries"
        private const val KEY_WEEKLY_USAGE_JSON = "weekly_usage_buckets"
        private const val KEY_LAST_REPLACEMENT_JSON = "last_replacement"
        private const val KEY_KEY_STATUS_PREFIX = "key_status_"
        private const val KEY_KEY_FINGERPRINT_PREFIX = "key_fp_"
        private const val MAX_HISTORY_ENTRIES = 50
        private const val MAX_PREVIEW_CHARS = 180
        private const val WEEKLY_WINDOW_DAYS = 7L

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
            val arr = JSONArray(raw)
            val result = ArrayList<ReplacementHistoryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val speedRaw = if (obj.has("speedMode") && !obj.isNull("speedMode")) {
                    obj.optString("speedMode", "").takeIf { it.isNotEmpty() }
                } else {
                    null
                }
                val parsedSpeed = speedRaw?.let { name ->
                    SpeedMode.entries.find { it.name.equals(name, ignoreCase = true) }
                }
                result.add(
                    ReplacementHistoryEntry(
                        timestampMs = obj.optLong("ts", 0L),
                        trigger = obj.optString("trigger", ""),
                        packageName = obj.optString("pkg", ""),
                        originalPreview = obj.optString("orig", ""),
                        resultPreview = obj.optString("res", ""),
                        modelUsed = obj.optString("model", "").takeIf { it.isNotEmpty() },
                        providerUsed = obj.optString("provider", "").takeIf { it.isNotEmpty() },
                        speedMode = parsedSpeed
                    )
                )
            }
            return result
        }
    }

    private val lock = Any()

    private var isServiceRunning: Boolean = false
    private var isAccessibilityEnabled: Boolean = false
    private var isBatteryOptimizationExempt: Boolean = false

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
     * Record a successful replacement (AI, static snippet, or local command) into history,
     * last-replacement info, and rolling 7-day per-command usage counts.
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
            lastReplacement = LastReplacementInfo(
                timestampMs = now,
                packageName = packageName,
                trigger = normTrigger
            )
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
            pinnedModel = modelPreferences.getPinnedModel(activeProvider),
            effectiveModel = modelPreferences.getEffectiveModel(activeProvider),
            availableModels = modelPreferences.getAvailableModels(activeProvider),
            todayModelQuotas = quotas,
            lastSuccessfulReplacement = lastReplacement,
            systemsCheck = systemsCheck,
            setupState = setupState,
            historyEntries = history.toList(),
            weeklyCommandUsageCounts = weeklyCounts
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
        return if (trimmed.startsWith("?") || trimmed.startsWith("/")) trimmed else "?$trimmed"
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
        }
    }

    private fun saveReplacementStateLocked() {
        val localPrefs = prefs ?: return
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
        runCatching {
            val editor = localPrefs.edit()
                .putString(KEY_HISTORY_JSON, historyJson)
                .putString(KEY_WEEKLY_USAGE_JSON, weeklyObj.toString())
            if (lastObj != null) {
                editor.putString(KEY_LAST_REPLACEMENT_JSON, lastObj.toString())
            } else {
                editor.remove(KEY_LAST_REPLACEMENT_JSON)
            }
            editor.apply()
        }
    }

    private fun loadFromPrefsLocked() {
        val localPrefs = prefs ?: return
        for (provider in Provider.entries) {
            val statusStr = runCatching { localPrefs.getString(KEY_KEY_STATUS_PREFIX + provider.name, null) }.getOrNull()
            if (statusStr != null) {
                keyStatuses[provider] = KeyStatus.entries.find { it.name == statusStr } ?: KeyStatus.NONE
            }
            val fp = runCatching { localPrefs.getString(KEY_KEY_FINGERPRINT_PREFIX + provider.name, null) }.getOrNull()
            if (fp != null) {
                keyFingerprints[provider] = fp
            }
        }

        runCatching {
            localPrefs.getString(KEY_LAST_REPLACEMENT_JSON, null)?.let { raw ->
                val obj = JSONObject(raw)
                lastReplacement = LastReplacementInfo(
                    timestampMs = obj.optLong("ts", 0L),
                    packageName = obj.optString("pkg", ""),
                    trigger = obj.optString("trigger", "")
                )
            }
        }

        runCatching {
            localPrefs.getString(KEY_HISTORY_JSON, null)?.let { raw ->
                for (entry in deserializeHistoryEntries(raw)) {
                    history.addLast(entry)
                }
            }
        }

        runCatching {
            localPrefs.getString(KEY_WEEKLY_USAGE_JSON, null)?.let { raw ->
                val root = JSONObject(raw)
                val dateKeys = root.keys()
                while (dateKeys.hasNext()) {
                    val dateKey = dateKeys.next()
                    val dayObj = root.optJSONObject(dateKey) ?: continue
                    val map = mutableMapOf<String, Int>()
                    val trigKeys = dayObj.keys()
                    while (trigKeys.hasNext()) {
                        val trig = trigKeys.next()
                        val cnt = dayObj.optInt(trig, 0)
                        if (cnt > 0) map[trig] = cnt
                    }
                    if (map.isNotEmpty()) dailyCommandBuckets[dateKey] = map
                }
            }
        }
    }
}
