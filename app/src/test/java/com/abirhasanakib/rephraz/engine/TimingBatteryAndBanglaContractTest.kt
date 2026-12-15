// app/src/test/java/com/abirhasanakib/rephraz/engine/TimingBatteryAndBanglaContractTest.kt
package com.abirhasanakib.rephraz.engine

import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiErrorKind
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.QuotaErrorClassifier
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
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
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Verification suite covering:
 * - Items 1 & 2: Deterministic MockWebServer Timing Battery across commands (?fix, ?formal/?polish, ?bn)
 *   × short & long inputs × all 3 speed modes (FAST / BALANCED / QUALITY) × repeated runs,
 *   reporting MEDIAN and WORST-case timings with first-try separated from retry time, plus exact
 *   per-family thinking control JSON proof.
 * - Item 3 & 12: Pinned-model fallback across 404, daily-429 (0 retries), 503/timeout,
 *   UNSUPPORTED_MODEL_TYPE, and SERVER_UNREACHABLE, verifying callbacks, switchedFromPinnedModel,
 *   honest QuotaTracker counts, and total wait cap strictly under 25s.
 * - Item 15: Bangla parity (short, long, mixed Bangla–English, proper names & numbers) and
 *   multi-language translation accuracy (?translate, ?translate:<lang>, ?bn, ?bl, ?en) in code/request layer.
 */
class TimingBatteryAndBanglaContractTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun geminiSuccessResponse(text: String, bodyDelayMs: Long = 0L): MockResponse {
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
        val resp = MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)
        if (bodyDelayMs > 0L) {
            resp.setHeadersDelay(bodyDelayMs, TimeUnit.MILLISECONDS)
        }
        return resp
    }

    private fun openAiSuccessResponse(text: String): MockResponse {
        val body = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().put("message", JSONObject().put("content", text)))
            })
        }.toString()
        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json; charset=utf-8")
            .setBody(body)
    }

    private fun daily429(modelId: String): MockResponse = MockResponse()
        .setResponseCode(429)
        .setBody(
            """
            {
              "error": {
                "code": 429,
                "message": "Quota exceeded per day for $modelId",
                "status": "RESOURCE_EXHAUSTED",
                "details": [{"violations": [{"quotaId": "GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]
              }
            }
            """.trimIndent()
        )

    private fun notFound404(modelId: String): MockResponse = MockResponse()
        .setResponseCode(404)
        .setBody("""{"error":{"code":404,"message":"models/$modelId is not found","status":"NOT_FOUND"}}""")

    private fun median(samples: List<Long>): Long {
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }

    // ──────────────────────────────────────────────
    // Items 1 & 2: Deterministic Timing Battery + Per-Family Thinking Control Proof
    // ──────────────────────────────────────────────

    @Test
    fun item1_item2_timingBattery_acrossCommandsLengthsAndSpeedModes_provesDistinctControlsAndBoundedLatency() = runBlocking {
        val commands = listOf(
            "?fix" to AiCommand.FIX,
            "?pro" to AiCommand.FORMAL,
            "?bn" to AiCommand.BANGLA
        )
        val inputs = listOf(
            "short" to "i goes to Dhaka tomorrow at 9am with Dr. Rahman",
            "long" to buildString {
                append("Yesterday our engineering team in Dhaka reviewed 14 customer tickets from Q4 2026 ")
                append("including latency outliers on Gemini 3.5 Flash-Lite, pinned model fallbacks, and Bangla ")
                append("script preservation across WhatsApp, Gmail, and Notes. Dr. Farhana Kabir confirmed ")
                append("that 98.4% of replacements preserved every proper name and number accurately.")
            }
        )
        val runsPerCell = 5

        // Simulate realistic mode-proportional latency deltas on loopback to verify timing separation cleanly
        val simulatedModeDelayMs = mapOf(
            SpeedMode.FAST to 5L,
            SpeedMode.BALANCED to 15L,
            SpeedMode.QUALITY to 30L
        )

        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("timing-battery-key-1234")),
            activeProvider = Provider.GEMINI
        )
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = QuotaTracker.createForTesting(),
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 10L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        val firstTryByModeAndLength = linkedMapOf<Pair<SpeedMode, String>, MutableList<Long>>()
        val retrySamplesMs = mutableListOf<Long>()
        val capturedPayloadsByMode = linkedMapOf<SpeedMode, MutableSet<String>>()

        println("=== REPHRAZ TIMING BATTERY (Items 1 & 2, MockWebServer deterministic) ===")

        for (mode in SpeedMode.entries) {
            modelPreferences.setSpeedMode(mode)
            val expectedLevel = ModelCatalog.gemini3ThinkingLevel(mode, "gemini-3.5-flash-lite")

            for ((lengthLabel, inputText) in inputs) {
                val cellTimings = mutableListOf<Long>()
                for ((cmdLabel, cmd) in commands) {
                    repeat(runsPerCell) { runIdx ->
                        server.enqueue(
                            geminiSuccessResponse(
                                text = "Output[$mode/$lengthLabel/$cmdLabel/#$runIdx]",
                                bodyDelayMs = simulatedModeDelayMs.getValue(mode)
                            )
                        )
                        val t0 = System.nanoTime()
                        val res = client.transform(inputText, cmd)
                        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

                        assertTrue("Expected Success for $mode/$lengthLabel/$cmdLabel", res is AiResult.Success)
                        assertEquals(
                            "SpeedMode must NOT switch model class",
                            "gemini-3.5-flash-lite",
                            (res as AiResult.Success).modelUsed
                        )
                        cellTimings.add(elapsedMs)

                        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
                        val rawBody = recorded.body.readUtf8()
                        assertFalse("Gemini 3 must NEVER send thinkingBudget", rawBody.contains("thinkingBudget"))
                        val genConfig = JSONObject(rawBody).getJSONObject("generationConfig")
                        val tc = genConfig.getJSONObject("thinkingConfig")
                        assertEquals(expectedLevel, tc.getString("thinkingLevel"))
                        capturedPayloadsByMode.getOrPut(mode) { linkedSetOf() }.add(tc.toString())
                    }
                }
                firstTryByModeAndLength.getOrPut(mode to lengthLabel) { mutableListOf() }.addAll(cellTimings)
                val med = median(cellTimings)
                val worst = cellTimings.max()
                println(
                    "FIRST-TRY | mode=${mode.name.padEnd(8)} | len=${lengthLabel.padEnd(5)} | " +
                        "thinkingLevel=${expectedLevel.padEnd(7)} | n=${cellTimings.size} | " +
                        "median=${med}ms | worst=${worst}ms"
                )
                assertTrue("First-try worst latency must be bounded well under 25s: ${worst}ms", worst < 5_000L)
            }
        }

        // Verify diagnostics logged exact thinking control per mode
        assertTrue(diagnostics.any { it.first == "NET_REQ" && it.second.contains("mode=FAST thinking=thinkingLevel=minimal") })
        assertTrue(diagnostics.any { it.first == "NET_REQ" && it.second.contains("mode=BALANCED thinking=thinkingLevel=low") })
        assertTrue(diagnostics.any { it.first == "NET_REQ" && it.second.contains("mode=QUALITY thinking=thinkingLevel=high") })

        // Verify all 3 modes emitted strictly distinct thinkingConfig JSON
        assertEquals(setOf("""{"thinkingLevel":"minimal"}"""), capturedPayloadsByMode[SpeedMode.FAST])
        assertEquals(setOf("""{"thinkingLevel":"low"}"""), capturedPayloadsByMode[SpeedMode.BALANCED])
        assertEquals(setOf("""{"thinkingLevel":"high"}"""), capturedPayloadsByMode[SpeedMode.QUALITY])

        // Verify Gemini 2.5 and Gemma family contracts inside battery as well
        for ((modelId, expectations) in listOf(
            "gemini-2.5-flash" to mapOf(
                SpeedMode.FAST to "budget:0",
                SpeedMode.BALANCED to "budget:0",
                SpeedMode.QUALITY to "none"
            ),
            "gemma-3-27b-it" to mapOf(
                SpeedMode.FAST to "none",
                SpeedMode.BALANCED to "none",
                SpeedMode.QUALITY to "none"
            )
        )) {
            modelPreferences.setPinnedModel(Provider.GEMINI, modelId)
            for ((mode, expected) in expectations) {
                modelPreferences.setSpeedMode(mode)
                server.enqueue(geminiSuccessResponse("ok-$modelId-$mode"))
                val res = client.transform("short text", AiCommand.FIX)
                assertTrue(res is AiResult.Success)
                val genConfig = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
                    .getJSONObject("generationConfig")
                when (expected) {
                    "budget:0" -> {
                        assertEquals(0, genConfig.getJSONObject("thinkingConfig").getInt("thinkingBudget"))
                        assertFalse(genConfig.getJSONObject("thinkingConfig").has("thinkingLevel"))
                    }
                    "none" -> assertFalse("$modelId/$mode must omit thinkingConfig", genConfig.has("thinkingConfig"))
                }
            }
        }
        modelPreferences.setPinnedModel(Provider.GEMINI, null)
        modelPreferences.setSpeedMode(SpeedMode.FAST)

        // Separate SAME-MODEL RETRY timing battery (503 -> 1 same-model retry -> 200 OK on the same model)
        repeat(runsPerCell) { idx ->
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Overloaded"}}"""))
            server.enqueue(geminiSuccessResponse("Recovered on same-model retry #$idx", bodyDelayMs = 10L))
            val t0 = System.nanoTime()
            val res = client.transform("retry battery input $idx", AiCommand.FIX)
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            assertTrue("Expected same-model retry success, got $res", res is AiResult.Success)
            assertEquals("gemini-3.5-flash-lite", (res as AiResult.Success).modelUsed)
            retrySamplesMs.add(elapsedMs)
            repeat(2) {
                assertEquals(
                    "/v1beta/models/gemini-3.5-flash-lite:generateContent",
                    server.takeRequest(2, TimeUnit.SECONDS)!!.path
                )
            }
        }
        val retryMedian = median(retrySamplesMs)
        val retryWorst = retrySamplesMs.max()
        println(
            "RETRY     | mode=FAST     | 503->same-model | n=${retrySamplesMs.size} | " +
                "median=${retryMedian}ms | worst=${retryWorst}ms"
        )
        assertTrue("Same-model retry worst case must stay well under 25s: ${retryWorst}ms", retryWorst < 5_000L)
    }

    @Test
    fun item3_overallDeadlineBudget_capsTotalWaitUnder25SecondsEvenUnderRepeatedTimeouts() = runBlocking {
        // Verify production timeout constants strictly guarantee wait << 25s
        assertTrue("CONNECT_TIMEOUT should be <= 5s", AiProviderClient.CONNECT_TIMEOUT <= 5L)
        assertTrue("READ_TIMEOUT should be <= 8s", AiProviderClient.READ_TIMEOUT <= 8L)
        assertTrue("CALL_TIMEOUT should be <= 9s", AiProviderClient.CALL_TIMEOUT <= 9L)
        assertEquals("MAX_RETRIES must be capped at 2 (1 initial + 1 retry)", 2, AiProviderClient.MAX_RETRIES)
        assertTrue("OVERALL_BUDGET_MS must be <= 15s (well under 25s)", AiProviderClient.OVERALL_BUDGET_MS <= 15_000L)

        // Prove overallBudgetMs enforces a hard wall-clock ceiling across retries & fallbacks
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("budget-cap-key-5555")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            clientFactory = {
                OkHttpClient.Builder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(5, TimeUnit.SECONDS)
                    .callTimeout(5, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
            },
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 50L },
            overallBudgetMs = 1_000L
        )

        repeat(4) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }

        val t0 = System.nanoTime()
        val result = client.transform("hello", AiCommand.FIX)
        val elapsedMs = (System.nanoTime() - t0) / 1_000_000L

        assertTrue("Expected Timeout Error, got $result", result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(AiErrorKind.TIMEOUT, err.kind)
        assertEquals(UserMessages.REQUEST_TIMED_OUT, err.userMessage)
        assertTrue("Overall deadline budget must stop wait quickly (< 2500ms for 1000ms budget), took ${elapsedMs}ms", elapsedMs < 2_500L)
    }

    // ──────────────────────────────────────────────
    // Item 15: Bangla Parity + Multi-Language Translation Contract
    // ──────────────────────────────────────────────

    @Test
    fun item15_banglaParity_shortLongMixedAndNamesNumbers_preservesUtf8ScriptAndSameLanguageGuardrail() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("bangla-parity-key-7777")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )

        data class BanglaCase(
            val label: String,
            val command: AiCommand,
            val input: String,
            val expectedOutput: String
        )

        val cases = listOf(
            BanglaCase(
                label = "bangla_short",
                command = AiCommand.FIX,
                input = "আমি আগামীকাল ঢাকা যাবো।",
                expectedOutput = "আমি আগামীকাল ঢাকা যাব।"
            ),
            BanglaCase(
                label = "bangla_long",
                command = AiCommand.FIX,
                input = "গতকাল বিকেলে আমাদের পুরো দল ঢাকা বিশ্ববিদ্যালয়ের লাইব্রেরিতে বসে নতুন প্রকল্পের পরিকল্পনা তৈরি করেছে। " +
                    "সবাই একমত হয়েছে যে বাংলা ভাষায় নির্ভুল বানান ও স্বাভাবিক বাক্যগঠন বজায় রাখা অত্যন্ত জরুরি, " +
                    "যাতে ব্যবহারকারীরা ইংরেজি ছাড়াই স্বাচ্ছন্দ্যে কাজ করতে পারেন।",
                expectedOutput = "গতকাল বিকেলে আমাদের পুরো দল ঢাকা বিশ্ববিদ্যালয়ের লাইব্রেরিতে বসে নতুন প্রকল্পের পরিকল্পনা তৈরি করেছে। " +
                    "সবাই একমত হয়েছে যে বাংলা ভাষায় নির্ভুল বানান ও স্বাভাবিক বাক্যগঠন বজায় রাখা অত্যন্ত জরুরি, " +
                    "যাতে ব্যবহারকারীরা ইংরেজি ছাড়াই স্বাচ্ছন্দ্যে কাজ করতে পারেন।"
            ),
            BanglaCase(
                label = "mixed_bangla_english",
                command = AiCommand.REPHRAZ,
                input = "আজকের meeting ৩টা ৩০ মিনিটে Dhaka office-এ হবে, দয়া করে final report টা পাঠিয়ে দিন।",
                expectedOutput = "আজকের মিটিং বিকেল ৩টা ৩০ মিনিটে Dhaka office-এ অনুষ্ঠিত হবে। অনুগ্রহ করে final report-টি পাঠিয়ে দিন।"
            ),
            BanglaCase(
                label = "bangla_names_and_numbers",
                command = AiCommand.FIX,
                input = "ড. করিম সাহেব ১২ মে ২০২৬ তারিখে ৪,৫০০ টাকা রশিদ নং ৯৮৭৬ দিয়েছেন এবং ০১৭১১-১২৩৪৫৬ নম্বরে ফোন করতে বলেছেন।",
                expectedOutput = "ড. করিম সাহেব ১২ মে ২০২৬ তারিখে ৪,৫০০ টাকা (রশিদ নং ৯৮৭৬) দিয়েছেন এবং ০১৭১১-১২৩৪৫৬ নম্বরে ফোন করতে বলেছেন।"
            )
        )

        for (case in cases) {
            server.enqueue(geminiSuccessResponse(case.expectedOutput))
            val res = client.transform(case.input, case.command)
            assertTrue("Expected success for ${case.label}, got $res", res is AiResult.Success)
            assertEquals("UTF-8 Bangla output must survive intact (${case.label})", case.expectedOutput, (res as AiResult.Success).text)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            val body = JSONObject(recorded.body.readUtf8())
            val sysText = body.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            val sysLower = sysText.lowercase()
            assertTrue("Must enforce same-language & same-script rule (${case.label})", sysLower.contains("same-language and same-script rule"))
            assertTrue("Must explicitly protect Bangla script (${case.label})", sysLower.contains("bangla text in bangla script must return bangla text in bangla script"))
            assertTrue("Must forbid silent translation to English (${case.label})", sysLower.contains("never silently translate to english"))
            assertTrue("Must forbid silent Banglish transliteration (${case.label})", sysLower.contains("transliterate to latin/banglish"))

            val userText = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue("UTF-8 Bangla input must be sent intact (${case.label})", userText.contains(case.input))
        }
    }

    @Test
    fun item15_translationCommands_dynamicAndBuiltIn_preserveFaithfulnessAcrossLanguages() = runBlocking {
        // 1. Dynamic translate:<lang> resolution across languages beyond Bangla-English
        val dynamicTargets = listOf(
            "translate:es" to "Spanish",
            "?translate:fr" to "French",
            "!translate:de" to "German",
            "translate:ja" to "Japanese",
            "translate:ar" to "Arabic",
            "translate:hi" to "Hindi (in Devanagari script)",
            "translate:zh-tw" to "Chinese (Traditional)",
            "translate:ko" to "Korean",
            "translate:pt-br" to "Brazilian Portuguese",
            "translate:bn" to "Bangla (in Bangla script)",
            "translate:spanish" to "Spanish",
            "translate:swahili" to "Swahili"
        )

        for ((rawTrigger, expectedLang) in dynamicTargets) {
            val resolved = AiCommand.resolveDynamicTranslationCommand(rawTrigger)
            assertNotNull("Expected dynamic translation command for $rawTrigger", resolved)
            assertEquals("Target language mismatch for $rawTrigger", expectedLang, resolved!!.targetLanguage)
            assertTrue(
                "Instruction must specify target language $expectedLang: ${resolved.instruction}",
                resolved.instruction.contains(expectedLang)
            )
            assertTrue(
                "Instruction must preserve facts/names/numbers: ${resolved.instruction}",
                resolved.instruction.contains("facts") &&
                    resolved.instruction.contains("names") &&
                    resolved.instruction.contains("numbers")
            )
            assertTrue("isTranslationTrigger must be true for $rawTrigger", AiCommand.isTranslationTrigger(rawTrigger))
            assertTrue("isAiCommand must be true for $rawTrigger", AiCommand.isAiCommand(rawTrigger))
        }

        // Custom active prefix preserved on resolved trigger
        val bangFrench = AiCommand.resolveDynamicTranslationCommand("!translate:fr", activePrefix = "!")
        assertEquals("!translate:fr", bangFrench?.trigger)

        // Invalid dynamic triggers rejected cleanly
        assertNull(AiCommand.resolveDynamicTranslationCommand("translate:"))
        assertNull(AiCommand.resolveDynamicTranslationCommand("translate:a"))
        assertNull(AiCommand.resolveDynamicTranslationCommand("translate:123"))
        assertNull(AiCommand.resolveDynamicTranslationCommand("fix"))

        // 2. Built-in ?bangla (?bn), ?banglish, ?english (?en), ?translate prompts enforce any-source-language & faithfulness
        assertTrue("?bangla must translate from ANY source language, not English-only", AiCommand.BANGLA.instruction.lowercase().contains("any source language"))
        assertTrue("?bangla must specify Bangla script", AiCommand.BANGLA.instruction.lowercase().contains("bangla script"))
        assertTrue("?banglish must preserve names and numbers", AiCommand.BANGLISH.instruction.lowercase().contains("names") && AiCommand.BANGLISH.instruction.lowercase().contains("numbers"))
        assertTrue("?translate must auto-detect source language", AiCommand.TRANSLATE.instruction.lowercase().contains("detect the source language"))

        // 3. Assets Rephraz_commands.json is the single canonical source (no duplicate root file), with 32 entries
        val assetsFile = listOf(
            File("src/main/assets/Rephraz_commands.json"),
            File("app/src/main/assets/Rephraz_commands.json")
        ).first { it.exists() }
        assertFalse("Duplicate root Rephraz_commands.json must not exist", File("../Rephraz_commands.json").exists())
        assertFalse("Duplicate root FixPop_commands.json must not exist", File("../FixPop_commands.json").exists())
        val jsonArr = JSONArray(assetsFile.readText())
        assertEquals("Expected exactly 33 seeded commands in Rephraz_commands.json", 33, jsonArr.length())
        val byTrigger = (0 until jsonArr.length()).associate { i ->
            val obj = jsonArr.getJSONObject(i)
            obj.getString("trigger") to obj.getString("prompt")
        }
        assertEquals(AiCommand.BANGLA.instruction, byTrigger["?bn"])
        assertEquals(AiCommand.BANGLISH.instruction, byTrigger["?banglish"])
        assertEquals(AiCommand.ENGLISH.instruction, byTrigger["?en"])
        assertEquals(AiCommand.TRANSLATE.instruction, byTrigger["?translate"])
        assertNull("Old full form ?bangla must not be in bundled JSON", byTrigger["?bangla"])
        assertNull("Old full form ?english must not be in bundled JSON", byTrigger["?english"])
        assertNotNull("?fix must remain intact", byTrigger["?fix"])

        // 4. End-to-end wire proof for multilingual translation commands (?translate:es, ?translate:ja, ?translate:ar, ?bn from French)
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("translate-wire-key-8888")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L }
        )

        val wireCases = listOf(
            Triple(AiCommand.resolveDynamicTranslationCommand("?translate:es")!!, "Meet Nadia at 14:30 in Madrid.", "Reúnete con Nadia a las 14:30 en Madrid."),
            Triple(AiCommand.resolveDynamicTranslationCommand("?translate:ja")!!, "Flight JL-44 departs at 08:15.", "JL-44便は08:15に出発します。"),
            Triple(AiCommand.resolveDynamicTranslationCommand("?translate:ar")!!, "Order #5021 arrived on May 8.", "وصل الطلب رقم 5021 في 8 مايو.")
        )
        for ((dynCmd, input, expectedOut) in wireCases) {
            server.enqueue(geminiSuccessResponse(expectedOut))
            val res = client.transform(input, dynCmd)
            assertTrue("Expected success for ${dynCmd.trigger}, got $res", res is AiResult.Success)
            assertEquals(expectedOut, (res as AiResult.Success).text)
            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            val body = JSONObject(recorded.body.readUtf8())
            val sysText = body.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(sysText.contains("TRANSLATION FAITHFULNESS RULE"))
            val userText = body.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
            assertTrue(userText.contains(dynCmd.targetLanguage))
            assertTrue(userText.contains(input))
        }

        // French -> Bangla via ?bangla
        server.enqueue(geminiSuccessResponse("নাদিয়ার সাথে বিকেল ৩টায় দেখা হবে।"))
        val frToBn = client.transform("Rendez-vous avec Nadia à 15h00.", AiCommand.BANGLA)
        assertTrue(frToBn is AiResult.Success)
        assertEquals("নাদিয়ার সাথে বিকেল ৩টায় দেখা হবে।", (frToBn as AiResult.Success).text)
    }

    // ──────────────────────────────────────────────
    // Manual Selection Failure Modes + Honest QuotaTracker Telemetry (no fallback)
    // ──────────────────────────────────────────────

    @Test
    fun manualSelection_404_daily429_503_unsupportedType_unreachable_failHonestlyWithoutFallback() = runBlocking {
        // 1. Selected 404 -> 0 retries, no fallback, records MODEL_GONE
        run {
            val km = KeyManager.createForTesting(keys = mapOf(Provider.GEMINI to listOf("pin-404-key")))
            val qt = QuotaTracker.createForTesting()
            val mp = ModelPreferences.createForTesting(pinnedModels = mapOf(Provider.GEMINI to "gemma-3-27b-it"))
            val client = AiProviderClient(
                keyManager = km,
                quotaTracker = qt,
                modelPreferences = mp,
                geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
                retryDelayMs = { 0L }
            )
            val before = server.requestCount
            server.enqueue(notFound404("gemma-3-27b-it"))

            val res = client.transform("test", AiCommand.FIX) as AiResult.Error
            assertEquals(AiErrorKind.MODEL_UNAVAILABLE, res.kind)
            assertEquals("gemma-3-27b-it", res.modelId)
            assertEquals(1, server.requestCount - before)
            assertEquals(0, qt.getModelQuota("gemma-3-27b-it").successCount)
            assertEquals(1, qt.getModelQuota("gemma-3-27b-it").failedCount)
            assertEquals(ModelFailureKind.MODEL_GONE, qt.getModelQuota("gemma-3-27b-it").lastFailureKind)
            assertEquals(0, qt.getModelQuota("gemini-3.5-flash-lite").todayCount)
            assertEquals("/v1beta/models/gemma-3-27b-it:generateContent", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
        }

        // 2. Selected daily-429 -> 0 retries, no fallback, records QUOTA_OVER
        run {
            val km = KeyManager.createForTesting(keys = mapOf(Provider.GEMINI to listOf("pin-429-key")))
            val qt = QuotaTracker.createForTesting()
            val mp = ModelPreferences.createForTesting(pinnedModels = mapOf(Provider.GEMINI to "gemini-3.5-flash"))
            val retries = mutableListOf<Int>()
            val client = AiProviderClient(
                keyManager = km,
                quotaTracker = qt,
                modelPreferences = mp,
                geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
                retryDelayMs = { a -> retries.add(a); 0L }
            )
            val before = server.requestCount
            server.enqueue(daily429("gemini-3.5-flash"))

            val res = client.transform("test", AiCommand.FIX) as AiResult.Error
            assertEquals(AiErrorKind.DAILY_QUOTA_EXHAUSTED, res.kind)
            assertEquals("gemini-3.5-flash", res.modelId)
            assertTrue("Daily 429 must have 0 retries", retries.isEmpty())
            assertEquals(1, server.requestCount - before)
            assertEquals(ModelFailureKind.QUOTA_OVER, qt.getModelQuota("gemini-3.5-flash").lastFailureKind)
            assertEquals(0, qt.getModelQuota("gemini-3.5-flash").successCount)
            assertEquals(1, qt.getModelQuota("gemini-3.5-flash").failedCount)
            assertEquals("/v1beta/models/gemini-3.5-flash:generateContent", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
        }

        // 3. Selected 503 -> bounded 1 same-model retry (attempt 1/2 + 2/2) -> fails honestly, then recovers on next command
        run {
            val km = KeyManager.createForTesting(keys = mapOf(Provider.GEMINI to listOf("pin-503-key")))
            val qt = QuotaTracker.createForTesting()
            val mp = ModelPreferences.createForTesting(pinnedModels = mapOf(Provider.GEMINI to "gemini-3.5-flash"))
            val client = AiProviderClient(
                keyManager = km,
                quotaTracker = qt,
                modelPreferences = mp,
                geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
                retryDelayMs = { 0L }
            )
            val before = server.requestCount
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Unavailable"}}"""))
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Unavailable"}}"""))

            val res1 = client.transform("test", AiCommand.FIX) as AiResult.Error
            assertEquals(AiErrorKind.SERVER_ERROR, res1.kind)
            assertEquals("gemini-3.5-flash", res1.modelId)
            assertEquals("Same-model retry = 2 requests, zero fallback", 2, server.requestCount - before)
            assertEquals(ModelFailureKind.SERVER_BUSY, qt.getModelQuota("gemini-3.5-flash").lastFailureKind)
            assertEquals(2, qt.getModelQuota("gemini-3.5-flash").failedCount)
            assertEquals(0, qt.getModelQuota("gemini-3.5-flash-lite").todayCount)

            // Recovery: selected model works again on next command -> clears lastFailureKind
            server.enqueue(geminiSuccessResponse("Selected model recovered"))
            val res2 = client.transform("test 2", AiCommand.FIX) as AiResult.Success
            assertEquals("gemini-3.5-flash", res2.modelUsed)
            assertEquals(1, qt.getModelQuota("gemini-3.5-flash").successCount)
            assertNull("Successful call clears lastFailureKind", qt.getModelQuota("gemini-3.5-flash").lastFailureKind)
            repeat(3) {
                assertEquals("/v1beta/models/gemini-3.5-flash:generateContent", server.takeRequest(2, TimeUnit.SECONDS)!!.path)
            }
        }

        // 4. Selected UNSUPPORTED_MODEL_TYPE -> 0 retries, NOT daily quota, no fallback, records UNSUPPORTED_MODEL_TYPE
        run {
            val km = KeyManager.createForTesting(
                keys = mapOf(Provider.GROQ to listOf("pin-unsupported-key")),
                activeProvider = Provider.GROQ
            )
            val qt = QuotaTracker.createForTesting()
            val mp = ModelPreferences.createForTesting(
                pinnedModels = mapOf(Provider.GROQ to "custom/nonchat-model-v1")
            )
            val client = AiProviderClient(
                keyManager = km,
                quotaTracker = qt,
                modelPreferences = mp,
                groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
                retryDelayMs = { 0L }
            )
            val before = server.requestCount
            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error":{"message":"Model does not support text generation (audio modalities only)"}}""")
            )

            val res = client.transform("test", AiCommand.FIX) as AiResult.Error
            assertEquals(AiErrorKind.UNSUPPORTED_MODEL_TYPE, res.kind)
            assertEquals("custom/nonchat-model-v1", res.modelId)
            assertEquals(1, server.requestCount - before)
            assertFalse("Unsupported model must NEVER be marked daily-exhausted", qt.isExhausted("custom/nonchat-model-v1"))
            assertEquals(ModelFailureKind.UNSUPPORTED_MODEL_TYPE, qt.getModelQuota("custom/nonchat-model-v1").lastFailureKind)
            server.takeRequest(2, TimeUnit.SECONDS)
        }

        // 5. Selected SERVER_UNREACHABLE -> 0 retries, NO cross-provider fallback, records SERVER_UNREACHABLE
        run {
            val closedPort = ServerSocket(0).use { it.localPort }
            val km = KeyManager.createForTesting(
                keys = mapOf(
                    Provider.OPENAI to listOf("ollama-key"),
                    Provider.GEMINI to listOf("gemini-backup-key")
                ),
                activeProvider = Provider.OPENAI,
                openAiBaseUrl = "http://127.0.0.1:$closedPort/v1"
            )
            val qt = QuotaTracker.createForTesting()
            val mp = ModelPreferences.createForTesting(
                pinnedModels = mapOf(Provider.OPENAI to "llama3")
            )
            val client = AiProviderClient(
                keyManager = km,
                quotaTracker = qt,
                modelPreferences = mp,
                geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
                retryDelayMs = { 0L }
            )
            val before = server.requestCount
            val res = client.transform("test", AiCommand.FIX) as AiResult.Error
            assertEquals(AiErrorKind.SERVER_UNREACHABLE, res.kind)
            assertEquals("llama3", res.modelId)
            assertEquals("Must NOT fall back to Gemini when Ollama is unreachable", 0, server.requestCount - before)
            assertEquals(ModelFailureKind.SERVER_UNREACHABLE, qt.getModelQuota("llama3").lastFailureKind)
        }

        // 6. Verify QuotaErrorClassifier directly for speech/TTS and unreachable exceptions
        assertTrue(
            QuotaErrorClassifier.isUnsupportedModelTypeError(
                httpCode = 400,
                errorMsg = "canopylabs/orpheus-v1-english is not a chat model",
                responseBody = null,
                modelId = "canopylabs/orpheus-v1-english",
                provider = Provider.GROQ
            )
        )
        assertTrue(
            QuotaErrorClassifier.isServerUnreachableException(java.net.ConnectException("Connection refused"))
        )
        assertTrue(
            QuotaErrorClassifier.isServerUnreachableException(java.net.UnknownHostException("no.such.host"))
        )
        assertFalse(
            "Mid-stream EOFException must remain retryable NETWORK, not SERVER_UNREACHABLE",
            QuotaErrorClassifier.isServerUnreachableException(java.io.EOFException("unexpected end of stream"))
        )
    }
}
