// app/src/test/java/com/abirhasanakib/rephraz/engine/EngineStateAndSetupTest.kt
package com.abirhasanakib.rephraz.engine

import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class EngineStateAndSetupTest {

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
    }

    // ──────────────────────────────────────────────
    // P3: Key clarity — single store, last4 only, never "built-in"
    // ──────────────────────────────────────────────

    @Test
    fun p3_keyClarity_diagnosticsShowsUserKeyLast4OnlyNeverFullKeyNeverBuiltIn() {
        val fullKey = "dummy-secret-api-key-9x8y"
        val keyManager = KeyManager.createForTesting(activeProvider = Provider.GEMINI)
        val repo = EngineStateRepository.createForTesting(keyManager = keyManager)

        // Before adding key
        assertEquals("GEMINI no key", keyManager.formatProviderDiagnosticsSummary())
        assertEquals("no key", repo.snapshot().keySourceLabel)
        assertNull(repo.snapshot().activeKeyLast4)
        assertEquals(KeyStatus.NONE, repo.snapshot().keyStatus)

        // Add key through the single KeyManager store -> EngineState & ServiceDiagnostics sync immediately
        keyManager.addKey(Provider.GEMINI, fullKey)

        val snap = repo.snapshot()
        assertEquals("9x8y", snap.activeKeyLast4)
        assertEquals("user key (…9x8y)", snap.keySourceLabel)
        assertEquals(KeyStatus.UNVERIFIED, snap.keyStatus)

        val report = ServiceDiagnostics.exportReport()
        assertTrue("Diagnostics must state user key (…last4): $report", report.contains("GEMINI user key (…9x8y)"))
        assertFalse("Full key must NEVER appear in diagnostics", report.contains(fullKey))
        assertFalse("Word 'built-in' must NEVER appear in diagnostics", report.contains("built-in", ignoreCase = true))
    }

    // ──────────────────────────────────────────────
    // P6: Unified EngineStateSnapshot
    // ──────────────────────────────────────────────

    @Test
    fun p6_engineStateSnapshot_tracksServiceKeysQuotasHistoryLastReplacementAndWeeklyUsage() {
        val utc = ZoneId.of("UTC")
        var nowMs = ZonedDateTime.of(2026, 12, 1, 12, 0, 0, 0, utc).toInstant().toEpochMilli()

        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-4321")),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting(clockMs = { nowMs })
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        var serviceRunning = false
        val setupManager = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning }
        )
        val repo = EngineStateRepository.createForTesting(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            setupManager = setupManager,
            clockMs = { nowMs },
            zoneId = utc
        )

        // Day 1: record 2 commands
        repo.recordSuccessfulReplacement("?fix", "com.whatsapp", "helo", "Hello", "gemini-3.5-flash-lite", Provider.GEMINI)
        repo.recordSuccessfulReplacement("?imp", "com.whatsapp", "bad", "Better", "gemini-3.5-flash-lite", Provider.GEMINI)
        quotaTracker.recordRequest("gemini-3.5-flash-lite")
        quotaTracker.recordRequest("gemini-3.5-flash-lite")
        repo.recordKeyValidationResult(Provider.GEMINI, isValid = true)

        serviceRunning = true
        val snapDay1 = repo.refreshSystemChecks(
            isAccessibilityEnabled = true,
            isAccessibilityRunning = true,
            isBatteryOptimizationExempt = true
        )

        assertTrue(snapDay1.isServiceRunning)
        assertEquals(Provider.GEMINI, snapDay1.activeProvider)
        assertEquals(KeyStatus.WORKING, snapDay1.keyStatus)
        assertEquals("4321", snapDay1.activeKeyLast4)
        assertEquals(2, snapDay1.todayModelQuotas["gemini-3.5-flash-lite"]?.todayCount)
        assertEquals("com.whatsapp", snapDay1.lastSuccessfulReplacement?.packageName)
        assertEquals("?imp", snapDay1.lastSuccessfulReplacement?.trigger)
        assertTrue(snapDay1.systemsCheck.isAccessibilityRunning)
        assertTrue(snapDay1.systemsCheck.isBatteryOptimizationExempt)
        assertTrue(snapDay1.systemsCheck.isKeyValidPerLastTest)
        assertEquals(2, snapDay1.historyEntries.size)
        assertEquals("?imp", snapDay1.historyEntries.first().trigger) // newest first
        assertEquals(mapOf("?fix" to 1, "?imp" to 1), snapDay1.weeklyCommandUsageCounts)

        // Advance 8 days -> Day 1 weekly counts expire!
        nowMs = ZonedDateTime.of(2026, 12, 9, 12, 0, 0, 0, utc).toInstant().toEpochMilli()
        repo.recordSuccessfulReplacement("?fix", "org.telegram.messenger", "yo", "Hello", "gemini-3.5-flash-lite", Provider.GEMINI)
        val snapDay9 = repo.snapshot()
        assertEquals(mapOf("?fix" to 1), snapDay9.weeklyCommandUsageCounts)
        assertEquals("org.telegram.messenger", snapDay9.lastSuccessfulReplacement?.packageName)

        // Auth invalid updates keyStatus -> INVALID and systemsCheck.isKeyValidPerLastTest -> false
        repo.recordKeyValidationResult(Provider.GEMINI, isValid = false)
        assertEquals(KeyStatus.INVALID, repo.snapshot().keyStatus)
        assertFalse(repo.snapshot().systemsCheck.isKeyValidPerLastTest)
    }

    // ──────────────────────────────────────────────
    // P9 + Rule B: Adaptive 2-step Guided Setup
    // ──────────────────────────────────────────────

    @Test
    fun ruleB_android13PlusSideload_showsThreeStepsStrictRestrictedProofAndBattery() {
        var serviceRunning = false
        var batteryUnrestricted = false
        val setup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning },
            isBatteryUnrestrictedProvider = { batteryUnrestricted }
        )

        val initial = setup.currentState()
        assertEquals(3, initial.totalSteps)
        assertTrue(initial.needsRestrictedSettingsStep)
        assertFalse(initial.isSetupComplete)
        assertFalse(initial.isBatteryUnrestricted)
        assertEquals(
            listOf(
                SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                SetupStepId.ENABLE_ACCESSIBILITY,
                SetupStepId.BATTERY_UNRESTRICTED
            ),
            initial.steps.map { it.id }
        )
        assertEquals("This option isn't on my phone", initial.steps[0].escapeLinkLabel)
        assertTrue(initial.steps[0].isUnlocked)
        assertFalse("Restricted settings must NEVER be green-checked before proven", initial.steps[0].isCompleted)
        assertFalse("Step 2 must be locked until Step 1 action or escape", initial.steps[1].isUnlocked)
        assertFalse("Battery step must start pending", initial.steps[2].isCompleted)

        // Opening App Settings unlocks Step 2, but NEVER falsely marks Restricted Settings completed!
        val afterOpened = setup.markRestrictedSettingsOpened()
        assertEquals(RestrictedSettingsResolution.OPENED_SETTINGS, afterOpened.restrictedSettingsResolution)
        assertFalse("Opening settings must NOT show false green check for Restricted settings", afterOpened.steps[0].isCompleted)
        assertTrue("Opening settings unlocks Step 2", afterOpened.steps[1].isUnlocked)

        // Escape link unlocks Step 2, still never falsely marks Restricted Settings completed
        val afterEscape = setup.markRestrictedSettingsNotOnPhone()
        assertEquals(RestrictedSettingsResolution.NOT_ON_MY_PHONE, afterEscape.restrictedSettingsResolution)
        assertFalse("Escape link must NOT show false green check", afterEscape.steps[0].isCompleted)
        assertTrue(afterEscape.steps[1].isUnlocked)
        assertFalse("Setup is NOT complete until accessibility service is actually running", afterEscape.isSetupComplete)

        // Service actually connects -> proves Restricted Settings allowed AND completes Accessibility,
        // but setup is NOT complete until Battery No restrictions (step 3) is ALSO proven (Item 15)!
        serviceRunning = true
        val completed = setup.refresh()
        assertTrue(completed.isAccessibilityRunning)
        assertFalse("Setup must NOT be complete while battery step 3 is still pending", completed.isSetupComplete)
        assertTrue("Proven allowed once Accessibility is running", completed.steps[0].isCompleted)
        assertTrue(completed.steps[1].isCompleted)
        assertFalse("Battery still pending until PowerManager proves unrestricted", completed.steps[2].isCompleted)

        // Battery unrestricted signal -> completes Step 3 and marks setup complete!
        batteryUnrestricted = true
        val allDone = setup.refresh()
        assertTrue(allDone.isBatteryUnrestricted)
        assertTrue(allDone.steps[2].isCompleted)
        assertTrue("Setup becomes complete only after all 3 steps including battery are proven", allDone.isSetupComplete)
    }

    @Test
    fun ruleB_playStoreInstallOrAndroid12_collapsesAutomaticallyToTwoSteps() {
        // Android 14 + Play Store -> 2 steps (Accessibility + Battery)
        val playStoreSetup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = false,
            isServiceRunningProvider = { false }
        )
        val playState = playStoreSetup.currentState()
        assertEquals(2, playState.totalSteps)
        assertFalse(playState.needsRestrictedSettingsStep)
        assertEquals(
            listOf(SetupStepId.ENABLE_ACCESSIBILITY, SetupStepId.BATTERY_UNRESTRICTED),
            playState.steps.map { it.id }
        )
        assertTrue(playState.steps[0].isUnlocked)

        // Android 12 (SDK 32) + sideloaded -> 2 steps (Accessibility + Battery)
        val android12Setup = SetupManager.createForTesting(
            sdkInt = 32,
            isSideloaded = true,
            isServiceRunningProvider = { false }
        )
        val a12State = android12Setup.currentState()
        assertEquals(2, a12State.totalSteps)
        assertFalse(a12State.needsRestrictedSettingsStep)
        assertEquals(
            listOf(SetupStepId.ENABLE_ACCESSIBILITY, SetupStepId.BATTERY_UNRESTRICTED),
            a12State.steps.map { it.id }
        )
        assertTrue(a12State.steps[0].isUnlocked)
    }

    @Test
    fun ruleB_setupIsCompleteWhenServiceActuallyRunsRegardlessOfStep1Resolution() {
        var serviceRunning = false
        val setup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning },
            isBatteryUnrestrictedProvider = { true }
        )
        // Step 1 still PENDING, user somehow enabled Accessibility directly -> setup MUST be complete!
        assertEquals(RestrictedSettingsResolution.PENDING, setup.currentState().restrictedSettingsResolution)
        serviceRunning = true
        val state = setup.refresh()
        assertTrue(state.isSetupComplete)
        assertTrue(state.steps.all { it.isCompleted })
        assertEquals(
            setOf(
                SetupStepId.ALLOW_RESTRICTED_SETTINGS,
                SetupStepId.ENABLE_ACCESSIBILITY,
                SetupStepId.BATTERY_UNRESTRICTED
            ),
            SetupStepId.entries.toSet()
        )
    }

    // ──────────────────────────────────────────────
    // D1: ReplacementHistoryEntry.speedMode recording & backwards-compatible serialization
    // ──────────────────────────────────────────────

    @Test
    fun d1_historyEntry_recordsActiveSpeedModeForAiAndNullForStatic() {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-4321")),
            activeProvider = Provider.GEMINI
        )
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.BALANCED)
        val repo = EngineStateRepository.createForTesting(
            keyManager = keyManager,
            modelPreferences = modelPreferences
        )

        repo.recordSuccessfulReplacement(
            trigger = "?polish",
            packageName = "com.whatsapp",
            originalText = "hi there",
            resultText = "Hello there.",
            modelUsed = "gemini-3.5-flash",
            providerUsed = Provider.GEMINI
        )
        modelPreferences.setSpeedMode(SpeedMode.QUALITY)
        repo.recordSuccessfulReplacement(
            trigger = "?formal",
            packageName = "com.google.android.gm",
            originalText = "yo",
            resultText = "Dear Sir,",
            modelUsed = "gemini-3.5-pro",
            providerUsed = Provider.GEMINI
        )
        repo.recordSuccessfulReplacement(
            trigger = "?sig",
            packageName = "com.google.android.gm",
            originalText = "?sig",
            resultText = "Best regards,",
            modelUsed = null,
            providerUsed = null
        )

        val entries = repo.snapshot().historyEntries
        assertEquals(3, entries.size)
        assertEquals("?sig", entries[0].trigger)
        assertNull("Static snippet should have null speedMode", entries[0].speedMode)
        assertEquals("?formal", entries[1].trigger)
        assertEquals(SpeedMode.QUALITY, entries[1].speedMode)
        assertEquals("?polish", entries[2].trigger)
        assertEquals(SpeedMode.BALANCED, entries[2].speedMode)
    }

    @Test
    fun d1_historySerialization_roundTripsNewEntriesAndHandlesLegacyNullMissingSpeedMode() {
        val newEntries = listOf(
            ReplacementHistoryEntry(
                timestampMs = 1_700_000_000_000L,
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalPreview = "helo wrld",
                resultPreview = "Hello world",
                modelUsed = "gemini-3.5-flash-lite",
                providerUsed = "GEMINI",
                speedMode = SpeedMode.FAST
            ),
            ReplacementHistoryEntry(
                timestampMs = 1_700_000_005_000L,
                trigger = "?sig",
                packageName = "com.whatsapp",
                originalPreview = "?sig",
                resultPreview = "Best,",
                modelUsed = null,
                providerUsed = null,
                speedMode = null
            )
        )

        val serialized = EngineStateRepository.serializeHistoryEntries(newEntries)
        val roundTripped = EngineStateRepository.deserializeHistoryEntries(serialized)
        assertEquals(newEntries, roundTripped)

        // Legacy persisted JSON without speedMode field, with explicit null, and with empty string
        val legacyJson = """
            [
              {
                "ts": 1700000000000,
                "trigger": "?fix",
                "pkg": "com.whatsapp",
                "orig": "old text",
                "res": "Fixed text",
                "model": "gemini-3.5-flash-lite",
                "provider": "GEMINI"
              },
              {
                "ts": 1700000001000,
                "trigger": "?polish",
                "pkg": "com.whatsapp",
                "orig": "rough",
                "res": "Polished",
                "speedMode": null
              },
              {
                "ts": 1700000002000,
                "trigger": "?formal",
                "pkg": "com.whatsapp",
                "orig": "hey",
                "res": "Hello",
                "speedMode": ""
              },
              {
                "ts": 1700000003000,
                "trigger": "?imp",
                "pkg": "com.whatsapp",
                "orig": "ok",
                "res": "Great",
                "speedMode": "BALANCED"
              }
            ]
        """.trimIndent()

        val deserialized = EngineStateRepository.deserializeHistoryEntries(legacyJson)
        assertEquals(4, deserialized.size)
        assertNull("Missing speedMode must deserialize to null", deserialized[0].speedMode)
        assertEquals("?fix", deserialized[0].trigger)
        assertNull("Null speedMode must deserialize to null", deserialized[1].speedMode)
        assertNull("Empty speedMode must deserialize to null", deserialized[2].speedMode)
        assertEquals(SpeedMode.BALANCED, deserialized[3].speedMode)
    }

    @Test
    fun manualModelSelectionAndTriggerPrefixOnSnapshot() {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-key-1111")),
            activeProvider = Provider.GEMINI
        )
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.GEMINI to "gemma-3-27b-it")
        )
        val repo = EngineStateRepository.createForTesting(
            keyManager = keyManager,
            modelPreferences = modelPreferences
        )

        val initial = repo.snapshot()
        assertEquals("gemma-3-27b-it", initial.pinnedModel)
        assertEquals("gemma-3-27b-it", initial.effectiveModel)
        assertEquals("?", initial.triggerPrefix)

        // Switching selected model updates effectiveModel on snapshot immediately
        modelPreferences.setSelectedModel(Provider.GEMINI, "gemini-3.5-flash")
        val switchedSnap = repo.refresh()
        assertEquals("gemini-3.5-flash", switchedSnap.pinnedModel)
        assertEquals("gemini-3.5-flash", switchedSnap.effectiveModel)

        // Clearing explicit selection resolves back to provider starter default
        modelPreferences.setPinnedModel(Provider.GEMINI, null)
        val defaultSnap = repo.refresh()
        assertNull(defaultSnap.pinnedModel)
        assertEquals(ModelCatalog.DEFAULT_GEMINI_MODEL, defaultSnap.effectiveModel)

        // Changing trigger prefix refreshes snapshot
        modelPreferences.setTriggerPrefix("!")
        assertEquals("!", repo.refresh().triggerPrefix)
    }

    @Test
    fun item7_item18_historyCapsAt10NewestFirst_andSaveHistoryToggleDoesNotEraseExisting() {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-key-2222")),
            activeProvider = Provider.GEMINI
        )
        val repo = EngineStateRepository.createForTesting(keyManager = keyManager)

        for (i in 1..11) {
            repo.recordSuccessfulReplacement(
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalText = "msg $i",
                resultText = "Msg $i.",
                modelUsed = "gemini-3.5-flash-lite",
                providerUsed = Provider.GEMINI
            )
        }

        val snap = repo.snapshot()
        assertEquals(10, snap.historyEntries.size)
        assertEquals("msg 11", snap.historyEntries.first().originalPreview)
        assertEquals("msg 2", snap.historyEntries.last().originalPreview)

        // Toggle Save History OFF: keeps existing 10 entries, stops recording 12th
        repo.setSaveHistoryEnabled(false)
        repo.recordSuccessfulReplacement(
            trigger = "?polish",
            packageName = "com.whatsapp",
            originalText = "msg 12",
            resultText = "Msg 12.",
            modelUsed = "gemini-3.5-flash-lite",
            providerUsed = Provider.GEMINI
        )
        val snapOff = repo.snapshot()
        assertFalse(snapOff.saveHistoryEnabled)
        assertEquals(10, snapOff.historyEntries.size)
        assertEquals("msg 11", snapOff.historyEntries.first().originalPreview)
        assertEquals("?polish", snapOff.lastSuccessfulReplacement?.trigger)

        // Clear History empties completely
        repo.clearHistory()
        assertTrue(repo.snapshot().historyEntries.isEmpty())
    }
}
