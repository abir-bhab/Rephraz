// app/src/main/java/com/swiftslate/engine/QuotaTracker.kt
package com.swiftslate.engine

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Per-model daily usage and exhaustion state.
 * [dailyLimit] is null for unknown models (count only, no total).
 */
data class ModelQuotaInfo(
    val modelId: String,
    val todayCount: Int,
    val dailyLimit: Int?,
    val exhaustedUntilMs: Long?,
    val isExhausted: Boolean
)

/**
 * Persisted local per-model daily request counter & daily-quota exhaustion tracker.
 *
 * Counts reset automatically at the Pacific-midnight boundary (`America/Los_Angeles`),
 * matching Google Gemini's free-tier daily quota reset schedule (with full PST/PDT DST support).
 *
 * When a model receives a daily-quota 429, it is marked exhausted until its reset timestamp
 * so the client immediately stops sending requests to it until reset.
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
        private const val PREFS_NAME = "textfix_quota_tracker"
        private const val KEY_STATE_JSON = "quota_state_json"

        val PACIFIC_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")

        fun createForTesting(
            clockMs: () -> Long = { System.currentTimeMillis() },
            initialCounts: Map<String, Int> = emptyMap(),
            initialExhaustedUntil: Map<String, Long> = emptyMap()
        ): QuotaTracker {
            return QuotaTracker(prefs = null, clockMs = clockMs).apply {
                seedForTesting(initialCounts, initialExhaustedUntil)
            }
        }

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
    }

    private val lock = Any()
    private var trackedPacificDate: String = ""
    private val counts = mutableMapOf<String, Int>()
    private val exhaustedUntil = mutableMapOf<String, Long>()

    private val _quotaState = MutableStateFlow<Map<String, ModelQuotaInfo>>(emptyMap())
    val quotaState: StateFlow<Map<String, ModelQuotaInfo>> = _quotaState.asStateFlow()

    init {
        synchronized(lock) {
            loadFromPrefsLocked()
            rolloverIfNeededLocked(clockMs())
            publishLocked(clockMs())
        }
    }

    private fun seedForTesting(
        initialCounts: Map<String, Int>,
        initialExhaustedUntil: Map<String, Long>
    ) {
        synchronized(lock) {
            val now = clockMs()
            trackedPacificDate = pacificDateString(now)
            counts.clear()
            initialCounts.forEach { (k, v) -> counts[ModelCatalog.normalizeModelId(k)] = v }
            exhaustedUntil.clear()
            initialExhaustedUntil.forEach { (k, v) -> exhaustedUntil[ModelCatalog.normalizeModelId(k)] = v }
            publishLocked(now)
        }
    }

    /**
     * Increment today's request count for [modelId], rolling over first if Pacific midnight passed.
     */
    fun recordRequest(modelId: String): ModelQuotaInfo {
        val normalized = ModelCatalog.normalizeModelId(modelId)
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
     * Mark [modelId] as daily-quota exhausted until [resetEpochMs] (defaults to next Pacific midnight).
     */
    fun markExhausted(modelId: String, resetEpochMs: Long? = null): Long {
        val normalized = ModelCatalog.normalizeModelId(modelId)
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
        val normalized = ModelCatalog.normalizeModelId(modelId)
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
        val normalized = ModelCatalog.normalizeModelId(modelId)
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
     * Return today's quota snapshot for [modelId] (count + known free-tier daily limit or null + exhausted state).
     */
    fun getModelQuota(modelId: String): ModelQuotaInfo {
        val normalized = ModelCatalog.normalizeModelId(modelId)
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
            exhaustedUntil.clear()
            saveToPrefsLocked()
            publishLocked(now)
        }
    }

    private fun rolloverIfNeededLocked(nowMs: Long): Boolean {
        val today = pacificDateString(nowMs)
        var changed = false

        if (trackedPacificDate != today) {
            trackedPacificDate = today
            counts.clear()
            // Remove any exhausted entries whose reset time has now elapsed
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
            isExhausted = until != null
        )
    }

    private fun buildSnapshotLocked(nowMs: Long): Map<String, ModelQuotaInfo> {
        val allIds = LinkedHashSet<String>()
        allIds.addAll(counts.keys)
        allIds.addAll(exhaustedUntil.keys)
        return allIds.associateWith { buildInfoLocked(it, nowMs) }
    }

    private fun publishLocked(nowMs: Long) {
        _quotaState.value = buildSnapshotLocked(nowMs)
    }

    private fun loadFromPrefsLocked() {
        val raw = runCatching { prefs?.getString(KEY_STATE_JSON, null) }.getOrNull() ?: return
        runCatching {
            val root = JSONObject(raw)
            trackedPacificDate = root.optString("pacificDate", "")
            val countsObj = root.optJSONObject("counts")
            if (countsObj != null) {
                val keys = countsObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = countsObj.optInt(key, 0)
                    if (value > 0) counts[key] = value
                }
            }
            val exObj = root.optJSONObject("exhaustedUntil")
            if (exObj != null) {
                val keys = exObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val value = exObj.optLong(key, 0L)
                    if (value > 0L) exhaustedUntil[key] = value
                }
            }
        }
    }

    private fun saveToPrefsLocked() {
        val localPrefs = prefs ?: return
        val root = JSONObject().apply {
            put("pacificDate", trackedPacificDate)
            put("counts", JSONObject().apply {
                counts.forEach { (k, v) -> put(k, v) }
            })
            put("exhaustedUntil", JSONObject().apply {
                exhaustedUntil.forEach { (k, v) -> put(k, v) }
            })
        }
        runCatching { localPrefs.edit().putString(KEY_STATE_JSON, root.toString()).apply() }
    }
}
