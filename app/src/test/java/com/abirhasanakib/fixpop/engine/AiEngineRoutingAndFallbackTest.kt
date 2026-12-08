// app/src/test/java/com/abirhasanakib/fixpop/engine/AiEngineRoutingAndFallbackTest.kt
package com.abirhasanakib.fixpop.engine

import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.AiErrorKind
import com.abirhasanakib.fixpop.data.network.AiProviderClient
import com.abirhasanakib.fixpop.data.network.AiResult
import com.abirhasanakib.fixpop.data.network.QuotaErrorClassifier
import com.abirhasanakib.fixpop.data.network.RateLimitType
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.service.CommandRegistry
import com.abirhasanakib.fixpop.service.ReplacementCoordinator
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import com.abirhasanakib.fixpop.service.TextFieldPort
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalCoroutinesApi::class)
class AiEngineRoutingAndFallbackTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun geminiSuccessResponse(text: String): MockResponse {
        val body = JSONObject().apply {
            put("candidates", JSONArray().apply {
                put(JSONObject().apply {
                    put("finishReason", "STOP")
                    put("content", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", text))
                        })
                    })
                })
            })
        }.toString()
        return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    }

    private fun openAiSuccessResponse(text: String): MockResponse {
        val body = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().apply {
                    put("message", JSONObject().put("content", text))
                })
            })
        }.toString()
        return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    }

    private fun dailyQuota429Response(modelId: String = "gemini-3.5-flash-lite"): MockResponse {
        val body = """
            {
              "error": {
                "code": 429,
                "message": "You exceeded your current quota, please check your plan and billing details. Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 1000 per day for $modelId",
                "status": "RESOURCE_EXHAUSTED",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                    "violations": [
                      {
                        "quotaMetric": "generativelanguage.googleapis.com/generate_content_free_tier_requests",
                        "quotaId": "GenerateRequestsPerDayPerProjectPerModel-FreeTier"
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        return MockResponse().setResponseCode(429).setBody(body)
    }

    private fun perMinute429Response(): MockResponse {
        val body = """
            {
              "error": {
                "code": 429,
                "message": "Resource has been exhausted (e.g. check quota: requests per minute).",
                "status": "RESOURCE_EXHAUSTED",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                    "violations": [
                      {
                        "quotaMetric": "generativelanguage.googleapis.com/generate_content_free_tier_requests",
                        "quotaId": "GenerateRequestsPerMinutePerProjectPerModel-FreeTier"
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        return MockResponse().setResponseCode(429).setHeader("Retry-After", "2").setBody(body)
    }

    private class RecordingTextFieldPort(
        override val packageName: String = "com.whatsapp"
    ) : TextFieldPort {
        var text: String = ""
        var selectionEnd: Int = 0
        var clipboard: String? = null
        val toasts = mutableListOf<String>()

        fun type(value: String) {
            text = value
            selectionEnd = value.length
        }

        override fun readCurrentTextIfSameTarget(): CharSequence = text
        override fun setTextAndMoveCursorToEnd(newText: String): Boolean {
            text = newText
            selectionEnd = newText.length
            return true
        }

        override fun replaceViaClipboardFallback(newText: String): Boolean {
            text = newText
            selectionEnd = newText.length
            return true
        }

        override fun copyToClipboard(label: String, text: String): Boolean {
            clipboard = text
            return true
        }

        override fun showToast(message: String, longDuration: Boolean) {
            toasts.add(message)
        }
    }

    // ──────────────────────────────────────────────
    // Rule A + P2 + P8: Default model proof across ALL commands end-to-end
    // ──────────────────────────────────────────────

    @Test
    fun ruleA_allProductionCommandsAndAliases_runEndToEndOnDefaultLiteModelWithThinkingOff() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-9876")),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val engineState = EngineStateRepository.createForTesting(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L },
            onKeyValidationResult = { provider, valid -> engineState.recordKeyValidationResult(provider, valid) }
        )

        val jsonFile = listOf(
            File("src/main/assets/FixPop_commands.json"),
            File("app/src/main/assets/FixPop_commands.json")
        ).first { it.exists() }
        val jsonArray = JSONArray(jsonFile.readText())

        val builder = CommandRegistry.Builder()
            .registerLocalTriggers("?undo", "/undo", "?redo", "/redo", "?cut", "/cut")
            .register("?short", AiCommand.SHORTEN.instruction, isAi = true, isBuiltInAi = true)
            .register("?op", AiCommand.OPT.instruction, isAi = true, isBuiltInAi = true)
            .register("?hum", AiCommand.HUMAN.instruction, isAi = true, isBuiltInAi = true)

        val allTriggers = linkedSetOf("?short", "?op", "?hum")
        for (cmd in AiCommand.entries) {
            builder.register(cmd.trigger, cmd.instruction, isAi = true, isBuiltInAi = true)
            allTriggers.add(cmd.trigger.lowercase())
        }
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val trigger = obj.getString("trigger").trim()
            val prompt = obj.getString("prompt").trim()
            val isAi = obj.optString("type", "AI").equals("AI", ignoreCase = true)
            builder.register(trigger, prompt, isAi = isAi, isBuiltInAi = isAi)
            if (isAi) allTriggers.add(trigger.lowercase())
        }

        val registry = builder.build()
        var nowMs = 1_000L
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
            onReplacementSuccess = { trig, pkg, orig, res, model, prov ->
                engineState.recordSuccessfulReplacement(trig, pkg, orig, res, model, prov)
            }
        )
        coordinator.updateRegistry(registry)
        val port = RecordingTextFieldPort(packageName = "com.whatsapp")

        // Enqueue 1 response per command
        allTriggers.forEachIndexed { idx, trig ->
            server.enqueue(geminiSuccessResponse("Transformed #$idx for $trig"))
        }

        allTriggers.forEachIndexed { idx, trig ->
            nowMs += 600L
            port.type("sample draft $idx $trig ")
            assertTrue("Failed to dispatch $trig", coordinator.onTextCandidates(listOf(port.text), port))

            // Wait for async Dispatchers.IO round-trip against loopback MockWebServer
            val deadline = System.currentTimeMillis() + 5_000L
            while (coordinator.isReplacing && System.currentTimeMillis() < deadline) {
                delay(5L)
            }
            assertFalse("Coordinator stuck after $trig", coordinator.isReplacing)
            val expectedText = "Transformed #$idx for $trig"
            assertEquals("Output mismatch for $trig", expectedText, port.text)
            assertEquals("Cursor at end for $trig", expectedText.length, port.selectionEnd)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)
            assertNotNull("Expected HTTP request for $trig", recorded)
            assertEquals(
                "Default model must be gemini-3.5-flash-lite for $trig",
                "/v1beta/models/gemini-3.5-flash-lite:generateContent",
                recorded!!.path
            )
            assertEquals("test-gemini-key-9876", recorded.getHeader("x-goog-api-key"))
            assertNull("API key must never be in query string", recorded.requestUrl?.queryParameter("key"))

            val rawBody = recorded.body.readUtf8()
            assertFalse("Gemini 3-class must NEVER send thinkingBudget for $trig", rawBody.contains("thinkingBudget"))
            val bodyJson = JSONObject(rawBody)
            val genConfig = bodyJson.getJSONObject("generationConfig")
            assertEquals(
                "Gemini 3-class FAST mode must send thinkingLevel=minimal for $trig",
                "minimal",
                genConfig.getJSONObject("thinkingConfig").getString("thinkingLevel")
            )
        }

        assertTrue("Expected at least 56 triggers (54 JSON + 3 aliases), got ${allTriggers.size}", allTriggers.size >= 56)
        assertEquals(allTriggers.size, quotaTracker.getModelQuota("gemini-3.5-flash-lite").todayCount)
        assertEquals(allTriggers.size, quotaTracker.getModelQuota("gemini-3.5-flash-lite").successCount)
        assertEquals(0, quotaTracker.getModelQuota("gemini-3.5-flash-lite").failedCount)
        assertEquals(KeyStatus.WORKING, engineState.snapshot().keyStatus)
        assertEquals("9876", engineState.snapshot().activeKeyLast4)
        assertEquals("user key (…9876)", engineState.snapshot().keySourceLabel)
        assertEquals("com.whatsapp", engineState.snapshot().lastSuccessfulReplacement?.packageName)
        assertEquals(allTriggers.size, engineState.snapshot().weeklyCommandUsageCounts.values.sum())
    }

    @Test
    fun ruleA_perCommandOverride_movesOnlyThatCommandToStrongerModel() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-1111"))
        )
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            commandOverrides = mapOf(
                "?debug" to CommandModelOverride(targetClass = ModelClass.PRO, thinkingOff = false)
            )
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )

        server.enqueue(geminiSuccessResponse("Fixed bug"))
        server.enqueue(geminiSuccessResponse("Fixed typo"))

        val debugRes = client.transform("int x = null;", AiCommand.DEBUG)
        val fixRes = client.transform("helo wrld", AiCommand.FIX)

        assertTrue(debugRes is AiResult.Success)
        assertEquals("gemini-3.5-pro", (debugRes as AiResult.Success).modelUsed)
        assertTrue(fixRes is AiResult.Success)
        assertEquals("gemini-3.5-flash-lite", (fixRes as AiResult.Success).modelUsed)

        val debugReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        val fixReq = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemini-3.5-pro:generateContent", debugReq.path)
        val debugRaw = debugReq.body.readUtf8()
        assertFalse("Gemini 3 Pro must never send thinkingBudget", debugRaw.contains("thinkingBudget"))
        assertEquals(
            "Gemini 3 Pro in FAST mode must send thinkingLevel=low",
            "low",
            JSONObject(debugRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel")
        )
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", fixReq.path)
        val fixRaw = fixReq.body.readUtf8()
        assertFalse("Gemini 3.5 Flash-Lite must NEVER send thinkingBudget", fixRaw.contains("thinkingBudget"))
        assertEquals(
            "Gemini 3.5 Flash-Lite in FAST mode must send thinkingLevel=minimal",
            "minimal",
            JSONObject(fixRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel")
        )
    }

    // ──────────────────────────────────────────────
    // P2 + Items 1 & 2: Fetch available models + offline fallback + Speed Modes
    // ──────────────────────────────────────────────

    @Test
    fun p2_fetchAvailableModels_usesGoogleApiAndFallsBackToBuiltInOffline() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-2222"))
        )
        val modelPreferences = ModelPreferences.createForTesting()
        var lastKeyValid: Boolean? = null

        val client = AiProviderClient(
            keyManager = keyManager,
            modelPreferences = modelPreferences,
            geminiModelsListUrl = server.url("/v1beta/models").toString(),
            onKeyValidationResult = { _, valid -> lastKeyValid = valid }
        )

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "models": [
                    {"name": "models/gemini-3.5-flash-lite", "displayName": "3.5 Lite", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-2.5-flash", "displayName": "2.5 Flash", "supportedGenerationMethods": ["generateContent"]}
                  ]
                }
                """.trimIndent()
            )
        )

        val fetched = client.fetchAvailableModels(Provider.GEMINI)
        assertEquals(listOf("gemini-3.5-flash-lite", "gemini-2.5-flash"), fetched.map { it.id })
        assertEquals(true, lastKeyValid)

        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("test-gemini-key-2222", req.getHeader("x-goog-api-key"))
        assertNull(req.requestUrl?.queryParameter("key"))

        // Offline fallback when no fetched models exist yet
        val freshPrefs = ModelPreferences.createForTesting()
        val offlineClient = AiProviderClient(
            keyManager = keyManager,
            modelPreferences = freshPrefs,
            geminiModelsListUrl = server.url("/v1beta/models").toString()
        )
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val offlineModels = offlineClient.fetchAvailableModels(Provider.GEMINI)
        assertTrue("Offline fallback must return built-in list", offlineModels.any { it.id == "gemini-3.5-flash-lite" })
    }

    @Test
    fun p2_speedModesAdjustModelClassAndThinkingConfig() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-3333"))
        )
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val client = AiProviderClient(
            keyManager = keyManager,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )

        repeat(8) { server.enqueue(geminiSuccessResponse("ok $it")) }

        // Items 1 & 2: SpeedModes apply thinkingLevel on the chosen Auto model WITHOUT switching model class
        modelPreferences.setSpeedMode(SpeedMode.FAST)
        val fastRes = client.transform("hello", AiCommand.FIX) as AiResult.Success
        assertEquals("gemini-3.5-flash-lite", fastRes.modelUsed)
        val fastRaw = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertFalse(fastRaw.contains("thinkingBudget"))
        assertEquals("minimal", JSONObject(fastRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))

        modelPreferences.setSpeedMode(SpeedMode.BALANCED)
        val balRes = client.transform("hello", AiCommand.FIX) as AiResult.Success
        assertEquals("gemini-3.5-flash-lite", balRes.modelUsed)
        val balRaw = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertFalse(balRaw.contains("thinkingBudget"))
        assertEquals("low", JSONObject(balRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))

        modelPreferences.setSpeedMode(SpeedMode.QUALITY)
        val qualRes = client.transform("hello", AiCommand.FIX) as AiResult.Success
        assertEquals("gemini-3.5-flash-lite", qualRes.modelUsed)
        val qualRaw = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertFalse(qualRaw.contains("thinkingBudget"))
        assertEquals("high", JSONObject(qualRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))

        // Pinned Gemini 3 Pro also honors all 3 modes without class switching (low / medium / high)
        modelPreferences.setPinnedModel(Provider.GEMINI, "gemini-3.5-pro")
        for ((mode, expectedLevel) in listOf(
            SpeedMode.FAST to "low",
            SpeedMode.BALANCED to "medium",
            SpeedMode.QUALITY to "high"
        )) {
            modelPreferences.setSpeedMode(mode)
            val proRes = client.transform("hello", AiCommand.FIX) as AiResult.Success
            assertEquals("gemini-3.5-pro", proRes.modelUsed)
            val proRaw = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
            assertFalse(proRaw.contains("thinkingBudget"))
            assertEquals(expectedLevel, JSONObject(proRaw).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))
        }

        // Gemini 2.5 on Fast -> thinkingBudget = 0 IS sent; on Quality -> thinkingConfig omitted
        modelPreferences.setPinnedModel(Provider.GEMINI, "gemini-2.5-flash")
        modelPreferences.setSpeedMode(SpeedMode.FAST)
        val g25Fast = client.transform("hello", AiCommand.FIX) as AiResult.Success
        assertEquals("gemini-2.5-flash", g25Fast.modelUsed)
        val g25FastBody = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals(0, g25FastBody.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getInt("thinkingBudget"))

        modelPreferences.setSpeedMode(SpeedMode.QUALITY)
        val g25Qual = client.transform("hello", AiCommand.FIX) as AiResult.Success
        assertEquals("gemini-2.5-flash", g25Qual.modelUsed)
        val g25QualBody = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertFalse(g25QualBody.getJSONObject("generationConfig").has("thinkingConfig"))
    }

    // ──────────────────────────────────────────────
    // P4: Daily-quota 429 vs Per-minute 429 vs Transient 5xx
    // ──────────────────────────────────────────────

    @Test
    fun p4_quotaClassifierDistinguishesDailyVsPerMinute429() {
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                responseBody = """{"error":{"message":"Quota exceeded","details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]}}"""
            )
        )
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                responseBody = """{"error":{"message":"Rate limit reached"}}""",
                retryAfterHeader = "3600"
            )
        )
        assertEquals(
            RateLimitType.PER_MINUTE,
            QuotaErrorClassifier.classify429(
                responseBody = """{"error":{"message":"Requests per minute exceeded","details":[{"violations":[{"quotaId":"GenerateRequestsPerMinutePerProjectPerModel"}]}]}}""",
                retryAfterHeader = "2"
            )
        )
    }

    @Test
    fun p4_perMinute429_retriesAtMostOnceAndThenReturnsRateLimited() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-4444"))
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val backoffCalls = mutableListOf<Int>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )

        // Enqueue 5 per-minute 429s — under Item 3 retry cap (MAX_RETRIES = 2), must stop after 1 initial + 1 retry = 2 HTTP requests
        repeat(5) { server.enqueue(perMinute429Response()) }

        val result = client.transform("hello", AiCommand.FIX)
        assertTrue(result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(AiErrorKind.RATE_LIMITED, err.kind)
        assertEquals(429, err.code)
        assertEquals(UserMessages.RATE_LIMITED, err.userMessage)
        assertEquals(listOf(1), backoffCalls)
        assertEquals("Per-minute 429 must make at most 1 initial + 1 retry = 2 requests", 2, server.requestCount)
        assertFalse("Per-minute 429 must NOT mark model daily-exhausted", quotaTracker.isExhausted("gemini-3.5-flash-lite"))
    }

    // ──────────────────────────────────────────────
    // P1 + P4 + P5 + Item 3: Daily quota fail-fast, auto & pinned fallback, skip exhausted
    // ──────────────────────────────────────────────

    @Test
    fun p1_p4_p5_dailyQuota429_noRetry_marksExhausted_fallsBackOtherLiteToFlashToGemmaAndSkipsExhausted() = runBlocking {
        val pacific = ZoneId.of("America/Los_Angeles")
        val nowMs = ZonedDateTime.of(2026, 12, 6, 15, 0, 0, 0, pacific).toInstant().toEpochMilli()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-5555"))
        )
        val quotaTracker = QuotaTracker.createForTesting(clockMs = { nowMs })
        val customPool = listOf(
            ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-2.5-flash-lite", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-3.5-flash", Provider.GEMINI),
            ModelCatalog.classifyModel("gemma-3-27b-it", Provider.GEMINI)
        )
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            fetchedModels = mapOf(Provider.GEMINI to customPool)
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L },
            clockMs = { nowMs }
        )

        // Call 1: 3.5-flash-lite hits daily 429 (0 retries!) -> 2.5-flash-lite hits daily 429 -> 3.5-flash hits daily 429 -> gemma-3-27b-it succeeds!
        server.enqueue(dailyQuota429Response("gemini-3.5-flash-lite"))
        server.enqueue(dailyQuota429Response("gemini-2.5-flash-lite"))
        server.enqueue(dailyQuota429Response("gemini-3.5-flash"))
        server.enqueue(geminiSuccessResponse("Gemma saved the day"))

        val result1 = client.transform("fix me", AiCommand.FIX)
        assertTrue("Expected Gemma fallback success, got $result1", result1 is AiResult.Success)
        val ok1 = result1 as AiResult.Success
        assertEquals("Gemma saved the day", ok1.text)
        assertEquals("gemma-3-27b-it", ok1.modelUsed)
        assertEquals("gemini-3.5-flash-lite", ok1.switchedFromModel)

        // Verify exact request order and ZERO retries on daily 429 (exactly 4 requests total)
        assertEquals(4, server.requestCount)
        val r1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r3 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r4 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", r1.path)
        assertEquals("/v1beta/models/gemini-2.5-flash-lite:generateContent", r2.path)
        assertEquals("/v1beta/models/gemini-3.5-flash:generateContent", r3.path)
        assertEquals("/v1beta/models/gemma-3-27b-it:generateContent", r4.path)

        // Verify Gemma payload omits thinkingConfig and system_instruction (folds guardrail into user turn)
        val gemmaBody = JSONObject(r4.body.readUtf8())
        assertFalse("Gemma must not receive system_instruction", gemmaBody.has("system_instruction"))
        assertFalse("Gemma must not receive thinkingConfig", gemmaBody.getJSONObject("generationConfig").has("thinkingConfig"))

        // Verify exhausted state persisted locally for the 3 exhausted models
        assertTrue(quotaTracker.isExhausted("gemini-3.5-flash-lite"))
        assertTrue(quotaTracker.isExhausted("gemini-2.5-flash-lite"))
        assertTrue(quotaTracker.isExhausted("gemini-3.5-flash"))
        assertFalse(quotaTracker.isExhausted("gemma-3-27b-it"))

        // Call 2: Must STOP sending to exhausted models — goes STRAIGHT to gemma-3-27b-it in 1 single request!
        server.enqueue(geminiSuccessResponse("Direct to Gemma"))
        val result2 = client.transform("second msg", AiCommand.FIX)
        assertTrue(result2 is AiResult.Success)
        assertEquals("gemma-3-27b-it", (result2 as AiResult.Success).modelUsed)
        assertEquals("Exhausted models must be skipped with 0 HTTP calls", 5, server.requestCount)
        val r5 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemma-3-27b-it:generateContent", r5.path)
    }

    @Test
    fun item3_pinnedModel_fallsBackToAutoOnDailyQuota429_neverHardBlocksAndSkipsExhaustedPin() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.GEMINI to listOf("test-gemini-key-6666"),
                Provider.GROQ to listOf("test-groq-key-7777")
            ),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            pinnedModels = mapOf(Provider.GEMINI to "gemini-2.5-flash")
        )
        val fallbackEvents = mutableListOf<Pair<String, String>>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { 0L },
            onPinnedFallback = { from, to -> fallbackEvents.add(from to to) }
        )

        server.enqueue(dailyQuota429Response("gemini-2.5-flash"))
        server.enqueue(geminiSuccessResponse("Auto rescued dead pin"))

        val first = client.transform("hello", AiCommand.FIX)
        assertTrue("Expected Auto fallback to rescue dead pinned model, got $first", first is AiResult.Success)
        val ok1 = first as AiResult.Success
        assertEquals("Auto rescued dead pin", ok1.text)
        assertEquals("gemini-3.5-flash-lite", ok1.modelUsed)
        assertEquals("gemini-2.5-flash", ok1.switchedFromModel)
        assertTrue("switchedFromPinnedModel must be true", ok1.switchedFromPinnedModel)
        assertEquals(listOf("gemini-2.5-flash" to "gemini-3.5-flash-lite"), fallbackEvents)
        assertEquals("Must fail fast (0 retries on pin) + 1 fallback call = 2 HTTP calls", 2, server.requestCount)
        assertTrue(quotaTracker.isExhausted("gemini-2.5-flash"))

        // Second call while pinned model is still exhausted -> skips pinned model with 0 HTTP calls to it, goes straight to Auto!
        server.enqueue(geminiSuccessResponse("Direct to Auto fallback"))
        val second = client.transform("hello again", AiCommand.FIX)
        assertTrue(second is AiResult.Success)
        val ok2 = second as AiResult.Success
        assertEquals("gemini-3.5-flash-lite", ok2.modelUsed)
        assertTrue(ok2.switchedFromPinnedModel)
        assertEquals("Must skip cached exhausted pinned model and make only 1 HTTP call", 3, server.requestCount)
        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req3 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemini-2.5-flash:generateContent", req1.path)
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", req2.path)
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", req3.path)
    }

    @Test
    fun p5_activeProviderFullyExhausted_fallsBackToOtherProviderWithKeys() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.GEMINI to listOf("test-gemini-key-8888"),
                Provider.GROQ to listOf("test-groq-key-9999")
            ),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val singleGeminiPool = listOf(ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI))
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            fetchedModels = mapOf(Provider.GEMINI to singleGeminiPool)
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { 0L }
        )

        server.enqueue(dailyQuota429Response("gemini-3.5-flash-lite"))
        server.enqueue(openAiSuccessResponse("Handled by Groq fallback"))

        val res = client.transform("hello world", AiCommand.FIX)
        assertTrue("Expected cross-provider fallback to Groq to succeed, got $res", res is AiResult.Success)
        val ok = res as AiResult.Success
        assertEquals("Handled by Groq fallback", ok.text)
        assertEquals(Provider.GROQ, ok.providerUsed)
        assertEquals(ModelCatalog.DEFAULT_GROQ_MODEL, ok.modelUsed)
        assertEquals("gemini-3.5-flash-lite", ok.switchedFromModel)

        val r1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", r1.path)
        assertEquals("/openai/v1/chat/completions", r2.path)
        assertEquals("Bearer test-groq-key-9999", r2.getHeader("Authorization"))
    }

    // ──────────────────────────────────────────────
    // P5: Offline Snippets & local commands work with NO network, NO key, NO AI
    // ──────────────────────────────────────────────

    @Test
    fun p5_offlineSnippetsAndLocalCommands_workWithZeroKeysAndNullClient() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        var clientProviderCalls = 0
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = {
                clientProviderCalls++
                null
            },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        val registry = CommandRegistry.Builder()
            .registerLocalTriggers("?undo", "?redo", "?cut")
            .register("?sig", "Best regards, Abir", isAi = false, fromDatabase = true)
            .register("?email", "abir@example.com", isAi = false, fromDatabase = true)
            .build()
        coordinator.updateRegistry(registry)

        val port = RecordingTextFieldPort()

        // Static snippet 1
        port.type("Thanks, ?sig ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Thanks, Best regards, Abir", port.text)

        // Undo static snippet
        nowMs += 500L
        port.type("${port.text} ?undo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Thanks,", port.text)

        // Redo static snippet
        nowMs += 500L
        port.type("${port.text} ?redo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Thanks, Best regards, Abir", port.text)

        // Cut to clipboard
        nowMs += 500L
        port.type("${port.text} ?cut ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("", port.text)
        assertEquals("Thanks, Best regards, Abir", port.clipboard)

        // Standalone static snippet
        nowMs += 500L
        port.type("?email ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("abir@example.com", port.text)

        assertEquals("Offline snippets and local commands must NEVER touch AI client or network", 0, clientProviderCalls)
        assertEquals(0, server.requestCount)
    }

    // ──────────────────────────────────────────────
    // P7: Plain-language user messages for every failure & fallback
    // ──────────────────────────────────────────────

    @Test
    fun p7_plainLanguageUserMessages_surfaceImmediatelyOnToasts() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val dhakaZone = ZoneId.of("Asia/Dhaka") // UTC+6: 00:00 PST (UTC-8) == 2:00 PM Dhaka!
        val pacific = ZoneId.of("America/Los_Angeles")
        val resetEpochMs = ZonedDateTime.of(2026, 12, 7, 0, 0, 0, 0, pacific).toInstant().toEpochMilli()

        assertEquals(
            "Daily limit reached for gemini-3.5-flash-lite — resets ~2:00 PM. Switched to gemini-2.5-flash-lite.",
            UserMessages.dailyLimitSwitched("gemini-3.5-flash-lite", "gemini-2.5-flash-lite", resetEpochMs, dhakaZone)
        )
        assertEquals(
            "No API key configured — open FixPop to add one.",
            UserMessages.NO_API_KEY
        )
        assertEquals(
            "Network problem — check connection.",
            UserMessages.NETWORK_PROBLEM
        )

        var scriptedResult: AiResult = AiResult.NoKeysConfigured
        val fakeClient = object : com.abirhasanakib.fixpop.data.network.TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult = scriptedResult
        }

        var nowMs = 1_000L
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { fakeClient },
            clockMs = { nowMs },
            mainDispatcher = dispatcher,
            zoneIdProvider = { dhakaZone }
        )
        coordinator.updateRegistry(
            CommandRegistry.Builder().register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true).build()
        )
        val port = RecordingTextFieldPort()

        // 1. No API key
        scriptedResult = AiResult.NoKeysConfigured
        port.type("first text ?fix ")
        coordinator.onTextCandidates(listOf(port.text), port)
        advanceUntilIdle()
        assertEquals(UserMessages.NO_API_KEY, port.toasts.last())

        // 2. Network failure
        nowMs += 3_000L
        scriptedResult = AiResult.Error("Connection failed", code = 0, isTimeout = false, kind = AiErrorKind.NETWORK)
        port.type("second text ?fix ")
        coordinator.onTextCandidates(listOf(port.text), port)
        advanceUntilIdle()
        assertEquals(UserMessages.NETWORK_PROBLEM, port.toasts.last())

        // 3. Daily limit hit -> switched
        nowMs += 3_000L
        scriptedResult = AiResult.Success(
            text = "Third text.",
            modelUsed = "gemini-2.5-flash-lite",
            providerUsed = Provider.GEMINI,
            switchedFromModel = "gemini-3.5-flash-lite",
            exhaustedResetTimeMs = resetEpochMs
        )
        port.type("third text ?fix ")
        coordinator.onTextCandidates(listOf(port.text), port)
        advanceUntilIdle()
        assertEquals(
            "Daily limit reached for gemini-3.5-flash-lite — resets ~2:00 PM. Switched to gemini-2.5-flash-lite.",
            port.toasts.last()
        )

        // 4. Daily limit hit -> pinned
        nowMs += 3_000L
        scriptedResult = AiResult.Error(
            message = "Daily quota exhausted",
            code = 429,
            kind = AiErrorKind.DAILY_QUOTA_EXHAUSTED,
            modelId = "gemini-3.5-flash-lite",
            resetTimeMs = resetEpochMs,
            isPinnedModel = true
        )
        port.type("fourth text ?fix ")
        coordinator.onTextCandidates(listOf(port.text), port)
        advanceUntilIdle()
        assertEquals(
            "Daily limit reached for gemini-3.5-flash-lite — resets ~2:00 PM. Unpin model in FixPop to use fallback.",
            port.toasts.last()
        )
    }

    // ──────────────────────────────────────────────
    // P8: SKIP_REPLACING / SKIP_COOLDOWN spam reduction
    // ──────────────────────────────────────────────

    @Test
    fun p8_skipReplacingAndSkipCooldown_countInHeaderAndLogAtMostOneLinePerEpisodeInMilestones() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val fakeClient = object : com.abirhasanakib.fixpop.data.network.TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult {
                delay(500L)
                return AiResult.Error("Network error", code = 0, kind = AiErrorKind.NETWORK)
            }
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { fakeClient },
            clockMs = { nowMs },
            failureCooldownMs = 5_000L,
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(
            CommandRegistry.Builder().register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true).build()
        )
        val port = RecordingTextFieldPort()

        // Start an AI request that stays in flight
        port.type("busy text ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))

        // Fire 10 duplicate events across several seconds while replacing
        repeat(10) {
            nowMs += 1_200L
            assertFalse(coordinator.onTextCandidates(listOf(port.text), port))
        }

        val replacingMilestones = ServiceDiagnostics.snapshot().count { it.contains("SKIP_REPLACING") }
        assertEquals("At most ONE SKIP_REPLACING milestone per command episode", 1, replacingMilestones)
        assertEquals("Header counter must count all 10 skipped attempts", 10, ServiceDiagnostics.healthSnapshot().skipReplacingCount)
        assertTrue(ServiceDiagnostics.healthSnapshot().formatOneLine().contains("skipRep=10"))

        // Finish request -> fails -> enters cooldown
        advanceUntilIdle()

        // Fire 8 duplicate events during cooldown
        repeat(8) {
            nowMs += 200L
            assertFalse(coordinator.onTextCandidates(listOf(port.text), port))
        }

        val cooldownMilestones = ServiceDiagnostics.snapshot().count { it.contains("SKIP_COOLDOWN") }
        assertEquals("At most ONE SKIP_COOLDOWN milestone per cooldown episode", 1, cooldownMilestones)
        assertEquals("Header counter must count all 8 cooldown skips", 8, ServiceDiagnostics.healthSnapshot().skipCooldownCount)
        assertTrue(ServiceDiagnostics.healthSnapshot().formatOneLine().contains("skipCd=8"))
    }

    // ──────────────────────────────────────────────
    // Item 5: HTTP 404 Model-Unavailable handling (per-key persistence, 3.x-first chain, pin, catalog refresh, limit-0)
    // ──────────────────────────────────────────────

    private fun modelNotFound404Response(modelId: String): MockResponse {
        val body = """
            {
              "error": {
                "code": 404,
                "message": "models/$modelId is not found for API version v1beta, or is not supported for generateContent.",
                "status": "NOT_FOUND"
              }
            }
        """.trimIndent()
        return MockResponse().setResponseCode(404).setBody(body)
    }

    @Test
    fun item5_http404_zeroRetries_persistsPerKey_autoSwitchesAlong3xFirstChain_skipsOnNextCall_allowsDifferentKey() = runBlocking {
        val keyA = "test-gemini-key-keyA-1111"
        val keyB = "test-gemini-key-keyB-2222"
        val keyManagerA = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(keyA)),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val backoffCalls = mutableListOf<Int>()

        val clientA = AiProviderClient(
            keyManager = keyManagerA,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )

        // Call 1 on keyA: 3.5-flash-lite -> 404, 3.5-flash -> 404, 3.8-flash -> 404, gemma-3-27b-it -> 200!
        server.enqueue(modelNotFound404Response("gemini-3.5-flash-lite"))
        server.enqueue(modelNotFound404Response("gemini-3.5-flash"))
        server.enqueue(modelNotFound404Response("gemini-3.8-flash"))
        server.enqueue(geminiSuccessResponse("Gemma handled after 404 chain"))

        val res1 = clientA.transform("helo wrld", AiCommand.FIX)
        assertTrue("Expected fallback to Gemma after 404 chain, got $res1", res1 is AiResult.Success)
        val ok1 = res1 as AiResult.Success
        assertEquals("Gemma handled after 404 chain", ok1.text)
        assertEquals("gemma-3-27b-it", ok1.modelUsed)
        assertEquals("gemini-3.5-flash-lite", ok1.switchedFromModel)
        assertTrue("switchedBecauseUnavailable must be true", ok1.switchedBecauseUnavailable)
        assertTrue("404 must NEVER trigger retry backoff", backoffCalls.isEmpty())
        assertEquals("Exact 4 HTTP calls (0 retries per 404)", 4, server.requestCount)

        val r1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r3 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val r4 = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", r1.path)
        assertEquals("/v1beta/models/gemini-3.5-flash:generateContent", r2.path)
        assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", r3.path)
        assertEquals("/v1beta/models/gemma-3-27b-it:generateContent", r4.path)

        val fpA = KeyManager.keyFingerprint(keyA)
        val fpB = KeyManager.keyFingerprint(keyB)
        assertEquals(
            setOf("gemini-3.5-flash-lite", "gemini-3.5-flash", "gemini-3.8-flash"),
            quotaTracker.getUnavailableModelsForKey(fpA)
        )
        assertTrue("Different keyB must have empty unavailable set", quotaTracker.getUnavailableModelsForKey(fpB).isEmpty())

        // Call 2 on keyA: skips all 3 unavailable models with 0 HTTP calls -> straight to gemma-3-27b-it!
        server.enqueue(geminiSuccessResponse("Direct Gemma on keyA"))
        val res2 = clientA.transform("second msg", AiCommand.FIX)
        assertTrue(res2 is AiResult.Success)
        assertEquals("gemma-3-27b-it", (res2 as AiResult.Success).modelUsed)
        assertEquals("Unavailable models must be skipped with 0 HTTP calls", 5, server.requestCount)
        assertEquals("/v1beta/models/gemma-3-27b-it:generateContent", server.takeRequest(2, TimeUnit.SECONDS)!!.path)

        // Call 3 on keyB (sharing the SAME QuotaTracker): gemini-3.5-flash-lite is STILL allowed for keyB!
        val keyManagerB = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(keyB)),
            activeProvider = Provider.GEMINI
        )
        val clientB = AiProviderClient(
            keyManager = keyManagerB,
            quotaTracker = quotaTracker,
            modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST),
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )
        server.enqueue(geminiSuccessResponse("Key B still runs 3.5 Lite"))
        val res3 = clientB.transform("third msg", AiCommand.FIX)
        assertTrue("Expected keyB to succeed on primary model, got $res3", res3 is AiResult.Success)
        assertEquals("gemini-3.5-flash-lite", (res3 as AiResult.Success).modelUsed)
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
    }

    @Test
    fun item5_pinnedUnavailableModel_andSwitchedModel_surfacePlainLanguageMessages() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-pinned-404"))
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val singleModelPrefs = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            pinnedModels = mapOf(Provider.GEMINI to "gemini-2.5-flash-lite"),
            fetchedModels = mapOf(
                Provider.GEMINI to listOf(
                    ModelCatalog.classifyModel("gemini-2.5-flash-lite", Provider.GEMINI)
                )
            )
        )
        val singleModelClient = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = singleModelPrefs,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )

        var nowMs = 1_000L
        val singleCoordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { singleModelClient },
            clockMs = { nowMs },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        singleCoordinator.updateRegistry(
            CommandRegistry.Builder().register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true).build()
        )
        val port = RecordingTextFieldPort()

        // 1. Pinned unavailable model with NO fallback left returns 404 -> 0 retries -> exact plain-language toast
        server.enqueue(modelNotFound404Response("gemini-2.5-flash-lite"))
        port.type("first pinned test ?fix ")
        assertTrue(singleCoordinator.onTextCandidates(listOf(port.text), port))
        val deadline1 = System.currentTimeMillis() + 5_000L
        while (singleCoordinator.isReplacing && System.currentTimeMillis() < deadline1) {
            delay(5L)
        }
        assertFalse("Coordinator must release isReplacing", singleCoordinator.isReplacing)
        assertEquals(1, server.requestCount)
        assertEquals(
            "This model isn't available with your key — pick another in FixPop.",
            port.toasts.last()
        )

        // 2. Second attempt on same single-model pinned 404 -> 0 additional HTTP calls (cached unavailable) + same plain-language toast
        nowMs += 5_000L
        port.type("second pinned test ?fix ")
        assertTrue(singleCoordinator.onTextCandidates(listOf(port.text), port))
        val deadline2 = System.currentTimeMillis() + 5_000L
        while (singleCoordinator.isReplacing && System.currentTimeMillis() < deadline2) {
            delay(5L)
        }
        assertFalse("Coordinator must release isReplacing", singleCoordinator.isReplacing)
        assertEquals("Cached pinned unavailable model must make 0 HTTP calls", 1, server.requestCount)
        assertEquals(
            "This model isn't available with your key — pick another in FixPop.",
            port.toasts.last()
        )

        // 3. Item 3: Pinned unavailable model WITH Auto fallbacks available -> auto-switches (never hard-blocks!)
        val fallbackLog = mutableListOf<Pair<String, String>>()
        val multiModelPrefs = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            pinnedModels = mapOf(Provider.GEMINI to "gemini-2.5-flash-lite")
        )
        val multiClient = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = multiModelPrefs,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L },
            onPinnedFallback = { from, to -> fallbackLog.add(from to to) }
        )
        val multiCoordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { multiClient },
            clockMs = { nowMs },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        multiCoordinator.updateRegistry(
            CommandRegistry.Builder().register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true).build()
        )

        // 2.5-flash-lite is already cached 404 -> skipped with 0 HTTP calls; 3.5-flash-lite returns 404 -> switches to 3.5-flash!
        server.enqueue(modelNotFound404Response("gemini-3.5-flash-lite"))
        server.enqueue(geminiSuccessResponse("Fixed via 3.5 Flash"))
        nowMs += 5_000L
        port.type("auto fallback test ?fix ")
        assertTrue(multiCoordinator.onTextCandidates(listOf(port.text), port))
        val deadline3 = System.currentTimeMillis() + 5_000L
        while (multiCoordinator.isReplacing && System.currentTimeMillis() < deadline3) {
            delay(5L)
        }
        assertFalse("Coordinator must release isReplacing", multiCoordinator.isReplacing)
        assertEquals("Fixed via 3.5 Flash", port.text)
        assertEquals(listOf("gemini-2.5-flash-lite" to "gemini-3.5-flash"), fallbackLog)
        assertEquals(
            "gemini-2.5-flash-lite isn't available with your key. Switched to gemini-3.5-flash.",
            port.toasts.last()
        )
    }

    @Test
    fun item5_fetchAvailableModels_dropsModelsMarkedUnavailableForActiveKey() = runBlocking {
        val apiKey = "test-gemini-key-refresh-5555"
        val keyFp = KeyManager.keyFingerprint(apiKey)
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(apiKey)),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        quotaTracker.markUnavailableForKey(keyFp, "gemini-2.5-flash-lite")

        val modelPreferences = ModelPreferences.createForTesting()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelsListUrl = server.url("/v1beta/models").toString()
        )

        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                {
                  "models": [
                    {"name": "models/gemini-3.5-flash-lite", "displayName": "3.5 Lite", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-2.5-flash-lite", "displayName": "2.5 Lite", "supportedGenerationMethods": ["generateContent"]},
                    {"name": "models/gemini-3.5-flash", "displayName": "3.5 Flash", "supportedGenerationMethods": ["generateContent"]}
                  ]
                }
                """.trimIndent()
            )
        )

        val fetched = client.fetchAvailableModels(Provider.GEMINI)
        assertEquals(
            "Live catalog refresh must drop models marked unavailable for the active key",
            listOf("gemini-3.5-flash-lite", "gemini-3.5-flash"),
            fetched.map { it.id }
        )
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-3.5-flash"),
            modelPreferences.getAvailableModels(Provider.GEMINI).map { it.id }
        )
    }

    @Test
    fun item5_quotaClassifier_treatsLimitZeroAsDailyQuota() {
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                responseBody = """{"error":{"code":429,"message":"Quota exceeded for metric: generate_content_free_tier_requests, limit: 0, model: gemini-3.5-pro"}}"""
            )
        )
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                responseBody = """{"error":{"code":429,"message":"Rate limited","details":[{"violations":[{"quotaId":"GenerateRequestsPerMinute","quotaValue":"0"}]}]}}"""
            )
        )
    }

    @Test
    fun item4_coordinatorApiErrDiagnostic_logsDetailed400FieldWithoutLeakingKey() = runBlocking {
        val secretKey = "AIzaSyCoordinatorSecretKey4321"
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(secretKey)),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> ServiceDiagnostics.log(tag, detail) }
        )
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            mainDispatcher = kotlinx.coroutines.Dispatchers.Unconfined
        )
        coordinator.updateRegistry(
            CommandRegistry.Builder().register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true).build()
        )
        val port = RecordingTextFieldPort()

        val body400 = """
            {
              "error": {
                "code": 400,
                "status": "INVALID_ARGUMENT",
                "message": "Invalid argument for key=$secretKey",
                "details": [
                  {
                    "fieldViolations": [
                      {"field": "generationConfig.topK", "description": "must be positive"}
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(400).setBody(body400))

        port.type("broken payload ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        val deadline = System.currentTimeMillis() + 5_000L
        while (coordinator.isReplacing && System.currentTimeMillis() < deadline) {
            delay(5L)
        }

        val logs = ServiceDiagnostics.snapshot()
        val apiErrLine = logs.firstOrNull { it.contains("API_ERR") }
        assertNotNull("Expected API_ERR milestone in ServiceDiagnostics: $logs", apiErrLine)
        assertTrue("API_ERR must include offending field: $apiErrLine", apiErrLine!!.contains("generationConfig.topK"))
        assertTrue("API_ERR must include model id: $apiErrLine", apiErrLine.contains("model=gemini-3.5-flash-lite"))
        assertFalse("ServiceDiagnostics must NEVER contain raw API key", logs.any { it.contains(secretKey) })
    }
}
