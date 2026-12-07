// app/src/test/java/com/abirhasanakib/fixpop/engine/EngineStateAndSetupTest.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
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
    fun ruleB_android13PlusSideload_showsTwoStepsAndEscapeLinkUnlocksStep2() {
        var serviceRunning = false
        val setup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning }
        )

        val initial = setup.currentState()
        assertEquals(2, initial.totalSteps)
        assertTrue(initial.needsRestrictedSettingsStep)
        assertFalse(initial.isSetupComplete)
        assertEquals(listOf(SetupStepId.ALLOW_RESTRICTED_SETTINGS, SetupStepId.ENABLE_ACCESSIBILITY), initial.steps.map { it.id })
        assertEquals("This option isn't on my phone", initial.steps[0].escapeLinkLabel)
        assertTrue(initial.steps[0].isUnlocked)
        assertFalse("Step 2 must be locked until Step 1 resolved", initial.steps[1].isUnlocked)

        // Escape link marks Step 1 not-needed and unlocks Step 2
        val afterEscape = setup.markRestrictedSettingsNotOnPhone()
        assertEquals(RestrictedSettingsResolution.NOT_ON_MY_PHONE, afterEscape.restrictedSettingsResolution)
        assertTrue(afterEscape.steps[0].isCompleted)
        assertTrue(afterEscape.steps[1].isUnlocked)
        assertFalse("Setup is NOT complete until accessibility service is actually running", afterEscape.isSetupComplete)

        // Service actually connects -> setup auto-detects completion!
        serviceRunning = true
        val completed = setup.refresh()
        assertTrue(completed.isAccessibilityRunning)
        assertTrue(completed.isSetupComplete)
        assertTrue(completed.steps[1].isCompleted)
    }

    @Test
    fun ruleB_playStoreInstallOrAndroid12_collapsesAutomaticallyToOneStep() {
        // Android 14 + Play Store -> 1 step
        val playStoreSetup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = false,
            isServiceRunningProvider = { false }
        )
        val playState = playStoreSetup.currentState()
        assertEquals(1, playState.totalSteps)
        assertFalse(playState.needsRestrictedSettingsStep)
        assertEquals(listOf(SetupStepId.ENABLE_ACCESSIBILITY), playState.steps.map { it.id })
        assertTrue(playState.steps[0].isUnlocked)

        // Android 12 (SDK 32) + sideloaded -> 1 step
        val android12Setup = SetupManager.createForTesting(
            sdkInt = 32,
            isSideloaded = true,
            isServiceRunningProvider = { false }
        )
        val a12State = android12Setup.currentState()
        assertEquals(1, a12State.totalSteps)
        assertFalse(a12State.needsRestrictedSettingsStep)
        assertEquals(listOf(SetupStepId.ENABLE_ACCESSIBILITY), a12State.steps.map { it.id })
        assertTrue(a12State.steps[0].isUnlocked)
    }

    @Test
    fun ruleB_setupIsCompleteWhenServiceActuallyRunsRegardlessOfStep1Resolution() {
        var serviceRunning = false
        val setup = SetupManager.createForTesting(
            sdkInt = 34,
            isSideloaded = true,
            isServiceRunningProvider = { serviceRunning }
        )
        // Step 1 still PENDING, user somehow enabled Accessibility directly -> setup MUST be complete!
        assertEquals(RestrictedSettingsResolution.PENDING, setup.currentState().restrictedSettingsResolution)
        serviceRunning = true
        val state = setup.refresh()
        assertTrue(state.isSetupComplete)
        assertTrue(state.steps.all { it.isCompleted })
        // Verify Display/Overlay and Battery are NEVER in setup steps
        assertEquals(setOf(SetupStepId.ALLOW_RESTRICTED_SETTINGS, SetupStepId.ENABLE_ACCESSIBILITY), SetupStepId.entries.toSet())
    }
}
