// app/src/test/java/com/swiftslate/engine/QuotaTrackerAndCatalogTest.kt
package com.swiftslate.engine

import com.swiftslate.data.secure.KeyManager.Provider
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
    }
}
