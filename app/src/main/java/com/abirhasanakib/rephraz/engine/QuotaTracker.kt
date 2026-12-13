// app/src/main/java/com/abirhasanakib/rephraz/engine/QuotaTracker.kt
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
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Plain-language failure category recorded per model for honest Today's Limit captions.
 */
enum class ModelFailureKind {
    NO_CREDITS,
    REQUEST_TOO_LARGE,
    UNSUPPORTED_MODEL_TYPE,
    MODEL_GONE,
    QUOTA_OVER,
    SERVER_BUSY,
    SERVER_UNREACHABLE,
    RATE_LIMITED,
    AUTH_ERROR,
    OTHER;

    companion object {
        fun fromName(name: String?): ModelFailureKind? {
            val clean = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.find { it.name.equals(clean, ignoreCase = true) }
        }
    }
}

/**
 * Persistent runtime health and speed telemetry for a single model used by adaptive Auto ranking (Item 9).
 */
data class ModelHealthStats(
    val modelId: String,
    val totalSuccesses: Int = 0,
    val totalFailures: Int = 0,
    val consecutiveFailures: Int = 0,
    val ewmaLatencyMs: Double = 0.0,
    val lastSuccessAtMs: Long? = null,
    val lastFailureAtMs: Long? = null
)

/**
 * Per-model daily usage and exhaustion state.
 * [todayCount] counts all attempts for internal quota protection.
 * [successCount] and [failedCount] separate worked vs tried attempts for honest UI display (Item 12).
 * [dailyLimit] is null for unknown models (count only, no total).
 */
data class ModelQuotaInfo(
    val modelId: String,
    val todayCount: Int,
    val dailyLimit: Int?,
    val exhaustedUntilMs: Long?,
    val isExhausted: Boolean,
    val successCount: Int = 0,
    val failedCount: Int = 0,
    val lastFailureKind: ModelFailureKind? = null
)

/**
 * Persisted local per-model daily request counter, daily-quota exhaustion tracker,
 * per-key model-unavailable tracker, and runtime adaptive health telemetry.
 *
 * Counts (`todayCount`, `successCount`, `failedCount`, `lastFailureKind`) reset automatically
 * at the Pacific-midnight boundary (`America/Los_Angeles`), matching Google Gemini's free-tier
 * daily quota reset schedule (with full PST/PDT DST support).
 *
 * When a model receives a daily-quota 429, it is marked exhausted until its reset timestamp
 * so the client immediately stops sending requests to it until reset.
 *
 * When a model returns HTTP 404 (unavailable for a specific key), it is persisted per
 * non-reversible key fingerprint under `unavailableByKey` and does NOT reset at Pacific midnight
 * (only cleared via [clearUnavailableForKey] or [clearAll]).
 */
