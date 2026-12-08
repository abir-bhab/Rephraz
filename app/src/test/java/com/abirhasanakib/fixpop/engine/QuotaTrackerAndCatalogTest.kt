// app/src/test/java/com/abirhasanakib/fixpop/engine/QuotaTrackerAndCatalogTest.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QuotaTrackerAndCatalogTest {

    private val pacific = ZoneId.of("America/Los_Angeles")

    @Test
    fun quotaTracker_countsPerModelAndExposesKnownLimitsOrNullForUnknown() {
        var nowMs = ZonedDateTime.of(2026, 12, 6, 10, 0, 0, 0, pacific).toInstant().toEpochMilli()
        val tracker = QuotaTracker.createForTesting(clockMs = { nowMs })

        tracker.recordRequest("gemini-3.5-flash-lite")
        tracker.recordRequest("gemini-3.5-flash-lite")
        tracker.recordRequest("gemini-3.5-flash")
        tracker.recordRequest("my-custom-unknown-model")

        val lite = tracker.getModelQuota("gemini-3.5-flash-lite")
        assertEquals(2, lite.todayCount)
        assertEquals(1000, lite.dailyLimit)
        assertFalse(lite.isExhausted)
        assertNull(lite.exhaustedUntilMs)

        val flash = tracker.getModelQuota("gemini-3.5-flash")
        assertEquals(1, flash.todayCount)
        assertEquals(250, flash.dailyLimit)

        val unknown = tracker.getModelQuota("my-custom-unknown-model")
        assertEquals(1, unknown.todayCount)
        assertNull("Unknown model must have null dailyLimit (count only, no total)", unknown.dailyLimit)
    }

    @Test
    fun quotaTracker_resetsCountsAndExhaustionAtPacificMidnightBoundary() {
        // 2026-12-06 23:59:30 PST (30 seconds before Pacific midnight)
        var nowMs = ZonedDateTime.of(2026, 12, 6, 23, 59, 30, 0, pacific).toInstant().toEpochMilli()
        val expectedResetMs = ZonedDateTime.of(2026, 12, 7, 0, 0, 0, 0, pacific).toInstant().toEpochMilli()
        val tracker = QuotaTracker.createForTesting(clockMs = { nowMs })

        tracker.recordRequest("gemini-3.5-flash-lite")
        val resetAt = tracker.markExhausted("gemini-3.5-flash-lite")
        assertEquals(expectedResetMs, resetAt)
        assertTrue(tracker.isExhausted("gemini-3.5-flash-lite"))
        assertEquals(1, tracker.getModelQuota("gemini-3.5-flash-lite").todayCount)

        // Advance 31 seconds -> 2026-12-07 00:00:01 PST (past Pacific midnight!)
        nowMs += 31_000L
        assertFalse("Exhaustion must clear after Pacific midnight", tracker.isExhausted("gemini-3.5-flash-lite"))
        val afterReset = tracker.getModelQuota("gemini-3.5-flash-lite")
        assertEquals(0, afterReset.todayCount)
        assertNull(afterReset.exhaustedUntilMs)
    }

    @Test
    fun quotaTracker_handlesPacificDaylightSavingTransitionAccurately() {
        // 2026-03-08 is US DST spring-forward date in America/Los_Angeles (23-hour day)
        val beforeMidnight = ZonedDateTime.of(2026, 3, 8, 12, 0, 0, 0, pacific).toInstant().toEpochMilli()
        val expectedMidnight = ZonedDateTime.of(2026, 3, 9, 0, 0, 0, 0, pacific).toInstant().toEpochMilli()
        assertEquals(expectedMidnight, QuotaTracker.nextPacificMidnightEpochMs(beforeMidnight))
    }

    @Test
    fun parseGoogleModelsResponse_filtersTextGenerateContentModelsAndClassifies() {
        val sampleJson = """
            {
              "models": [
                {
                  "name": "models/gemini-3.5-flash-lite",
                  "displayName": "Gemini 3.5 Flash-Lite",
                  "supportedGenerationMethods": ["generateContent", "countTokens"]
                },
                {
                  "name": "models/gemini-2.5-flash",
                  "displayName": "Gemini 2.5 Flash",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-3.5-pro",
                  "displayName": "Gemini 3.5 Pro",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemma-3-27b-it",
                  "displayName": "Gemma 3 27B",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/text-embedding-004",
                  "displayName": "Text Embedding",
                  "supportedGenerationMethods": ["embedContent"]
                },
                {
                  "name": "models/gemini-2.5-flash-image-generation",
                  "displayName": "Image Gen",
                  "supportedGenerationMethods": ["generateContent"]
                },
                {
                  "name": "models/gemini-99-custom-lite",
                  "displayName": "Future Lite",
                  "supportedGenerationMethods": ["generateContent"]
                }
              ]
            }
        """.trimIndent()

        val parsed = ModelCatalog.parseGoogleModelsResponse(sampleJson)
        val ids = parsed.map { it.id }

        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash", "gemini-3.5-pro", "gemma-3-27b-it", "gemini-99-custom-lite"),
            ids
        )
        assertEquals(ModelClass.LITE, parsed.first { it.id == "gemini-3.5-flash-lite" }.modelClass)
        assertEquals(1000, parsed.first { it.id == "gemini-3.5-flash-lite" }.dailyFreeLimit)
        assertTrue(parsed.first { it.id == "gemini-3.5-flash-lite" }.supportsThinkingControl)

        assertEquals(
            "gemini-2.5-flash must classify as FLASH (not LITE via substring 'mini' in 'gemini')",
            ModelClass.FLASH,
            parsed.first { it.id == "gemini-2.5-flash" }.modelClass
        )
        assertEquals(
            "gemini-3.5-pro must classify as PRO (not LITE via substring 'mini' in 'gemini')",
            ModelClass.PRO,
            parsed.first { it.id == "gemini-3.5-pro" }.modelClass
        )
        assertEquals(
            "gpt-4o-mini must still classify as LITE",
            ModelClass.LITE,
            ModelCatalog.classifyModel("gpt-4o-mini", Provider.OPENAI).modelClass
        )

        val gemma = parsed.first { it.id == "gemma-3-27b-it" }
        assertEquals(ModelClass.GEMMA, gemma.modelClass)
        assertFalse("Gemma must not send thinkingConfig", gemma.supportsThinkingControl)

        val futureUnknown = parsed.first { it.id == "gemini-99-custom-lite" }
        assertEquals(ModelClass.LITE, futureUnknown.modelClass)
        assertNull("Unknown fetched model must have null daily limit", futureUnknown.dailyFreeLimit)
    }

    @Test
    fun fallbackOrder_fastModeStartsWithGemini35FlashLiteThenOtherLiteThenFlashThenGemma() {
        val order = ModelCatalog.fallbackOrderFor(Provider.GEMINI, SpeedMode.FAST)
        assertEquals(ModelCatalog.DEFAULT_GEMINI_MODEL, order.first().id)

        val classes = order.map { it.modelClass }
        val lastLite = classes.indexOfLast { it == ModelClass.LITE }
        val firstFlash = classes.indexOfFirst { it == ModelClass.FLASH }
        val lastFlash = classes.indexOfLast { it == ModelClass.FLASH }
        val firstGemma = classes.indexOfFirst { it == ModelClass.GEMMA }

        assertTrue("Lite models must precede Flash models: $classes", lastLite in 0 until firstFlash)
        assertTrue("Flash models must precede Gemma models: $classes", lastFlash in 0 until firstGemma)
        assertFalse("Fast fallback chain should not include Pro when Lite/Flash/Gemma exist", ModelClass.PRO in classes)

        val balancedFirst = ModelCatalog.defaultModelFor(Provider.GEMINI, SpeedMode.BALANCED)
        assertEquals(ModelClass.FLASH, balancedFirst.modelClass)

        val qualityFirst = ModelCatalog.defaultModelFor(Provider.GEMINI, SpeedMode.QUALITY)
        assertEquals(ModelClass.PRO, qualityFirst.modelClass)
        assertNotNull(qualityFirst.dailyFreeLimit)
        assertEquals("gemini-3.5-pro", qualityFirst.id)
        assertEquals(0, qualityFirst.dailyFreeLimit)
    }

    @Test
    fun modelFamily_classifiesGemini3_Gemini25_Legacy_Gemma_AndOtherAccurately() {
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-3.5-flash-lite", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-3.5-flash", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-3.8-flash", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-3.5-pro", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-4.0-flash", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-flash-latest", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_3, ModelCatalog.modelFamily("gemini-pro-latest", Provider.GEMINI))

        assertEquals(ModelFamily.GEMINI_2_5, ModelCatalog.modelFamily("gemini-2.5-flash", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_2_5, ModelCatalog.modelFamily("gemini-2.5-flash-lite", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_2_5, ModelCatalog.modelFamily("gemini-2.5-pro", Provider.GEMINI))

        assertEquals(ModelFamily.GEMINI_LEGACY, ModelCatalog.modelFamily("gemini-2.0-flash", Provider.GEMINI))
        assertEquals(ModelFamily.GEMINI_LEGACY, ModelCatalog.modelFamily("gemini-1.5-pro", Provider.GEMINI))

        assertEquals(ModelFamily.GEMMA, ModelCatalog.modelFamily("gemma-3-27b-it", Provider.GEMINI))
        assertEquals(ModelFamily.GEMMA, ModelCatalog.modelFamily("gemma-3-12b-it", Provider.GEMINI))

        assertEquals(ModelFamily.OTHER, ModelCatalog.modelFamily("llama-3.1-8b-instant", Provider.GROQ))
        assertEquals(ModelFamily.OTHER, ModelCatalog.modelFamily("gpt-4o", Provider.OPENAI))
    }

    @Test
    fun builtInOfflineGeminiCatalog_is3xFirst_excludesDead25Models_andFastFallbackOrderIsExact() {
        val builtIn = ModelCatalog.builtInModels(Provider.GEMINI)
        val ids = builtIn.map { it.id }

        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.5-flash",
                "gemini-3.8-flash",
                "gemini-3.5-pro",
                "gemini-3.1-pro",
                "gemma-3-27b-it",
                "gemma-3-12b-it"
            ),
            ids
        )
        assertFalse("Built-in offline catalog must NOT include dead 2.5 models", ids.any { it.startsWith("gemini-2.5") })

        assertEquals(250, ModelCatalog.knownDailyLimit("gemini-3.8-flash"))
        assertEquals(250, ModelCatalog.knownDailyLimit("gemini-3.6-flash"))
        assertEquals(0, ModelCatalog.knownDailyLimit("gemini-3.5-pro"))
        assertEquals(0, ModelCatalog.knownDailyLimit("gemini-3.1-pro"))
        assertEquals(0, ModelCatalog.knownDailyLimit("gemini-2.5-pro"))
        assertNull(ModelCatalog.knownDailyLimit("gemini-99-unknown"))

        val fastChain = ModelCatalog.fallbackOrderFor(Provider.GEMINI, SpeedMode.FAST).map { it.id }
        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.5-flash",
                "gemini-3.8-flash",
                "gemma-3-27b-it",
                "gemma-3-12b-it"
            ),
            fastChain
        )
    }

    @Test
    fun quotaTracker_unavailableModelsAreIsolatedPerKeyAndPersistAcrossPacificMidnight() {
        var nowMs = ZonedDateTime.of(2026, 12, 6, 23, 59, 30, 0, pacific).toInstant().toEpochMilli()
        val tracker = QuotaTracker.createForTesting(clockMs = { nowMs })
        val keyFpA = com.abirhasanakib.fixpop.data.secure.KeyManager.keyFingerprint("test-gemini-key-AAAA")
        val keyFpB = com.abirhasanakib.fixpop.data.secure.KeyManager.keyFingerprint("test-gemini-key-BBBB")

        tracker.markUnavailableForKey(keyFpA, "gemini-3.5-flash-lite")
        tracker.markUnavailableForKey(keyFpA, "models/gemini-2.5-flash")

        assertTrue(tracker.isUnavailableForKey(keyFpA, "gemini-3.5-flash-lite"))
        assertTrue(tracker.isUnavailableForKey(keyFpA, "gemini-2.5-flash"))
        assertEquals(setOf("gemini-3.5-flash-lite", "gemini-2.5-flash"), tracker.getUnavailableModelsForKey(keyFpA))
        assertEquals(setOf("gemini-3.5-flash-lite", "gemini-2.5-flash"), tracker.unavailableState.value[keyFpA])

        // Key B must remain unaffected
        assertFalse(tracker.isUnavailableForKey(keyFpB, "gemini-3.5-flash-lite"))
        assertTrue(tracker.getUnavailableModelsForKey(keyFpB).isEmpty())

        // Cross Pacific midnight: daily counts reset, but per-key unavailable persists!
        tracker.recordRequest("gemini-3.5-flash")
        nowMs += 60_000L
        assertEquals(0, tracker.getModelQuota("gemini-3.5-flash").todayCount)
        assertTrue(
            "Model unavailability must persist across Pacific midnight",
            tracker.isUnavailableForKey(keyFpA, "gemini-3.5-flash-lite")
        )

        // Explicit clear removes only key A
        tracker.clearUnavailableForKey(keyFpA)
        assertFalse(tracker.isUnavailableForKey(keyFpA, "gemini-3.5-flash-lite"))
        assertTrue(tracker.getUnavailableModelsForKey(keyFpA).isEmpty())
    }

    @Test
    fun modelPreferences_resolvePlan_excludesUnavailableInAuto_respectsPin_andSetsThinkingOffOnlyForGemini25() {
        val prefs = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            fetchedModels = mapOf(
                Provider.GEMINI to listOf(
                    ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemini-2.5-flash-lite", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemini-3.5-flash", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemma-3-27b-it", Provider.GEMINI)
                )
            )
        )

        // Auto mode excludes unavailable models and sets thinkingOff=true ONLY on GEMINI_2_5
        val autoPlan = prefs.resolvePlan(
            provider = Provider.GEMINI,
            unavailableModels = setOf("gemini-3.5-flash-lite")
        )
        assertFalse(autoPlan.isPinned)
        assertEquals(
            listOf("gemini-2.5-flash-lite", "gemini-3.5-flash", "gemma-3-27b-it"),
            autoPlan.candidates.map { it.modelId }
        )
        assertTrue(autoPlan.candidates.first { it.modelId == "gemini-2.5-flash-lite" }.thinkingOff)
        assertFalse(autoPlan.candidates.first { it.modelId == "gemini-3.5-flash" }.thinkingOff)
        assertFalse(autoPlan.candidates.first { it.modelId == "gemma-3-27b-it" }.thinkingOff)

        // Pinned mode keeps pinned model FIRST (pinned=true) and appends ranked Auto fallbacks behind it (Item 3)
        prefs.setPinnedModel(Provider.GEMINI, "gemini-3.5-flash-lite")
        val pinnedPlan = prefs.resolvePlan(
            provider = Provider.GEMINI,
            unavailableModels = setOf("gemini-3.5-flash-lite")
        )
        assertTrue(pinnedPlan.isPinned)
        assertEquals("gemini-3.5-flash-lite", pinnedPlan.primaryModelId)
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash-lite", "gemini-3.5-flash", "gemma-3-27b-it"),
            pinnedPlan.candidates.map { it.modelId }
        )
        assertTrue(pinnedPlan.candidates.first().pinned)
        assertTrue(pinnedPlan.candidates.drop(1).all { !it.pinned })
        assertFalse(pinnedPlan.candidates.first().thinkingOff)

        // updateFetchedModels drops models marked unavailable
        prefs.setPinnedModel(Provider.GEMINI, null)
        prefs.updateFetchedModels(
            provider = Provider.GEMINI,
            models = listOf(
                ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
                ModelCatalog.classifyModel("gemini-3.5-flash", Provider.GEMINI),
                ModelCatalog.classifyModel("gemini-3.8-flash", Provider.GEMINI)
            ),
            dropUnavailable = setOf("gemini-3.5-flash-lite")
        )
        assertEquals(
            listOf("gemini-3.5-flash", "gemini-3.8-flash"),
            prefs.getAvailableModels(Provider.GEMINI).map { it.id }
        )
    }

    @Test
    fun items1And2_gemini3ThinkingLevelAndSpeedModeCarriedWithoutClassSwitching() {
        // Pro vs Flash/Flash-Lite thinkingLevel mappings across all 3 speed modes
        assertEquals("low", ModelCatalog.gemini3ThinkingLevel(SpeedMode.FAST, "gemini-3.5-pro"))
        assertEquals("medium", ModelCatalog.gemini3ThinkingLevel(SpeedMode.BALANCED, "gemini-3.5-pro"))
        assertEquals("high", ModelCatalog.gemini3ThinkingLevel(SpeedMode.QUALITY, "gemini-3.5-pro"))
        assertEquals("minimal", ModelCatalog.gemini3ThinkingLevel(SpeedMode.FAST, "gemini-3.5-flash-lite"))
        assertEquals("low", ModelCatalog.gemini3ThinkingLevel(SpeedMode.BALANCED, "gemini-3.5-flash-lite"))
        assertEquals("high", ModelCatalog.gemini3ThinkingLevel(SpeedMode.QUALITY, "gemini-3.5-flash-lite"))
        assertEquals("minimal", ModelCatalog.gemini3ThinkingLevel(SpeedMode.FAST, "gemini-3.5-flash"))
        assertEquals("low", ModelCatalog.gemini3ThinkingLevel(SpeedMode.BALANCED, "gemini-3.5-flash"))
        assertEquals("high", ModelCatalog.gemini3ThinkingLevel(SpeedMode.QUALITY, "gemini-3.5-flash"))

        // Auto mode does NOT switch model class to simulate speed modes; every candidate carries active speedMode
        val prefs = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val fastPlan = prefs.resolvePlan(Provider.GEMINI)
        prefs.setSpeedMode(SpeedMode.BALANCED)
        val balancedPlan = prefs.resolvePlan(Provider.GEMINI)
        prefs.setSpeedMode(SpeedMode.QUALITY)
        val qualityPlan = prefs.resolvePlan(Provider.GEMINI)

        assertEquals(fastPlan.primaryModelId, balancedPlan.primaryModelId)
        assertEquals(fastPlan.primaryModelId, qualityPlan.primaryModelId)
        assertTrue(fastPlan.candidates.all { it.speedMode == SpeedMode.FAST })
        assertTrue(balancedPlan.candidates.all { it.speedMode == SpeedMode.BALANCED })
        assertTrue(qualityPlan.candidates.all { it.speedMode == SpeedMode.QUALITY })

        // Pinned mode ALSO carries active speedMode (modes are NOT disabled when pinned)
        prefs.setPinnedModel(Provider.GEMINI, "gemini-2.5-flash")
        prefs.setSpeedMode(SpeedMode.FAST)
        val pinnedFast = prefs.resolvePlan(Provider.GEMINI)
        assertEquals(SpeedMode.FAST, pinnedFast.candidates.first().speedMode)
        assertTrue(pinnedFast.candidates.first().thinkingOff)

        prefs.setSpeedMode(SpeedMode.QUALITY)
        val pinnedQuality = prefs.resolvePlan(Provider.GEMINI)
        assertEquals(SpeedMode.QUALITY, pinnedQuality.candidates.first().speedMode)
        assertFalse("Gemini 2.5 QUALITY must omit thinkingBudget (thinkingOff=false)", pinnedQuality.candidates.first().thinkingOff)
    }

    @Test
    fun item9_autoModelNeverShortcutsToPin_andRanksAdaptivelyByReliabilitySpeedAndQuota() {
        val pool = listOf(
            ModelCatalog.classifyModel("alpha-text-model", Provider.OPENAI),
            ModelCatalog.classifyModel("beta-text-model", Provider.OPENAI),
            ModelCatalog.classifyModel("gamma-text-model", Provider.OPENAI)
        )
        val tracker = QuotaTracker.createForTesting()
        val prefs = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.OPENAI to "gamma-text-model"),
            fetchedModels = mapOf(Provider.OPENAI to pool)
        )

        // Cold start: preserves install's catalog order and NEVER returns pinned model shortcut
        assertEquals("alpha-text-model", prefs.getAutoModel(Provider.OPENAI, tracker))
        assertEquals("gamma-text-model", prefs.getEffectiveModel(Provider.OPENAI, tracker))

        // Speed adaptation: both healthy, beta is much faster -> beta wins
        repeat(3) { tracker.recordSuccess("alpha-text-model", latencyMs = 4500L) }
        repeat(3) { tracker.recordSuccess("beta-text-model", latencyMs = 350L) }
        assertEquals("beta-text-model", prefs.getAutoModel(Provider.OPENAI, tracker))

        // Consecutive failure demotes beta -> healthy alpha wins
        tracker.recordFailure("beta-text-model", ModelFailureKind.SERVER_BUSY)
        assertEquals("alpha-text-model", prefs.getAutoModel(Provider.OPENAI, tracker))

        // Exhaustion demotes alpha -> healthy gamma wins
        tracker.markExhausted("alpha-text-model")
        assertEquals("gamma-text-model", prefs.getAutoModel(Provider.OPENAI, tracker))

        // 404 unavailable excludes gamma -> remaining healthy/degraded model selected
        val after404 = prefs.getAutoModel(Provider.OPENAI, tracker, unavailableModels = setOf("gamma-text-model"))
        assertEquals("beta-text-model", after404)
    }

    @Test
    fun item9_item12_healthStatsAndAutoRankingAreIsolatedPerKeyFingerprint() {
        val fpA = com.abirhasanakib.fixpop.data.secure.KeyManager.keyFingerprint("test-gemini-key-A-1111")
        val fpB = com.abirhasanakib.fixpop.data.secure.KeyManager.keyFingerprint("test-gemini-key-B-2222")
        val tracker = QuotaTracker.createForTesting()
        val prefs = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)

        // Under key A: 3.5-flash-lite fails (404), gemma-3-27b-it succeeds twice
        tracker.markUnavailableForKey(fpA, "gemini-3.5-flash-lite")
        tracker.recordFailure("gemini-3.5-flash-lite", ModelFailureKind.MODEL_GONE, keyFingerprint = fpA)
        tracker.recordSuccess("gemma-3-27b-it", latencyMs = 450L, keyFingerprint = fpA)
        tracker.recordSuccess("gemma-3-27b-it", latencyMs = 420L, keyFingerprint = fpA)

        // Key A sees gemma-3-27b-it ranked #1 (proven healthy + fast)
        val unavailA = tracker.getUnavailableModelsForKey(fpA)
        assertEquals("gemma-3-27b-it", prefs.getAutoModel(Provider.GEMINI, tracker, unavailA, fpA))
        assertEquals(1, tracker.getModelHealth("gemini-3.5-flash-lite", fpA).consecutiveFailures)
        assertEquals(2, tracker.getModelHealth("gemma-3-27b-it", fpA).totalSuccesses)

        // Key B starts completely fresh: 0 failures on 3.5-flash-lite, 0 successes on gemma -> picks 3.5-flash-lite!
        val unavailB = tracker.getUnavailableModelsForKey(fpB)
        assertEquals(0, tracker.getModelHealth("gemini-3.5-flash-lite", fpB).totalFailures)
        assertEquals(0, tracker.getModelHealth("gemma-3-27b-it", fpB).totalSuccesses)
        assertEquals(
            "Key B must NOT inherit Key A's health stats or model preference",
            "gemini-3.5-flash-lite",
            prefs.getAutoModel(Provider.GEMINI, tracker, unavailB, fpB)
        )
        assertEquals(
            "gemini-3.5-flash-lite",
            prefs.resolvePlan(Provider.GEMINI, unavailableModels = unavailB, quotaTracker = tracker, keyFingerprint = fpB).primaryModelId
        )

        // Global bucket (keyFingerprint = null) also remains isolated from key A
        assertEquals(0, tracker.getModelHealth("gemini-3.5-flash-lite").totalFailures)
        assertEquals(0, tracker.getModelHealth("gemma-3-27b-it").totalSuccesses)
    }

    @Test
    fun item10_triggerPrefixSanitizationAndPersistence() {
        val prefs = ModelPreferences.createForTesting()
        assertEquals("?", prefs.getTriggerPrefix())
        assertEquals("?", prefs.triggerPrefixFlow.value)

        assertEquals("!", prefs.setTriggerPrefix("!"))
        assertEquals("!", prefs.getTriggerPrefix())
        assertEquals("!", prefs.triggerPrefixFlow.value)

        assertEquals("::", prefs.setTriggerPrefix(" :: "))
        assertEquals("::", prefs.getTriggerPrefix())

        // Invalid inputs rejected -> default "?"
        assertEquals("?", prefs.setTriggerPrefix(""))
        assertEquals("?", prefs.setTriggerPrefix("   "))
        assertEquals("?", prefs.setTriggerPrefix("a"))
        assertEquals("?", prefs.setTriggerPrefix("1"))
        assertEquals("?", prefs.setTriggerPrefix("?a"))
        assertEquals("?", prefs.setTriggerPrefix("???"))
        assertEquals("?", prefs.setTriggerPrefix("null"))
    }

    @Test
    fun item12_honestCountsTextModelFilterAndFailureReasonCaptions() {
        var nowMs = ZonedDateTime.of(2026, 12, 8, 23, 59, 30, 0, pacific).toInstant().toEpochMilli()
        val tracker = QuotaTracker.createForTesting(clockMs = { nowMs })

        // Attempt fails -> todayCount=1, successCount=0, failedCount=1, lastFailureKind=UNSUPPORTED_MODEL_TYPE
        tracker.recordRequest("canopylabs/orpheus-v1-english")
        tracker.recordFailure("canopylabs/orpheus-v1-english", ModelFailureKind.UNSUPPORTED_MODEL_TYPE)
        val failedInfo = tracker.getModelQuota("canopylabs/orpheus-v1-english")
        assertEquals(1, failedInfo.todayCount)
        assertEquals(0, failedInfo.successCount)
        assertEquals(1, failedInfo.failedCount)
        assertEquals(ModelFailureKind.UNSUPPORTED_MODEL_TYPE, failedInfo.lastFailureKind)

        // Working model: 2 attempts, 1 failure then 1 success -> successCount=1, failedCount=1, lastFailureKind cleared
        tracker.recordRequest("gemini-3.5-flash-lite")
        tracker.recordFailure("gemini-3.5-flash-lite", ModelFailureKind.SERVER_BUSY)
        tracker.recordRequest("gemini-3.5-flash-lite")
        tracker.recordSuccess("gemini-3.5-flash-lite", latencyMs = 600L)
        val workedInfo = tracker.getModelQuota("gemini-3.5-flash-lite")
        assertEquals(2, workedInfo.todayCount)
        assertEquals(1, workedInfo.successCount)
        assertEquals(1, workedInfo.failedCount)
        assertNull("Success must clear lastFailureKind", workedInfo.lastFailureKind)

        // Pacific midnight resets daily counts & failure kinds
        nowMs += 40_000L
        val afterMidnight = tracker.getModelQuota("gemini-3.5-flash-lite")
        assertEquals(0, afterMidnight.todayCount)
        assertEquals(0, afterMidnight.successCount)
        assertEquals(0, afterMidnight.failedCount)
        assertNull(afterMidnight.lastFailureKind)

        // Non-text models excluded across providers
        val nonTextModels = listOf(
            "canopylabs/orpheus-v1-english",
            "whisper-large-v3-turbo",
            "playai-tts",
            "kokoro-82m",
            "suno/bark-small",
            "gemini-2.5-flash-preview-tts",
            "stt-en-v1",
            "audio-transcribe-001",
            "speech-to-text-v2",
            "imagen-3.0-generate-002",
            "veo-2.0-generate-001",
            "dall-e-3",
            "text-embedding-3-small",
            "omni-moderation-latest",
            "cohere-rerank-v3",
            "lyria-realtime-exp",
            "music-gen-1",
            "gpt-4o-realtime-preview",
            "gemini-live-2.5-flash",
            "gemini-2.5-flash-native-audio",
            "aqa",
            "",
            "null"
        )
        for (modelId in nonTextModels) {
            assertFalse("Must exclude non-text model: $modelId", ModelCatalog.isTextGenerationModel(modelId, Provider.GROQ))
            assertFalse("Must exclude non-text model: $modelId", ModelCatalog.isTextGenerationModel(modelId, Provider.GEMINI))
        }

        // Valid text models accepted
        val validTextModels = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.5-pro",
            "gemma-3-27b-it",
            "llama-3.1-8b-instant",
            "llama-3.3-70b-versatile",
            "gpt-4o-mini",
            "qwen2.5:7b"
        )
        for (modelId in validTextModels) {
            assertTrue("Must accept text model: $modelId", ModelCatalog.isTextGenerationModel(modelId, Provider.OPENAI))
        }

        // OpenAI parser filters out orpheus, playai, whisper, kokoro, and null IDs
        val openAiJson = """
            {
              "data": [
                {"id": "canopylabs/orpheus-v1-english"},
                {"id": "playai-tts"},
                {"id": "whisper-large-v3"},
                {"id": null},
                {"id": "llama-3.1-8b-instant"}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf("llama-3.1-8b-instant"),
            ModelCatalog.parseOpenAiModelsResponse(openAiJson, Provider.GROQ).map { it.id }
        )

        // Plain-language failure reason captions for every ModelFailureKind
        assertEquals("Can't process text (wrong model type)", UserMessages.failureReasonCaption(ModelFailureKind.UNSUPPORTED_MODEL_TYPE, ""))
        assertEquals("Model gone (404)", UserMessages.failureReasonCaption(ModelFailureKind.MODEL_GONE, ""))
        assertEquals("Quota over · resets ~2:00 PM", UserMessages.failureReasonCaption(ModelFailureKind.QUOTA_OVER, "2:00 PM"))
        assertEquals("Server busy (503 / timeout)", UserMessages.failureReasonCaption(ModelFailureKind.SERVER_BUSY, ""))
        assertEquals("Can't reach the server", UserMessages.failureReasonCaption(ModelFailureKind.SERVER_UNREACHABLE, ""))
        assertTrue(UserMessages.failureReasonCaption(ModelFailureKind.RATE_LIMITED, "").isNotBlank())
        assertTrue(UserMessages.failureReasonCaption(ModelFailureKind.AUTH_ERROR, "").isNotBlank())
        assertTrue(UserMessages.failureReasonCaption(ModelFailureKind.OTHER, "").isNotBlank())
        assertEquals("Already looks good — nothing to change", UserMessages.ALREADY_LOOKS_GOOD)
        assertEquals("Auto-switched · pinned model unavailable", UserMessages.PINNED_FALLBACK_CAPTION)
        assertEquals("Type some text before ?fix first.", UserMessages.emptyTriggerPayload("?fix"))
    }

    @Test
    fun item6_modelListSupports35PlusModels_caseInsensitiveFilter_andScreenHasNoTake8OrNestedScroll() {
        val thirtyFiveModels = (1..35).map { idx ->
            val id = if (idx == 33) "gemma-3-27b-it" else "gemini-3.$idx-flash-model"
            val name = if (idx == 33) "Gemma 3 27B Instruct" else "Gemini 3.$idx Flash Variant"
            ModelCatalog.classifyModel(id, Provider.GEMINI, displayName = name)
        }
        val keyManager = com.abirhasanakib.fixpop.data.secure.KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-key-3333")),
            activeProvider = Provider.GEMINI
        )
        val modelPreferences = ModelPreferences.createForTesting(
            fetchedModels = mapOf(Provider.GEMINI to thirtyFiveModels)
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val client = com.abirhasanakib.fixpop.data.network.AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences
        )
        val viewModel = com.abirhasanakib.fixpop.ui.viewmodel.KeyManagerViewModel(
            keyManager = keyManager,
            modelPreferences = modelPreferences,
            quotaTracker = quotaTracker,
            aiProviderClient = client
        )

        // All 35 models must be returned with zero truncation (no .take(8))
        val allVisible = viewModel.filteredModelsFor(Provider.GEMINI)
        assertEquals("All 35 fetched models must be reachable", 35, allVisible.size)
        assertEquals("gemini-3.35-flash-model", allVisible.last().id)

        // Case-insensitive search by id and displayName
        viewModel.updateModelSearchQuery("GEMMA")
        val gemmaMatches = viewModel.filteredModelsFor(Provider.GEMINI)
        assertEquals(listOf("gemma-3-27b-it"), gemmaMatches.map { it.id })

        viewModel.updateModelSearchQuery("3.35")
        val lastModelMatches = viewModel.filteredModelsFor(Provider.GEMINI)
        assertEquals(listOf("gemini-3.35-flash-model"), lastModelMatches.map { it.id })

        viewModel.clearModelSearchQuery()
        assertEquals(35, viewModel.filteredModelsFor(Provider.GEMINI).size)

        // Verify per-key unavailable lookup in ViewModel
        val keyFp = keyManager.getActiveKeyFingerprint(Provider.GEMINI)!!
        quotaTracker.markUnavailableForKey(keyFp, "gemini-3.35-flash-model")
        assertTrue(viewModel.isModelUnavailable(Provider.GEMINI, "gemini-3.35-flash-model"))
        assertFalse(viewModel.isModelUnavailable(Provider.GEMINI, "gemma-3-27b-it"))

        // Source-level contract guard: KeysScreen.kt must NOT have .take(8) or outer verticalScroll
        val screenFile = listOf(
            java.io.File("src/main/java/com/abirhasanakib/fixpop/ui/screen/KeysScreen.kt"),
            java.io.File("app/src/main/java/com/abirhasanakib/fixpop/ui/screen/KeysScreen.kt")
        ).first { it.exists() }
        val screenSource = screenFile.readText()
        assertFalse("KeysScreen.kt must NOT contain .take(8)", screenSource.contains(".take(8)"))
        assertFalse("KeysScreen.kt must NOT use outer verticalScroll", screenSource.contains("verticalScroll("))
        assertTrue("KeysScreen.kt must use LazyColumn", screenSource.contains("LazyColumn("))
    }
}
