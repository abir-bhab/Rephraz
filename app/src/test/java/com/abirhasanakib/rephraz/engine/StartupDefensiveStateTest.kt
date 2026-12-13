// app/src/test/java/com/abirhasanakib/rephraz/engine/StartupDefensiveStateTest.kt
package com.abirhasanakib.rephraz.engine

import android.content.SharedPreferences
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Item 0 verification tests proving defensive startup & persisted-state deserialization
 * across [ModelPreferences], [QuotaTracker], [EngineStateRepository], and [UserMessages],
 * plus Item 7 (trim-on-load to 10) and Item 18 (Save History toggle) persistence tests.
 */
class StartupDefensiveStateTest {

    private class FakeSharedPreferences(
        initial: Map<String, Any?> = emptyMap()
    ) : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>(initial)

        fun rawMap(): Map<String, Any?> = LinkedHashMap(data)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? {
            if (!data.containsKey(key)) return defValue
            val value = data[key] ?: return defValue
            if (value !is String) throw ClassCastException("Expected String for $key but got ${value.javaClass.simpleName}")
            return value
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? {
            if (!data.containsKey(key)) return defValues
            val value = data[key] ?: return defValues
            return value as MutableSet<String>
        }

        override fun getInt(key: String?, defValue: Int): Int {
            if (!data.containsKey(key)) return defValue
            val value = data[key] ?: return defValue
            if (value !is Int) throw ClassCastException("Expected Int for $key but got ${value.javaClass.simpleName}")
            return value
        }

        override fun getLong(key: String?, defValue: Long): Long {
            if (!data.containsKey(key)) return defValue
            val value = data[key] ?: return defValue
            if (value !is Long) throw ClassCastException("Expected Long for $key but got ${value.javaClass.simpleName}")
            return value
        }

        override fun getFloat(key: String?, defValue: Float): Float {
            if (!data.containsKey(key)) return defValue
            val value = data[key] ?: return defValue
            if (value !is Float) throw ClassCastException("Expected Float for $key but got ${value.javaClass.simpleName}")
            return value
        }

        override fun getBoolean(key: String?, defValue: Boolean): Boolean {
            if (!data.containsKey(key)) return defValue
            val value = data[key] ?: return defValue
            if (value !is Boolean) throw ClassCastException("Expected Boolean for $key but got ${value.javaClass.simpleName}")
            return value
        }

        override fun contains(key: String?): Boolean = data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = FakeEditor()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = values
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) updates[key] = value
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) removals.add(key)
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
    }

    @Test
    fun item0_modelPreferences_survivesMalformedJsonWrongTypesExoticSpeechPinAndPreservesValidEntries() {
        val geminiFetchedJson = """
            [
              {"id": null, "displayName": "Null Trap"},
              "corrupted-non-object",
              {"id": "models/gemini-3.5-flash-lite", "displayName": "Gemini 3.5 Flash-Lite", "dailyFreeLimit": "bad"},
              {"id": "gemini-3.5-flash-lite", "displayName": "Duplicate Lite"},
              {"id": "gemini-99-custom", "displayName": "Custom Unknown", "dailyFreeLimit": "bad"},
              {"id": "gemini-2.5-flash-preview-tts", "displayName": "TTS Speech Model"}
            ]
        """.trimIndent()

        val groqFetchedJson = """
            [
              {"id": "canopylabs/orpheus-v1-english", "displayName": "Orpheus Speech"},
              {"id": "whisper-large-v3", "displayName": "Whisper STT"},
              {"id": "llama-3.1-8b-instant", "displayName": "Llama 3.1 8B"}
            ]
        """.trimIndent()

        val prefs = FakeSharedPreferences(
            mapOf(
                "speed_mode" to 999, // wrong type (Int instead of String)
                "trigger_prefix" to "bad123", // invalid letters/digits
                "pinned_model_GROQ" to "canopylabs/orpheus-v1-english", // exotic speech model pin
                "pinned_model_OPENAI" to "models/", // normalizes to empty string
                "pinned_model_GEMINI" to "gemini-3.5-flash", // VALID pin — must survive!
                "fetched_models_GEMINI" to geminiFetchedJson,
                "fetched_models_GROQ" to groqFetchedJson,
                "fetched_models_OPENAI" to "[{truncated malformed json"
            )
        )

        val modelPrefs = ModelPreferences.createWithPrefsForTesting(prefs)

        // Safe defaults applied for corrupted keys
        assertEquals(SpeedMode.FAST, modelPrefs.getSpeedMode())
        assertEquals("?", modelPrefs.getTriggerPrefix())

        // Exotic speech pin and blank pin discarded & removed from prefs, while valid GEMINI pin survived
        assertNull("Speech model pin must be discarded", modelPrefs.getPinnedModel(Provider.GROQ))
        assertNull("Blank models/ pin must be discarded", modelPrefs.getPinnedModel(Provider.OPENAI))
        assertEquals("Valid pin must survive untouched", "gemini-3.5-flash", modelPrefs.getPinnedModel(Provider.GEMINI))
        assertFalse("Bad Groq pin key must be removed", prefs.contains("pinned_model_GROQ"))
        assertTrue("Valid Gemini pin key must remain persisted", prefs.contains("pinned_model_GEMINI"))

        // Fetched Gemini list: null id, non-object, duplicate id, and TTS model discarded; valid entries kept
        val geminiIds = modelPrefs.getAvailableModels(Provider.GEMINI).map { it.id }
        assertTrue(geminiIds.contains("gemini-3.5-flash-lite"))
        assertTrue(geminiIds.contains("gemini-99-custom"))
        assertFalse("Literal 'null' id must never survive", geminiIds.any { it.equals("null", ignoreCase = true) })
        assertFalse("TTS model must be filtered out", geminiIds.any { it.contains("tts") })
        assertEquals("Duplicate IDs must be deduplicated", geminiIds.size, geminiIds.toSet().size)

        // Malformed dailyFreeLimit on unknown model must parse to null (NEVER 0 / Limit reached!)
        val customModel = modelPrefs.getAvailableModels(Provider.GEMINI).first { it.id == "gemini-99-custom" }
        assertNull("Malformed dailyFreeLimit string must become null, not 0", customModel.dailyFreeLimit)

        // Groq fetched list: Orpheus speech + Whisper filtered out, valid text model kept
        assertEquals(listOf("llama-3.1-8b-instant"), modelPrefs.getAvailableModels(Provider.GROQ).map { it.id })

        // OpenAI truncated JSON falls back safely to built-in catalog
        assertEquals(listOf(ModelCatalog.DEFAULT_OPENAI_MODEL), modelPrefs.getAvailableModels(Provider.OPENAI).map { it.id })

        // getEffectiveModel & getSelectedModel are non-blank for every provider
        for (provider in Provider.entries) {
            assertTrue(modelPrefs.getEffectiveModel(provider).isNotBlank())
            assertTrue(modelPrefs.getSelectedModel(provider).isNotBlank())
        }

        // Discard events logged in diagnostics
        val logs = ServiceDiagnostics.snapshot()
        assertTrue("Expected PREFS_DISCARD diagnostics logs: $logs", logs.any { it.contains("PREFS_DISCARD") })
    }

    @Test
    fun item0_quotaTracker_discardsCorruptedTimestampsAndBadEntriesWhilePreservingValidData() {
        val pacific = ZoneId.of("America/Los_Angeles")
        val nowMs = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, pacific).toInstant().toEpochMilli()
        val validFutureMs = nowMs + 6 * 60 * 60 * 1000L
        val todayPacific = QuotaTracker.pacificDateString(nowMs)

        val corruptedQuotaJson = """
            {
              "pacificDate": "$todayPacific",
              "counts": {
                "gemini-3.5-flash-lite": 5,
                "": 3,
                "null": 9,
                "bad-count": "not-an-int",
                "negative-count": -4
              },
              "successCounts": {
                "gemini-3.5-flash-lite": 4,
                "bad-success": "oops"
              },
              "failedCounts": {
                "gemini-3.5-flash-lite": 1
              },
              "lastFailureKinds": {
                "gemini-3.5-flash-lite": "SERVER_BUSY",
                "gemini-3.5-flash": "UNKNOWN_BOGUS_ENUM"
              },
              "exhaustedUntil": {
                "gemini-3.5-flash-lite": ${Long.MAX_VALUE},
                "gemini-3.5-flash": $validFutureMs,
                "null": $validFutureMs,
                "bad-ts": "abc"
              },
              "unavailableByKey": {
                "fp_valid": ["models/gemma-3-27b-it", null, "null", ""],
                "null": ["gemini-3.5-flash"],
                "fp_non_array": "oops"
              },
              "healthStats": {
                "gemini-3.5-flash-lite": {
                  "totalSuccesses": 4,
                  "totalFailures": 1,
                  "consecutiveFailures": 0,
                  "ewmaLatencyMs": 820.5,
                  "lastSuccessAtMs": $nowMs
                },
                "bad-health": "not-an-object"
              }
            }
        """.trimIndent()

        val prefs = FakeSharedPreferences(mapOf("quota_state_json" to corruptedQuotaJson))
        val tracker = QuotaTracker.createWithPrefsForTesting(prefs = prefs, clockMs = { nowMs })

        // Valid entries survived intact
        val lite = tracker.getModelQuota("gemini-3.5-flash-lite")
        assertEquals(5, lite.todayCount)
        assertEquals(4, lite.successCount)
        assertEquals(1, lite.failedCount)
        assertEquals(ModelFailureKind.SERVER_BUSY, lite.lastFailureKind)
        assertFalse("Out-of-range Long.MAX_VALUE exhaustedUntil must be discarded", lite.isExhausted)
        assertNull(lite.exhaustedUntilMs)

        // Valid exhaustedUntil survived
        assertTrue(tracker.isExhausted("gemini-3.5-flash"))
        assertEquals(validFutureMs, tracker.getExhaustedUntilMs("gemini-3.5-flash"))

        // Valid unavailableByKey entry normalized & survived; null/blank dropped
        assertEquals(setOf("gemma-3-27b-it"), tracker.getUnavailableModelsForKey("fp_valid"))
        assertTrue(tracker.getUnavailableModelsForKey("null").isEmpty())

        // Valid health stats survived
        val health = tracker.getModelHealth("gemini-3.5-flash-lite")
        assertEquals(4, health.totalSuccesses)
        assertEquals(1, health.totalFailures)
        assertEquals(820.5, health.ewmaLatencyMs, 0.01)

        // Bad keys did not pollute snapshot
        val snap = tracker.snapshot()
        assertFalse(snap.containsKey(""))
        assertFalse(snap.containsKey("null"))
        assertFalse(snap.containsKey("bad-count"))

        // QUOTA_DISCARD logged
        assertTrue(ServiceDiagnostics.snapshot().any { it.contains("QUOTA_DISCARD") })

        // Wrong-type and truncated JSON also boot cleanly
        val wrongTypeTracker = QuotaTracker.createWithPrefsForTesting(
            prefs = FakeSharedPreferences(mapOf("quota_state_json" to 12345)),
            clockMs = { nowMs }
        )
        assertTrue(wrongTypeTracker.snapshot().isEmpty())

        val malformedTracker = QuotaTracker.createWithPrefsForTesting(
            prefs = FakeSharedPreferences(mapOf("quota_state_json" to "{broken")),
            clockMs = { nowMs }
        )
        assertTrue(malformedTracker.snapshot().isEmpty())
    }

    @Test
    fun item0_userMessages_formatApproxResetTime_neverCrashesOnBadTimestamps() {
        assertEquals("tomorrow", UserMessages.formatApproxResetTime(Long.MAX_VALUE))
        assertEquals("tomorrow", UserMessages.formatApproxResetTime(Long.MIN_VALUE))
        assertEquals("tomorrow", UserMessages.formatApproxResetTime(0L))
        assertEquals("tomorrow", UserMessages.formatApproxResetTime(-5000L))

        val pacific = ZoneId.of("America/Los_Angeles")
        val dhaka = ZoneId.of("Asia/Dhaka")
        val resetMs = ZonedDateTime.of(2026, 12, 9, 0, 0, 0, 0, pacific).toInstant().toEpochMilli()
        assertEquals("2:00 PM", UserMessages.formatApproxResetTime(resetMs, dhaka))
    }

    @Test
    fun item0_item7_item18_engineStateRepository_defensiveStartupTrimTo10AndSaveHistoryPersistence() {
        val utc = ZoneId.of("UTC")
        val nowMs = ZonedDateTime.of(2026, 12, 8, 12, 0, 0, 0, utc).toInstant().toEpochMilli()

        // Seed 12 valid history entries (newest first) + 3 corrupted entries
        val historyArr = JSONArray().apply {
            for (i in 12 downTo 1) {
                put(JSONObject().apply {
                    put("ts", nowMs - (13 - i) * 1000L)
                    put("trigger", "?fix")
                    put("pkg", "com.whatsapp")
                    put("orig", "orig $i")
                    put("res", "res $i")
                    put("model", "gemini-3.5-flash-lite")
                })
            }
            put(JSONObject().apply {
                put("ts", "not-a-timestamp")
                put("trigger", "?fix")
            })
            put(JSONObject().apply {
                put("ts", nowMs)
                put("trigger", JSONObject.NULL)
            })
            put("not-an-object")
        }

        val weeklyJson = """
            {
              "2026-12-08": {"?fix": 3, "null": 2, "?bad": "oops"},
              "not-a-date": {"?fix": 10}
            }
        """.trimIndent()

        val prefs = FakeSharedPreferences(
            mapOf(
                "save_history_enabled" to "not-a-boolean", // wrong type -> defaults true
                "key_status_GEMINI" to "CORRUPTED_STATUS",
                "last_replacement" to """{"ts": ${Long.MAX_VALUE}, "trigger": null}""",
                "history_entries" to historyArr.toString(),
                "weekly_usage_buckets" to weeklyJson
            )
        )

        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-key-1234")),
            activeProvider = Provider.GEMINI
        )
        val repo = EngineStateRepository.createWithPrefsForTesting(
            prefs = prefs,
            keyManager = keyManager,
            clockMs = { nowMs },
            zoneId = utc
        )

        val snap = repo.snapshot()
        assertTrue("Wrong-type save_history_enabled must fall back to true", snap.saveHistoryEnabled)
        assertNull("Invalid last_replacement must be discarded", snap.lastSuccessfulReplacement)

        // Item 7: 12 valid persisted entries trimmed to newest 10 on load and saved back trimmed
        assertEquals(10, snap.historyEntries.size)
        assertEquals("orig 12", snap.historyEntries.first().originalPreview)
        assertEquals("orig 3", snap.historyEntries.last().originalPreview)
        val persistedTrimmed = JSONArray(prefs.getString("history_entries", "[]"))
        assertEquals("Trimmed 10-entry history must be persisted back on load", 10, persistedTrimmed.length())

        // Weekly valid entry survived, bad entries discarded
        assertEquals(mapOf("?fix" to 3), snap.weeklyCommandUsageCounts)
        assertTrue(ServiceDiagnostics.snapshot().any { it.contains("STATE_DISCARD") })

        // Item 18: disabling Save History stops appending new entries without erasing existing 10 entries
        repo.setSaveHistoryEnabled(false)
        assertFalse(repo.isSaveHistoryEnabled())
        assertFalse(repo.snapshot().saveHistoryEnabled)
        assertEquals(10, repo.snapshot().historyEntries.size)

        repo.recordSuccessfulReplacement(
            trigger = "?polish",
            packageName = "org.telegram.messenger",
            originalText = "secret draft",
            resultText = "Secret draft.",
            modelUsed = "gemini-3.5-flash-lite",
            providerUsed = Provider.GEMINI
        )

        val afterDisabledSnap = repo.snapshot()
        assertEquals("History must remain untouched when saveHistoryEnabled=false", 10, afterDisabledSnap.historyEntries.size)
        assertEquals("orig 12", afterDisabledSnap.historyEntries.first().originalPreview)
        assertNotNull("lastSuccessfulReplacement still updates when saveHistoryEnabled=false", afterDisabledSnap.lastSuccessfulReplacement)
        assertEquals("?polish", afterDisabledSnap.lastSuccessfulReplacement?.trigger)
        assertEquals(1, afterDisabledSnap.weeklyCommandUsageCounts["?polish"])

        // Re-opening repository from same prefs preserves saveHistoryEnabled=false
        val reopened = EngineStateRepository.createWithPrefsForTesting(
            prefs = prefs,
            keyManager = keyManager,
            clockMs = { nowMs },
            zoneId = utc
        )
        assertFalse(reopened.isSaveHistoryEnabled())
        assertEquals(10, reopened.snapshot().historyEntries.size)

        // Clear history still empties completely
        reopened.clearHistory()
        assertTrue(reopened.snapshot().historyEntries.isEmpty())
    }
}
