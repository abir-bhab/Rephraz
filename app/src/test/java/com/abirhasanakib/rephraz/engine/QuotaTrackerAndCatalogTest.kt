// app/src/test/java/com/abirhasanakib/rephraz/engine/QuotaTrackerAndCatalogTest.kt
package com.abirhasanakib.rephraz.engine

import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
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
    fun starterDefaults_matchPerProviderContractAndOllamaHasNoShippedCloudDefault() {
        assertEquals("gemini-3.5-flash-lite", ModelCatalog.DEFAULT_GEMINI_MODEL)
        assertEquals("allam-2-7b", ModelCatalog.DEFAULT_GROQ_MODEL)
        assertEquals("gpt-4.1-mini", ModelCatalog.DEFAULT_OPENAI_CLOUD_MODEL)
        assertEquals("gemini-3.5-flash-lite", ModelCatalog.starterDefaultFor(Provider.GEMINI))
        assertEquals("allam-2-7b", ModelCatalog.starterDefaultFor(Provider.GROQ))
        assertEquals("gpt-4.1-mini", ModelCatalog.starterDefaultFor(Provider.OPENAI, "https://api.openai.com/v1"))
        assertNull(
            "Local Ollama must have no shipped cloud starter default",
            ModelCatalog.starterDefaultFor(Provider.OPENAI, "http://localhost:11434/v1")
        )
        assertNull(ModelCatalog.starterDefaultFor(Provider.OPENAI, null))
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
    fun builtInOfflineGeminiCatalog_is3xFirst_andExcludesDead25Models() {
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
    }

    @Test
    fun quotaTracker_unavailableModelsAreIsolatedPerKeyAndPersistAcrossPacificMidnight() {
        var nowMs = ZonedDateTime.of(2026, 12, 6, 23, 59, 30, 0, pacific).toInstant().toEpochMilli()
        val tracker = QuotaTracker.createForTesting(clockMs = { nowMs })
        val keyFpA = com.abirhasanakib.rephraz.data.secure.KeyManager.keyFingerprint("test-gemini-key-AAAA")
        val keyFpB = com.abirhasanakib.rephraz.data.secure.KeyManager.keyFingerprint("test-gemini-key-BBBB")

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
    fun modelPreferences_resolvePlan_singleModelOnly_respectsPerCommandPinAndSetsThinkingOffOnlyForGemini25() {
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

        // Starter default: EXACTLY 1 candidate, pinned=false, Gemini 3 does not set thinkingOff
        val defaultPlan = prefs.resolvePlan(provider = Provider.GEMINI)
        assertFalse(defaultPlan.isPinned)
        assertEquals(listOf("gemini-3.5-flash-lite"), defaultPlan.candidates.map { it.modelId })
        assertFalse(defaultPlan.candidates.first().pinned)
        assertFalse(defaultPlan.candidates.first().thinkingOff)

        // Selected Gemini 2.5 -> EXACTLY 1 candidate, thinkingOff=true on FAST
        prefs.setSelectedModel(Provider.GEMINI, "gemini-2.5-flash-lite")
        val g25Plan = prefs.resolvePlan(provider = Provider.GEMINI)
        assertFalse(g25Plan.isPinned)
        assertEquals(listOf("gemini-2.5-flash-lite"), g25Plan.candidates.map { it.modelId })
        assertTrue(g25Plan.candidates.first().thinkingOff)

        // Selected Gemma -> EXACTLY 1 candidate, thinkingOff=false
        prefs.setSelectedModel(Provider.GEMINI, "gemma-3-27b-it")
        val gemmaPlan = prefs.resolvePlan(provider = Provider.GEMINI)
        assertEquals(listOf("gemma-3-27b-it"), gemmaPlan.candidates.map { it.modelId })
        assertFalse(gemmaPlan.candidates.first().thinkingOff)

        // Per-command pin -> EXACTLY 1 candidate, pinned=true
        prefs.setCommandOverride("?debug", CommandModelOverride(explicitModelId = "gemini-3.5-pro", thinkingOff = false))
        val pinPlan = prefs.resolvePlan(provider = Provider.GEMINI, trigger = "?debug")
        assertTrue(pinPlan.isPinned)
        assertEquals(listOf("gemini-3.5-pro"), pinPlan.candidates.map { it.modelId })
        assertTrue(pinPlan.candidates.first().pinned)

        // updateFetchedModels drops models marked unavailable for the active key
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

        // Speed modes adjust thinking level on the starter/selected model WITHOUT switching models
        val prefs = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val fastPlan = prefs.resolvePlan(Provider.GEMINI)
        prefs.setSpeedMode(SpeedMode.BALANCED)
        val balancedPlan = prefs.resolvePlan(Provider.GEMINI)
        prefs.setSpeedMode(SpeedMode.QUALITY)
        val qualityPlan = prefs.resolvePlan(Provider.GEMINI)

        assertEquals(fastPlan.primaryModelId, balancedPlan.primaryModelId)
        assertEquals(fastPlan.primaryModelId, qualityPlan.primaryModelId)
        assertEquals(1, fastPlan.candidates.size)
        assertTrue(fastPlan.candidates.all { it.speedMode == SpeedMode.FAST })
        assertTrue(balancedPlan.candidates.all { it.speedMode == SpeedMode.BALANCED })
        assertTrue(qualityPlan.candidates.all { it.speedMode == SpeedMode.QUALITY })

        // Selected Gemini 2.5 ALSO carries active speedMode (modes are NOT disabled when selected)
        prefs.setSelectedModel(Provider.GEMINI, "gemini-2.5-flash")
        prefs.setSpeedMode(SpeedMode.FAST)
        val selectedFast = prefs.resolvePlan(Provider.GEMINI)
        assertEquals(SpeedMode.FAST, selectedFast.candidates.first().speedMode)
        assertTrue(selectedFast.candidates.first().thinkingOff)

        prefs.setSpeedMode(SpeedMode.QUALITY)
        val selectedQuality = prefs.resolvePlan(Provider.GEMINI)
        assertEquals(SpeedMode.QUALITY, selectedQuality.candidates.first().speedMode)
        assertFalse("Gemini 2.5 QUALITY must omit thinkingBudget (thinkingOff=false)", selectedQuality.candidates.first().thinkingOff)
    }

    @Test
    fun quotaAndHealthHistory_areDisplayOnly_neverChangeSelectedModel() {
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

        // Heavy failures, latency differences, and exhaustion recorded in QuotaTracker
        repeat(5) { tracker.recordSuccess("beta-text-model", latencyMs = 200L) }
        repeat(5) { tracker.recordFailure("gamma-text-model", ModelFailureKind.SERVER_BUSY) }
        tracker.markExhausted("gamma-text-model")

        // Model selection NEVER changes automatically based on quota/health history
        assertEquals("gamma-text-model", prefs.getSelectedModel(Provider.OPENAI))
        assertEquals("gamma-text-model", prefs.getEffectiveModel(Provider.OPENAI))
        assertEquals(listOf("gamma-text-model"), prefs.resolvePlan(Provider.OPENAI).candidates.map { it.modelId })
    }

    @Test
    fun healthStatsAndUnavailableModels_areIsolatedPerKeyFingerprint() {
        val fpA = com.abirhasanakib.rephraz.data.secure.KeyManager.keyFingerprint("test-gemini-key-A-1111")
        val fpB = com.abirhasanakib.rephraz.data.secure.KeyManager.keyFingerprint("test-gemini-key-B-2222")
        val tracker = QuotaTracker.createForTesting()

        // Under key A: 3.5-flash-lite fails (404), gemma-3-27b-it succeeds twice
        tracker.markUnavailableForKey(fpA, "gemini-3.5-flash-lite")
        tracker.recordFailure("gemini-3.5-flash-lite", ModelFailureKind.MODEL_GONE, keyFingerprint = fpA)
        tracker.recordSuccess("gemma-3-27b-it", latencyMs = 450L, keyFingerprint = fpA)
        tracker.recordSuccess("gemma-3-27b-it", latencyMs = 420L, keyFingerprint = fpA)

        assertEquals(setOf("gemini-3.5-flash-lite"), tracker.getUnavailableModelsForKey(fpA))
        assertEquals(1, tracker.getModelHealth("gemini-3.5-flash-lite", fpA).consecutiveFailures)
        assertEquals(2, tracker.getModelHealth("gemma-3-27b-it", fpA).totalSuccesses)

        // Key B starts completely fresh
        assertTrue(tracker.getUnavailableModelsForKey(fpB).isEmpty())
        assertEquals(0, tracker.getModelHealth("gemini-3.5-flash-lite", fpB).totalFailures)
        assertEquals(0, tracker.getModelHealth("gemma-3-27b-it", fpB).totalSuccesses)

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

        // Non-text models excluded across providers (including gemini-2.5-flash-image / Nano Banana)
        val nonTextModels = listOf(
            "gemini-2.5-flash-image",
            "gemini-2.5-flash-image-preview",
            "gemini-3-pro-image-preview",
            "nano-banana-pro-preview",
            "gpt-image-1",
            "sora-2",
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
            "allam-2-7b",
            "llama-3.1-8b-instant",
            "llama-3.3-70b-versatile",
            "gpt-4.1-mini",
            "gpt-4o-mini",
            "qwen2.5:7b"
        )
        for (modelId in validTextModels) {
            assertTrue("Must accept text model: $modelId", ModelCatalog.isTextGenerationModel(modelId, Provider.OPENAI))
        }

        // OpenAI parser filters out orpheus, playai, whisper, kokoro, gpt-image-1, and null IDs
        val openAiJson = """
            {
              "data": [
                {"id": "canopylabs/orpheus-v1-english"},
                {"id": "playai-tts"},
                {"id": "whisper-large-v3"},
                {"id": "gpt-image-1"},
                {"id": null},
                {"id": "llama-3.1-8b-instant"}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf("llama-3.1-8b-instant"),
            ModelCatalog.parseOpenAiModelsResponse(openAiJson, Provider.GROQ).map { it.id }
        )

        // Plain-language failure reason captions for every ModelFailureKind (including NO_CREDITS)
        assertEquals("OpenAI key has no credits", UserMessages.failureReasonCaption(ModelFailureKind.NO_CREDITS, "", Provider.OPENAI))
        assertEquals("Gemini key has no credits", UserMessages.failureReasonCaption(ModelFailureKind.NO_CREDITS, "", Provider.GEMINI))
        assertEquals("Groq key has no credits", UserMessages.failureReasonCaption(ModelFailureKind.NO_CREDITS, "", Provider.GROQ))
        assertEquals("API key has no credits", UserMessages.failureReasonCaption(ModelFailureKind.NO_CREDITS, ""))
        assertEquals("Can't process text (wrong model type)", UserMessages.failureReasonCaption(ModelFailureKind.UNSUPPORTED_MODEL_TYPE, ""))
        assertEquals("Model gone (404)", UserMessages.failureReasonCaption(ModelFailureKind.MODEL_GONE, ""))
        assertEquals("Quota over · resets ~2:00 PM", UserMessages.failureReasonCaption(ModelFailureKind.QUOTA_OVER, "2:00 PM"))
        assertEquals("Server busy (503 / timeout)", UserMessages.failureReasonCaption(ModelFailureKind.SERVER_BUSY, ""))
        assertEquals("Can't reach the server", UserMessages.failureReasonCaption(ModelFailureKind.SERVER_UNREACHABLE, ""))
        assertEquals("Too many requests — wait a moment", UserMessages.failureReasonCaption(ModelFailureKind.RATE_LIMITED, ""))
        assertTrue(UserMessages.failureReasonCaption(ModelFailureKind.AUTH_ERROR, "").isNotBlank())
        assertTrue(UserMessages.failureReasonCaption(ModelFailureKind.OTHER, "").isNotBlank())
        assertEquals("Already looks good — nothing to change", UserMessages.ALREADY_LOOKS_GOOD)
        assertEquals("Type some text before ?fix first.", UserMessages.emptyTriggerPayload("?fix"))
    }

    @Test
    fun item6_modelListSupports35PlusModels_caseInsensitiveFilter_andScreenHasNoTake8OrNestedScroll() {
        val thirtyFiveModels = (1..35).map { idx ->
            val id = if (idx == 33) "gemma-3-27b-it" else "gemini-3.$idx-flash-model"
            val name = if (idx == 33) "Gemma 3 27B Instruct" else "Gemini 3.$idx Flash Variant"
            ModelCatalog.classifyModel(id, Provider.GEMINI, displayName = name)
        }
        val keyManager = com.abirhasanakib.rephraz.data.secure.KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-key-3333")),
            activeProvider = Provider.GEMINI
        )
        val modelPreferences = ModelPreferences.createForTesting(
            fetchedModels = mapOf(Provider.GEMINI to thirtyFiveModels)
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val client = com.abirhasanakib.rephraz.data.network.AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences
        )
        val viewModel = com.abirhasanakib.rephraz.ui.viewmodel.KeyManagerViewModel(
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
            java.io.File("src/main/java/com/abirhasanakib/rephraz/ui/screen/KeysScreen.kt"),
            java.io.File("app/src/main/java/com/abirhasanakib/rephraz/ui/screen/KeysScreen.kt")
        ).first { it.exists() }
        val screenSource = screenFile.readText()
        assertFalse("KeysScreen.kt must NOT contain .take(8)", screenSource.contains(".take(8)"))
        assertFalse("KeysScreen.kt must NOT use outer verticalScroll", screenSource.contains("verticalScroll("))
        assertTrue("KeysScreen.kt must use LazyColumn", screenSource.contains("LazyColumn("))
    }
}