class QuotaTracker private constructor(
    private val prefs: SharedPreferences?,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    constructor(
        context: Context,
        clockMs: () -> Long = { System.currentTimeMillis() }
    ) : this(
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        clockMs = clockMs
    )

    companion object {
        private const val TAG = "QuotaTracker"
        private const val PREFS_NAME = "rephraz_quota_tracker"
        private const val KEY_STATE_JSON = "quota_state_json"
        private const val EWMA_ALPHA = 0.35
        private const val GLOBAL_HEALTH_SCOPE = ""

        val PACIFIC_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

        fun createForTesting(
            clockMs: () -> Long = { System.currentTimeMillis() },
            initialCounts: Map<String, Int> = emptyMap(),
            initialExhaustedUntil: Map<String, Long> = emptyMap(),
            initialUnavailableByKey: Map<String, Set<String>> = emptyMap()
        ): QuotaTracker {
            return QuotaTracker(prefs = null, clockMs = clockMs).apply {
                seedForTesting(initialCounts, initialExhaustedUntil, initialUnavailableByKey)
            }
        }

        internal fun createWithPrefsForTesting(
            prefs: SharedPreferences,
            clockMs: () -> Long = { System.currentTimeMillis() }
        ): QuotaTracker = QuotaTracker(prefs = prefs, clockMs = clockMs)

        fun pacificDateString(epochMs: Long): String {
            return ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), PACIFIC_ZONE)
                .toLocalDate()
                .toString()
        }

        fun nextPacificMidnightEpochMs(epochMs: Long): Long {
            val pacificNow = ZonedDateTime.ofInstant(Instant.ofEpochMilli(epochMs), PACIFIC_ZONE)
            return pacificNow.toLocalDate()
                .plusDays(1)
                .atStartOfDay(PACIFIC_ZONE)
                .toInstant()
                .toEpochMilli()
        }

        private fun normalizeValidKey(raw: String?): String? {
            val norm = raw?.let { ModelCatalog.normalizeModelId(it) } ?: return null
            if (norm.isEmpty() || norm.equals("null", ignoreCase = true)) return null
            return norm
        }

        private fun normalizeScope(keyFingerprint: String?): String {
            val clean = keyFingerprint?.trim() ?: return GLOBAL_HEALTH_SCOPE
            if (clean.isEmpty() || clean.equals("null", ignoreCase = true)) return GLOBAL_HEALTH_SCOPE
            return clean
        }

        private fun normalizeOutputCapKey(provider: Provider, modelId: String): String? {
            val normModel = normalizeValidKey(modelId) ?: return null
            return "${provider.name}|$normModel"
        }

        private fun parseStoredOutputCapKey(rawKey: String?): String? {
            val trimmed = rawKey?.trim() ?: return null
            val sep = trimmed.indexOf('|')
            if (sep <= 0 || sep >= trimmed.length - 1) return null
            val providerName = trimmed.substring(0, sep).trim()
            val provider = Provider.entries.find { it.name.equals(providerName, ignoreCase = true) }
                ?: return null
            val normModel = normalizeValidKey(trimmed.substring(sep + 1)) ?: return null
            return "${provider.name}|$normModel"
        }

        private fun logDiscard(detail: String) {
            runCatching { Log.w(TAG, "QUOTA_DISCARD: $detail") }
            ServiceDiagnostics.log("QUOTA_DISCARD", detail)
        }
    }

    private val lock = Any()
    private var trackedPacificDate: String = ""
    private val counts = mutableMapOf<String, Int>()
    private val successCounts = mutableMapOf<String, Int>()
    private val failedCounts = mutableMapOf<String, Int>()
    private val lastFailureKinds = mutableMapOf<String, ModelFailureKind>()
    private val exhaustedUntil = mutableMapOf<String, Long>()
    private val unavailableByKey = mutableMapOf<String, MutableSet<String>>()
    // "PROVIDER|normalizedModelId" -> learned reduced maxOutputTokens cap (Item 6)
    private val learnedOutputCaps = mutableMapOf<String, Int>()
    // scope ("" = global default, or non-reversible keyFingerprint) -> (modelId -> stats)
    private val healthStatsByScope = mutableMapOf<String, MutableMap<String, ModelHealthStats>>()

    private val _quotaState = MutableStateFlow<Map<String, ModelQuotaInfo>>(emptyMap())
    val quotaState: StateFlow<Map<String, ModelQuotaInfo>> = _quotaState.asStateFlow()

    private val _unavailableState = MutableStateFlow<Map<String, Set<String>>>(emptyMap())
    val unavailableState: StateFlow<Map<String, Set<String>>> = _unavailableState.asStateFlow()

    init {
        synchronized(lock) {
            loadFromPrefsLocked()
            rolloverIfNeededLocked(clockMs())
            publishLocked(clockMs())
            publishUnavailableLocked()
        }
    }

    private fun seedForTesting(
        initialCounts: Map<String, Int>,
        initialExhaustedUntil: Map<String, Long>,
        initialUnavailableByKey: Map<String, Set<String>>
    ) {
        synchronized(lock) {
            val now = clockMs()
            trackedPacificDate = pacificDateString(now)
            counts.clear()
            successCounts.clear()
            failedCounts.clear()
            lastFailureKinds.clear()
            healthStatsByScope.clear()
            initialCounts.forEach { (k, v) ->
                val norm = normalizeValidKey(k)
                if (norm != null && v > 0) counts[norm] = v
            }
            exhaustedUntil.clear()
            initialExhaustedUntil.forEach { (k, v) ->
                val norm = normalizeValidKey(k)
                if (norm != null && v > 0L) exhaustedUntil[norm] = v
            }
            unavailableByKey.clear()
            initialUnavailableByKey.forEach { (fp, models) ->
                val cleanFp = fp.trim()
                val normalizedModels = models
                    .mapNotNull { normalizeValidKey(it) }
                    .toMutableSet()
                if (cleanFp.isNotEmpty() && normalizedModels.isNotEmpty()) {
                    unavailableByKey[cleanFp] = normalizedModels
                }
            }
            publishLocked(now)
            publishUnavailableLocked()
        }
    }

    /**
     * Increment today's attempt count for [modelId] (internal quota protection),
     * rolling over first if Pacific midnight passed.
     */
    fun recordRequest(modelId: String): ModelQuotaInfo {
        val normalized = normalizeValidKey(modelId)
            ?: return ModelQuotaInfo(modelId = "", todayCount = 0, dailyLimit = null, exhaustedUntilMs = null, isExhausted = false)
        return synchronized(lock) {
            val now = clockMs()
            rolloverIfNeededLocked(now)
            counts[normalized] = (counts[normalized] ?: 0) + 1
            saveToPrefsLocked()
            publishLocked(now)
            buildInfoLocked(normalized, now)
        }
    }

    /**
     * Record a successful result returned by [modelId] with optional [latencyMs] and optional
     * [keyFingerprint] scope (Items 9 & 12).
     * Increments daily [ModelQuotaInfo.successCount] and updates persistent adaptive health telemetry
     * isolated to [keyFingerprint] (or global default bucket when null).
     */
    fun recordSuccess(
        modelId: String,
        latencyMs: Long = 0L,
        keyFingerprint: String? = null
    ): ModelQuotaInfo {
        val normalized = normalizeValidKey(modelId)
            ?: return ModelQuotaInfo(modelId = "", todayCount = 0, dailyLimit = null, exhaustedUntilMs = null, isExhausted = false)
        val scope = normalizeScope(keyFingerprint)
        return synchronized(lock) {
            val now = clockMs()
            rolloverIfNeededLocked(now)
            successCounts[normalized] = (successCounts[normalized] ?: 0) + 1
            lastFailureKinds.remove(normalized)

            val bucket = healthStatsByScope.getOrPut(scope) { mutableMapOf() }
            val prev = bucket[normalized] ?: ModelHealthStats(modelId = normalized)
            val updatedEwma = if (latencyMs > 0L) {
                if (prev.ewmaLatencyMs <= 0.0) {
                    latencyMs.toDouble()
                } else {
                    (EWMA_ALPHA * latencyMs.toDouble()) + ((1.0 - EWMA_ALPHA) * prev.ewmaLatencyMs)
                }
            } else {
                prev.ewmaLatencyMs
            }
            bucket[normalized] = prev.copy(
                totalSuccesses = prev.totalSuccesses + 1,
                consecutiveFailures = 0,
                ewmaLatencyMs = updatedEwma,
                lastSuccessAtMs = now
            )

            saveToPrefsLocked()
            publishLocked(now)
            buildInfoLocked(normalized, now)
        }
    }

    /**
     * Record a failed attempt on [modelId] with its real [failureKind] and optional
     * [keyFingerprint] scope (Items 9 & 12).
     * Increments daily [ModelQuotaInfo.failedCount], stores [ModelQuotaInfo.lastFailureKind],
     * and updates persistent adaptive health telemetry isolated to [keyFingerprint].
     */
    fun recordFailure(
        modelId: String,
        failureKind: ModelFailureKind,
        keyFingerprint: String? = null
    ): ModelQuotaInfo {
        val normalized = normalizeValidKey(modelId)
            ?: return ModelQuotaInfo(modelId = "", todayCount = 0, dailyLimit = null, exhaustedUntilMs = null, isExhausted = false)
        val scope = normalizeScope(keyFingerprint)
        return synchronized(lock) {
            val now = clockMs()
            rolloverIfNeededLocked(now)
            failedCounts[normalized] = (failedCounts[normalized] ?: 0) + 1
            lastFailureKinds[normalized] = failureKind

            val bucket = healthStatsByScope.getOrPut(scope) { mutableMapOf() }
            val prev = bucket[normalized] ?: ModelHealthStats(modelId = normalized)
            bucket[normalized] = prev.copy(
                totalFailures = prev.totalFailures + 1,
                consecutiveFailures = prev.consecutiveFailures + 1,
                lastFailureAtMs = now
            )

            saveToPrefsLocked()
            publishLocked(now)
            buildInfoLocked(normalized, now)
        }
    }

    /**
     * Return persistent runtime health/speed telemetry for [modelId] under [keyFingerprint]
     * (or global default bucket when null) (Item 9).
     */
    fun getModelHealth(
        modelId: String,
        keyFingerprint: String? = null
    ): ModelHealthStats {
        val normalized = normalizeValidKey(modelId) ?: return ModelHealthStats(modelId = "")
        val scope = normalizeScope(keyFingerprint)
        return synchronized(lock) {
            healthStatsByScope[scope]?.get(normalized) ?: ModelHealthStats(modelId = normalized)
        }
    }

    /**
     * Return an immutable snapshot of per-model health stats recorded for [keyFingerprint]
     * (or global default bucket when null) (Item 14).
     */
    fun getModelHealthSnapshot(keyFingerprint: String? = null): Map<String, ModelHealthStats> {
        val scope = normalizeScope(keyFingerprint)
        return synchronized(lock) {
            healthStatsByScope[scope]?.toMap().orEmpty()
        }
    }

    /**
     * Mark [modelId] as daily-quota exhausted until [resetEpochMs] (defaults to next Pacific midnight).
     */
    fun markExhausted(modelId: String, resetEpochMs: Long? = null): Long {
        val normalized = normalizeValidKey(modelId) ?: return nextPacificMidnightEpochMs(clockMs())
        return synchronized(lock) {
            val now = clockMs()
            rolloverIfNeededLocked(now)
            val effectiveReset = resetEpochMs?.takeIf { it > now } ?: nextPacificMidnightEpochMs(now)
            exhaustedUntil[normalized] = effectiveReset
            saveToPrefsLocked()
            publishLocked(now)
            effectiveReset
        }
    }

    /**
     * Returns true iff [modelId] is currently marked exhausted and its reset boundary has not passed.
     */
    fun isExhausted(modelId: String): Boolean {
        val normalized = normalizeValidKey(modelId) ?: return false
        return synchronized(lock) {
            val now = clockMs()
            val rolled = rolloverIfNeededLocked(now)
            val until = exhaustedUntil[normalized]
            val active = if (until != null && now < until) {
                true
            } else {
                if (until != null) {
                    exhaustedUntil.remove(normalized)
                    saveToPrefsLocked()
                    publishLocked(now)
                } else if (rolled) {
                    publishLocked(now)
                }
                false
            }
            active
        }
    }

    /**
     * Returns the reset epoch ms if [modelId] is currently exhausted, or null otherwise.
     */
    fun getExhaustedUntilMs(modelId: String): Long? {
        val normalized = normalizeValidKey(modelId) ?: return null
        return synchronized(lock) {
            val now = clockMs()
            rolloverIfNeededLocked(now)
            val until = exhaustedUntil[normalized]
            if (until != null && now < until) {
                until
            } else {
                if (until != null) {
                    exhaustedUntil.remove(normalized)
                    saveToPrefsLocked()
                    publishLocked(now)
                }
                null
            }
        }
    }

    /**
     * Persist that [modelId] returned HTTP 404 / unavailable for [keyFingerprint].
     * Keys must be non-reversible fingerprints, NEVER raw API keys.
     * Permanent per key (does NOT reset at Pacific midnight).
     */
    fun markUnavailableForKey(keyFingerprint: String, modelId: String) {
        val fp = keyFingerprint.trim()
        val normalized = normalizeValidKey(modelId) ?: return
        if (fp.isEmpty() || fp.equals("null", ignoreCase = true)) return
        synchronized(lock) {
            val set = unavailableByKey.getOrPut(fp) { LinkedHashSet() }
            if (set.add(normalized)) {
                saveToPrefsLocked()
                publishUnavailableLocked()
            }
        }
    }

    /**
     * Returns true iff [modelId] is marked unavailable for [keyFingerprint].
     */
    fun isUnavailableForKey(keyFingerprint: String, modelId: String): Boolean {
        val fp = keyFingerprint.trim()
        val normalized = normalizeValidKey(modelId) ?: return false
        if (fp.isEmpty()) return false
        return synchronized(lock) {
            unavailableByKey[fp]?.contains(normalized) == true
        }
    }

    /**
     * Returns the set of models currently marked unavailable for [keyFingerprint].
     */
    fun getUnavailableModelsForKey(keyFingerprint: String): Set<String> {
        val fp = keyFingerprint.trim()
        if (fp.isEmpty()) return emptySet()
        return synchronized(lock) {
            unavailableByKey[fp]?.toSet() ?: emptySet()
        }
    }

    /**
     * Clear all unavailable-model entries recorded for [keyFingerprint].
     */
    fun clearUnavailableForKey(keyFingerprint: String) {
        val fp = keyFingerprint.trim()
        if (fp.isEmpty()) return
        synchronized(lock) {
            if (unavailableByKey.remove(fp) != null) {
                saveToPrefsLocked()
                publishUnavailableLocked()
            }
        }
    }

    /**
     * Persist a learned reduced `maxOutputTokens` cap for [provider] + [modelId] after a
     * `REQUEST_TOO_LARGE` / OTPM rejection so subsequent commands use the smaller output limit
     * from attempt 1. Scoped strictly to [provider] + [modelId] — never global.
     */
    fun recordLearnedOutputCap(provider: Provider, modelId: String, maxOutputTokens: Int) {
        if (maxOutputTokens <= 0) return
        val key = normalizeOutputCapKey(provider, modelId) ?: return
        synchronized(lock) {
            if (learnedOutputCaps[key] != maxOutputTokens) {
                learnedOutputCaps[key] = maxOutputTokens
                saveToPrefsLocked()
            }
        }
    }

    /**
     * Return the previously learned reduced `maxOutputTokens` cap for [provider] + [modelId],
     * or null if no cap has been learned (default 4096 applies).
     */
    fun getLearnedOutputCap(provider: Provider, modelId: String): Int? {
        val key = normalizeOutputCapKey(provider, modelId) ?: return null
        return synchronized(lock) {
            learnedOutputCaps[key]
        }
    }

    /**
     * Clear any learned output cap recorded for [provider] + [modelId].
     */
    fun clearLearnedOutputCap(provider: Provider, modelId: String) {
        val key = normalizeOutputCapKey(provider, modelId) ?: return
        synchronized(lock) {
            if (learnedOutputCaps.remove(key) != null) {
                saveToPrefsLocked()
            }
        }
    }

    /**
     * Return today's quota snapshot for [modelId] (attempt count, honest success/failure counts,
     * failure reason, known free-tier daily limit or null, and exhausted state).
     */
    fun getModelQuota(modelId: String): ModelQuotaInfo {
        val normalized = normalizeValidKey(modelId)
            ?: return ModelQuotaInfo(modelId = "", todayCount = 0, dailyLimit = null, exhaustedUntilMs = null, isExhausted = false)
        return synchronized(lock) {
            val now = clockMs()
            if (rolloverIfNeededLocked(now)) {
                publishLocked(now)
            }
            buildInfoLocked(normalized, now)
        }
    }

    /**
     * Return today's quota info for all models with activity or exhaustion today.
     */
    fun snapshot(): Map<String, ModelQuotaInfo> {
        return synchronized(lock) {
            val now = clockMs()
            if (rolloverIfNeededLocked(now)) {
                publishLocked(now)
            }
            buildSnapshotLocked(now)
        }
    }

    fun nextResetEpochMs(): Long = nextPacificMidnightEpochMs(clockMs())

    fun clearAll() {
        synchronized(lock) {
            val now = clockMs()
            trackedPacificDate = pacificDateString(now)
            counts.clear()
            successCounts.clear()
            failedCounts.clear()
            lastFailureKinds.clear()
            exhaustedUntil.clear()
            unavailableByKey.clear()
            learnedOutputCaps.clear()
            healthStatsByScope.clear()
            saveToPrefsLocked()
            publishLocked(now)
            publishUnavailableLocked()
        }
    }

    private fun rolloverIfNeededLocked(nowMs: Long): Boolean {
        val today = pacificDateString(nowMs)
        var changed = false

        if (trackedPacificDate != today) {
            trackedPacificDate = today
            counts.clear()
            successCounts.clear()
            failedCounts.clear()
            lastFailureKinds.clear()
            // Allow yesterday's transiently failing/exhausted models to recover on the new day
            // while preserving long-term totalSuccesses, totalFailures, and ewmaLatencyMs.
            for (scopeMap in healthStatsByScope.values) {
                val healthIter = scopeMap.entries.iterator()
                while (healthIter.hasNext()) {
                    val entry = healthIter.next()
                    if (entry.value.consecutiveFailures > 0) {
                        entry.setValue(entry.value.copy(consecutiveFailures = 0))
                    }
                }
            }
            val iter = exhaustedUntil.entries.iterator()
            while (iter.hasNext()) {
                if (nowMs >= iter.next().value) {
                    iter.remove()
                }
            }
            changed = true
        } else {
            val iter = exhaustedUntil.entries.iterator()
            while (iter.hasNext()) {
                if (nowMs >= iter.next().value) {
                    iter.remove()
                    changed = true
                }
            }
        }

        if (changed) {
            saveToPrefsLocked()
        }
        return changed
    }

    private fun buildInfoLocked(normalizedModelId: String, nowMs: Long): ModelQuotaInfo {
        val until = exhaustedUntil[normalizedModelId]?.takeIf { nowMs < it }
        return ModelQuotaInfo(
            modelId = normalizedModelId,
            todayCount = counts[normalizedModelId] ?: 0,
            dailyLimit = ModelCatalog.knownDailyLimit(normalizedModelId),
            exhaustedUntilMs = until,
            isExhausted = until != null,
            successCount = successCounts[normalizedModelId] ?: 0,
            failedCount = failedCounts[normalizedModelId] ?: 0,
            lastFailureKind = lastFailureKinds[normalizedModelId]
        )
    }

    private fun buildSnapshotLocked(nowMs: Long): Map<String, ModelQuotaInfo> {
        val allIds = LinkedHashSet<String>()
        allIds.addAll(counts.keys)
        allIds.addAll(successCounts.keys)
        allIds.addAll(failedCounts.keys)
        allIds.addAll(lastFailureKinds.keys)
        allIds.addAll(exhaustedUntil.keys)
        return allIds.associateWith { buildInfoLocked(it, nowMs) }
    }

    private fun publishLocked(nowMs: Long) {
        _quotaState.value = buildSnapshotLocked(nowMs)
    }

    private fun publishUnavailableLocked() {
        _unavailableState.value = unavailableByKey
            .filterValues { it.isNotEmpty() }
            .mapValues { (_, models) -> models.toSet() }
    }

    private fun loadFromPrefsLocked() {
        val localPrefs = prefs ?: return
        val raw = runCatching { localPrefs.getString(KEY_STATE_JSON, null) }
            .onFailure { logDiscard("wrong_type key=$KEY_STATE_JSON err=${it.javaClass.simpleName}") }
            .getOrNull() ?: return

        val root = runCatching { JSONObject(raw) }
            .onFailure { logDiscard("malformed_json key=$KEY_STATE_JSON err=${it.javaClass.simpleName}") }
            .getOrNull() ?: return

        val now = clockMs()

        runCatching {
            trackedPacificDate = SafeJson.optCleanString(root, "pacificDate") ?: ""
        }.onFailure { logDiscard("pacificDate err=${it.javaClass.simpleName}") }

        parsePositiveIntMapLocked(root, "counts", counts)
        parsePositiveIntMapLocked(root, "successCounts", successCounts)
        parsePositiveIntMapLocked(root, "failedCounts", failedCounts)

        runCatching {
            val kindsObj = root.optJSONObject("lastFailureKinds") ?: return@runCatching
            val keys = kindsObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                runCatching {
                    val key = normalizeValidKey(rawKey)
                    val kindName = SafeJson.optCleanString(kindsObj, rawKey)
                    val kind = ModelFailureKind.fromName(kindName)
                    if (key != null && kind != null) {
                        lastFailureKinds[key] = kind
                    } else {
                        logDiscard("lastFailureKinds invalid entry key=$rawKey val=$kindName")
                    }
                }.onFailure { logDiscard("lastFailureKinds entry key=$rawKey err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("lastFailureKinds err=${it.javaClass.simpleName}") }

        runCatching {
            val exObj = root.optJSONObject("exhaustedUntil") ?: return@runCatching
            val keys = exObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                runCatching {
                    val key = normalizeValidKey(rawKey)
                    val ts = SafeJson.optSaneEpochMs(exObj, rawKey, nowMs = now)
                    if (key != null && ts != null) {
                        exhaustedUntil[key] = ts
                    } else {
                        logDiscard("exhaustedUntil invalid entry key=$rawKey val=${exObj.opt(rawKey)}")
                    }
                }.onFailure { logDiscard("exhaustedUntil entry key=$rawKey err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("exhaustedUntil err=${it.javaClass.simpleName}") }

        runCatching {
            val unavailObj = root.optJSONObject("unavailableByKey") ?: return@runCatching
            val keys = unavailObj.keys()
            while (keys.hasNext()) {
                val rawFp = keys.next()
                runCatching {
                    val fp = rawFp.trim()
                    if (fp.isEmpty() || fp.equals("null", ignoreCase = true)) {
                        logDiscard("unavailableByKey invalid fp=$rawFp")
                        return@runCatching
                    }
                    val arr = unavailObj.optJSONArray(rawFp)
                    if (arr == null) {
                        logDiscard("unavailableByKey non-array fp=$fp")
                        return@runCatching
                    }
                    val set = LinkedHashSet<String>()
                    for (i in 0 until arr.length()) {
                        val rawModel = SafeJson.optCleanString(arr, i)
                        val modelId = normalizeValidKey(rawModel)
                        if (modelId != null) {
                            set.add(modelId)
                        } else {
                            logDiscard("unavailableByKey invalid model idx=$i fp=$fp")
                        }
                    }
                    if (set.isNotEmpty()) {
                        unavailableByKey[fp] = set
                    }
                }.onFailure { logDiscard("unavailableByKey entry fp=$rawFp err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("unavailableByKey err=${it.javaClass.simpleName}") }

        runCatching {
            val healthObj = root.optJSONObject("healthStats") ?: return@runCatching
            val parsed = parseHealthStatsMapLocked(healthObj, now, "healthStats")
            if (parsed.isNotEmpty()) {
                healthStatsByScope[GLOBAL_HEALTH_SCOPE] = parsed
            }
        }.onFailure { logDiscard("healthStats err=${it.javaClass.simpleName}") }

        runCatching {
            val byKeyObj = root.optJSONObject("healthStatsByKey") ?: return@runCatching
            val fpKeys = byKeyObj.keys()
            while (fpKeys.hasNext()) {
                val rawFp = fpKeys.next()
                runCatching {
                    val fp = rawFp.trim()
                    if (fp.isEmpty() || fp.equals("null", ignoreCase = true)) {
                        logDiscard("healthStatsByKey invalid fp=$rawFp")
                        return@runCatching
                    }
                    val scopeObj = byKeyObj.optJSONObject(rawFp)
                    if (scopeObj == null) {
                        logDiscard("healthStatsByKey non-object fp=$fp")
                        return@runCatching
                    }
                    val parsed = parseHealthStatsMapLocked(scopeObj, now, "healthStatsByKey[$fp]")
                    if (parsed.isNotEmpty()) {
                        healthStatsByScope[fp] = parsed
                    }
                }.onFailure { logDiscard("healthStatsByKey entry fp=$rawFp err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("healthStatsByKey err=${it.javaClass.simpleName}") }

        runCatching {
            val capsObj = root.optJSONObject("learnedOutputCaps") ?: return@runCatching
            val keys = capsObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                runCatching {
                    val key = parseStoredOutputCapKey(rawKey)
                    val value = SafeJson.optPositiveIntOrNull(capsObj, rawKey)
                    if (key != null && value != null) {
                        learnedOutputCaps[key] = value
                    } else {
                        logDiscard("learnedOutputCaps invalid entry key=$rawKey val=${capsObj.opt(rawKey)}")
                    }
                }.onFailure { logDiscard("learnedOutputCaps entry key=$rawKey err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("learnedOutputCaps err=${it.javaClass.simpleName}") }
    }

    private fun parseHealthStatsMapLocked(
        healthObj: JSONObject,
        nowMs: Long,
        label: String
    ): MutableMap<String, ModelHealthStats> {
        val result = mutableMapOf<String, ModelHealthStats>()
        val keys = healthObj.keys()
        while (keys.hasNext()) {
            val rawKey = keys.next()
            runCatching {
                val key = normalizeValidKey(rawKey)
                val item = healthObj.optJSONObject(rawKey)
                if (key == null || item == null) {
                    logDiscard("$label invalid entry key=$rawKey")
                    return@runCatching
                }
                val totalSuccesses = SafeJson.optNonNegativeIntOrNull(item, "totalSuccesses") ?: 0
                val totalFailures = SafeJson.optNonNegativeIntOrNull(item, "totalFailures") ?: 0
                val consecutiveFailures = SafeJson.optNonNegativeIntOrNull(item, "consecutiveFailures") ?: 0
                val ewmaLatencyMs = SafeJson.optNonNegativeDoubleOrNull(item, "ewmaLatencyMs") ?: 0.0
                val lastSuccessAtMs = SafeJson.optSaneEpochMs(item, "lastSuccessAtMs", nowMs = nowMs)
                val lastFailureAtMs = SafeJson.optSaneEpochMs(item, "lastFailureAtMs", nowMs = nowMs)
                result[key] = ModelHealthStats(
                    modelId = key,
                    totalSuccesses = totalSuccesses,
                    totalFailures = totalFailures,
                    consecutiveFailures = consecutiveFailures,
                    ewmaLatencyMs = ewmaLatencyMs,
                    lastSuccessAtMs = lastSuccessAtMs,
                    lastFailureAtMs = lastFailureAtMs
                )
            }.onFailure { logDiscard("$label entry key=$rawKey err=${it.javaClass.simpleName}") }
        }
        return result
    }

    private fun serializeHealthStatsMapLocked(map: Map<String, ModelHealthStats>): JSONObject =
        JSONObject().apply {
            map.forEach { (k, stats) ->
                put(k, JSONObject().apply {
                    put("totalSuccesses", stats.totalSuccesses)
                    put("totalFailures", stats.totalFailures)
                    put("consecutiveFailures", stats.consecutiveFailures)
                    put("ewmaLatencyMs", stats.ewmaLatencyMs)
                    if (stats.lastSuccessAtMs != null) put("lastSuccessAtMs", stats.lastSuccessAtMs)
                    if (stats.lastFailureAtMs != null) put("lastFailureAtMs", stats.lastFailureAtMs)
                })
            }
        }

    private fun parsePositiveIntMapLocked(
        root: JSONObject,
        fieldName: String,
        target: MutableMap<String, Int>
    ) {
        runCatching {
            val mapObj = root.optJSONObject(fieldName) ?: return@runCatching
            val keys = mapObj.keys()
            while (keys.hasNext()) {
                val rawKey = keys.next()
                runCatching {
                    val key = normalizeValidKey(rawKey)
                    val value = SafeJson.optPositiveIntOrNull(mapObj, rawKey)
                    if (key != null && value != null) {
                        target[key] = value
                    } else {
                        logDiscard("$fieldName invalid entry key=$rawKey val=${mapObj.opt(rawKey)}")
                    }
                }.onFailure { logDiscard("$fieldName entry key=$rawKey err=${it.javaClass.simpleName}") }
            }
        }.onFailure { logDiscard("$fieldName err=${it.javaClass.simpleName}") }
    }

    private fun saveToPrefsLocked() {
        val localPrefs = prefs ?: return
        runCatching {
            val root = JSONObject().apply {
                put("pacificDate", trackedPacificDate)
                put("counts", JSONObject().apply {
                    counts.forEach { (k, v) -> put(k, v) }
                })
                put("successCounts", JSONObject().apply {
                    successCounts.forEach { (k, v) -> put(k, v) }
                })
                put("failedCounts", JSONObject().apply {
                    failedCounts.forEach { (k, v) -> put(k, v) }
                })
                put("lastFailureKinds", JSONObject().apply {
                    lastFailureKinds.forEach { (k, v) -> put(k, v.name) }
                })
                put("exhaustedUntil", JSONObject().apply {
                    exhaustedUntil.forEach { (k, v) -> put(k, v) }
                })
                put("unavailableByKey", JSONObject().apply {
                    unavailableByKey.forEach { (fp, models) ->
                        if (models.isNotEmpty()) {
                            put(fp, JSONArray().apply {
                                models.forEach { put(it) }
                            })
                        }
                    }
                })
                if (learnedOutputCaps.isNotEmpty()) {
                    put("learnedOutputCaps", JSONObject().apply {
                        learnedOutputCaps.forEach { (k, v) -> put(k, v) }
                    })
                }
                val globalHealth = healthStatsByScope[GLOBAL_HEALTH_SCOPE].orEmpty()
                put("healthStats", serializeHealthStatsMapLocked(globalHealth))
                put("healthStatsByKey", JSONObject().apply {
                    healthStatsByScope.forEach { (scope, statsMap) ->
                        if (scope.isNotEmpty() && statsMap.isNotEmpty()) {
                            put(scope, serializeHealthStatsMapLocked(statsMap))
                        }
                    }
                })
            }
            localPrefs.edit().putString(KEY_STATE_JSON, root.toString()).apply()
        }.onFailure {
            runCatching { Log.w(TAG, "Failed to persist quota state: ${it.javaClass.simpleName}") }
        }
    }
}
