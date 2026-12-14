// app/src/test/java/com/abirhasanakib/rephraz/engine/RequestContractTest.kt
package com.abirhasanakib.rephraz.engine

import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
import java.time.LocalDate
import java.util.concurrent.TimeUnit

/**
 * Request Contract & Output Faithfulness Guardrail tests (Items 7, 8 & 13).
 *
 * Verifies the EXACT serialized JSON request body over the wire (via MockWebServer)
 * per model family for the default `?fix` command path, and confirms the output-faithfulness
 * guardrail plus deterministic current-date context are present in every command's system prompt.
 */
class RequestContractTest {

    companion object {
        private val FIXED_TEST_DATE: LocalDate = LocalDate.of(2026, 12, 10)
        private val EXPECTED_SYSTEM_CONTEXT: String = AiProviderClient.buildSystemContext(FIXED_TEST_DATE)
    }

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
        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(body)
    }

    private fun JSONObject.keySet(): Set<String> {
        val result = linkedSetOf<String>()
        val iter = keys()
        while (iter.hasNext()) {
            result.add(iter.next())
        }
        return result
    }

    private fun createClient(
        speedMode: SpeedMode,
        pinnedModel: String? = null
    ): AiProviderClient {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("contract-test-key-7788")),
            activeProvider = Provider.GEMINI
        )
        val pinnedMap = if (pinnedModel != null) mapOf(Provider.GEMINI to pinnedModel) else emptyMap()
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = speedMode,
            pinnedModels = pinnedMap
        )
        return AiProviderClient(
            keyManager = keyManager,
            quotaTracker = QuotaTracker.createForTesting(),
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 0L },
            currentDateProvider = { FIXED_TEST_DATE }
        )
    }

    // ──────────────────────────────────────────────
    // Items 1 & 2: Exact JSON request contract per model family & SpeedMode
    // ──────────────────────────────────────────────

    @Test
    fun defaultUnpinnedFixPath_fastMode_matchesExactGemini35FlashLiteContract() = runBlocking {
        val client = createClient(speedMode = SpeedMode.FAST, pinnedModel = null)
        val payload = "i goes to the stor yesterday"
        server.enqueue(geminiSuccessResponse("I went to the store yesterday."))

        val result = client.transform(payload, AiCommand.FIX)
        assertTrue("Expected success, got $result", result is AiResult.Success)
        assertEquals("gemini-3.5-flash-lite", (result as AiResult.Success).modelUsed)

        val recorded = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(recorded)
        assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", recorded!!.path)
        assertEquals("contract-test-key-7788", recorded.getHeader("x-goog-api-key"))
        assertNull("API key must never be in query string", recorded.requestUrl?.queryParameter("key"))

        val rawBody = recorded.body.readUtf8()
        assertFalse("Gemini 3-class raw JSON must never contain thinkingBudget", rawBody.contains("thinkingBudget"))

        val json = JSONObject(rawBody)
        assertEquals(
            setOf("system_instruction", "contents", "generationConfig"),
            json.keySet()
        )
        assertStandardSystemInstruction(json)
        assertStandardUserContents(json, AiCommand.FIX.instruction, payload)
        assertGenerationConfigWithThinkingLevel(
            json.getJSONObject("generationConfig"),
            expectedLevel = "minimal",
            context = "gemini-3.5-flash-lite/FAST"
        )
    }

    @Test
    fun gemini3Class_exactJsonSchema_acrossFastBalancedQuality_sendsThinkingLevelAndNeverThinkingBudget() = runBlocking {
        val gemini3Models = listOf(
            "gemini-3.5-flash-lite",
            "gemini-3.5-flash",
            "gemini-3.8-flash",
            "gemini-3.5-pro",
            "gemini-3.1-pro"
        )
        val payload = "thier meeting starts at 3pm with Dr. Patel"

        for (modelId in gemini3Models) {
            val serializedBodiesByMode = linkedMapOf<SpeedMode, String>()
            for (mode in SpeedMode.entries) {
                val client = createClient(speedMode = mode, pinnedModel = modelId)
                server.enqueue(geminiSuccessResponse("Their meeting starts at 3pm with Dr. Patel."))

                val result = client.transform(payload, AiCommand.FIX)
                assertTrue("Expected success for $modelId/$mode, got $result", result is AiResult.Success)
                assertEquals(
                    "SpeedMode must NOT switch model class away from pinned $modelId",
                    modelId,
                    (result as AiResult.Success).modelUsed
                )

                val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/v1beta/models/$modelId:generateContent", recorded.path)

                val rawBody = recorded.body.readUtf8()
                serializedBodiesByMode[mode] = rawBody
                assertFalse("$modelId/$mode must NEVER contain thinkingBudget", rawBody.contains("thinkingBudget"))

                val json = JSONObject(rawBody)
                assertEquals(
                    "Exact top-level keys mismatch for $modelId/$mode",
                    setOf("system_instruction", "contents", "generationConfig"),
                    json.keySet()
                )
                assertStandardSystemInstruction(json)
                assertStandardUserContents(json, AiCommand.FIX.instruction, payload)

                val expectedLevel = ModelCatalog.gemini3ThinkingLevel(mode, modelId)
                assertGenerationConfigWithThinkingLevel(
                    json.getJSONObject("generationConfig"),
                    expectedLevel = expectedLevel,
                    context = "$modelId/$mode"
                )
            }

            // Item 2: All 3 speed modes MUST produce strictly distinct serialized JSON on the same pinned model
            assertEquals(
                "FAST, BALANCED, QUALITY must produce 3 distinct request payloads for $modelId",
                3,
                serializedBodiesByMode.values.toSet().size
            )
        }
    }

    @Test
    fun gemini25Class_exactJsonSchema_sendsThinkingBudgetZeroOnFastBalanced_andOmitsOnQuality() = runBlocking {
        val gemini25Models = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")
        val payload = "she dont know the code 429"

        for (modelId in gemini25Models) {
            for (mode in SpeedMode.entries) {
                val client = createClient(speedMode = mode, pinnedModel = modelId)
                server.enqueue(geminiSuccessResponse("She doesn't know the code 429."))

                val result = client.transform(payload, AiCommand.FIX)
                assertTrue("Expected success for $modelId/$mode, got $result", result is AiResult.Success)

                val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
                assertEquals("/v1beta/models/$modelId:generateContent", recorded.path)

                val rawBody = recorded.body.readUtf8()
                val json = JSONObject(rawBody)
                assertEquals(
                    "Exact top-level keys mismatch for $modelId/$mode",
                    setOf("system_instruction", "contents", "generationConfig"),
                    json.keySet()
                )
                assertStandardSystemInstruction(json)
                assertStandardUserContents(json, AiCommand.FIX.instruction, payload)

                val genConfig = json.getJSONObject("generationConfig")
                if (mode == SpeedMode.FAST || mode == SpeedMode.BALANCED) {
                    assertEquals(
                        "Exact generationConfig keys mismatch for $modelId/$mode",
                        setOf("temperature", "maxOutputTokens", "topP", "topK", "thinkingConfig"),
                        genConfig.keySet()
                    )
                    assertBaseGenerationParams(genConfig, "$modelId/$mode")
                    val thinkingConfig = genConfig.getJSONObject("thinkingConfig")
                    assertEquals(setOf("thinkingBudget"), thinkingConfig.keySet())
                    assertEquals(
                        "thinkingBudget must be 0 on $modelId/$mode",
                        0,
                        thinkingConfig.getInt("thinkingBudget")
                    )
                } else {
                    assertFalse(
                        "Quality mode on $modelId must omit thinkingConfig",
                        rawBody.contains("thinkingConfig")
                    )
                    assertFalse(
                        "Quality mode on $modelId must omit thinkingBudget",
                        rawBody.contains("thinkingBudget")
                    )
                    assertGenerationConfigWithoutThinking(genConfig, "$modelId/$mode")
                }
            }
        }
    }

    @Test
    fun gemmaClass_exactJsonSchema_noSystemInstructionNoThinkingConfig_guardrailFoldedIntoUserText() = runBlocking {
        val modelId = "gemma-3-27b-it"
        val payload = "we was late to Dhaka airport"

        for (mode in SpeedMode.entries) {
            val client = createClient(speedMode = mode, pinnedModel = modelId)
            server.enqueue(geminiSuccessResponse("We were late to Dhaka airport."))

            val result = client.transform(payload, AiCommand.FIX)
            assertTrue("Expected success for $modelId/$mode, got $result", result is AiResult.Success)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/$modelId:generateContent", recorded.path)

            val rawBody = recorded.body.readUtf8()
            assertFalse("Gemma must NOT contain thinkingConfig", rawBody.contains("thinkingConfig"))
            assertFalse("Gemma must NOT contain thinkingBudget", rawBody.contains("thinkingBudget"))
            assertFalse("Gemma must NOT contain thinkingLevel", rawBody.contains("thinkingLevel"))
            assertFalse("Gemma must NOT contain system_instruction", rawBody.contains("system_instruction"))

            val json = JSONObject(rawBody)
            assertEquals(
                "Exact top-level keys mismatch for Gemma/$mode",
                setOf("contents", "generationConfig"),
                json.keySet()
            )
            assertFalse(json.has("system_instruction"))
            assertGenerationConfigWithoutThinking(json.getJSONObject("generationConfig"), "$modelId/$mode")

            val contents = json.getJSONArray("contents")
            assertEquals(1, contents.length())
            val turn = contents.getJSONObject(0)
            assertEquals(setOf("role", "parts"), turn.keySet())
            assertEquals("user", turn.getString("role"))
            val parts = turn.getJSONArray("parts")
            assertEquals(1, parts.length())
            val userText = parts.getJSONObject(0).getString("text")
            assertEquals(
                "$EXPECTED_SYSTEM_CONTEXT\n\n${AiCommand.FIX.instruction}\n\n---\n\n$payload",
                userText
            )
        }
    }

    @Test
    fun geminiLegacyClass_exactJsonSchema_hasSystemInstructionAndNoThinkingConfig() = runBlocking {
        val modelId = "gemini-2.0-flash"
        val payload = "send it to 12 people tomorrow"

        for (mode in SpeedMode.entries) {
            val client = createClient(speedMode = mode, pinnedModel = modelId)
            server.enqueue(geminiSuccessResponse("Send it to 12 people tomorrow."))

            val result = client.transform(payload, AiCommand.FIX)
            assertTrue("Expected success for $modelId/$mode, got $result", result is AiResult.Success)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/$modelId:generateContent", recorded.path)

            val rawBody = recorded.body.readUtf8()
            assertFalse("Legacy Gemini must NOT contain thinkingConfig", rawBody.contains("thinkingConfig"))
            assertFalse("Legacy Gemini must NOT contain thinkingBudget", rawBody.contains("thinkingBudget"))
            assertFalse("Legacy Gemini must NOT contain thinkingLevel", rawBody.contains("thinkingLevel"))

            val json = JSONObject(rawBody)
            assertEquals(
                "Exact top-level keys mismatch for Legacy/$mode",
                setOf("system_instruction", "contents", "generationConfig"),
                json.keySet()
            )
            assertStandardSystemInstruction(json)
            assertStandardUserContents(json, AiCommand.FIX.instruction, payload)
            assertGenerationConfigWithoutThinking(json.getJSONObject("generationConfig"), "$modelId/$mode")
        }
    }

    // ──────────────────────────────────────────────
    // Items 8 & 15: Output Faithfulness + Same-Language/Script Guardrail in EVERY command
    // ──────────────────────────────────────────────

    @Test
    fun outputFaithfulnessGuardrail_isPresentInEveryCommandSystemPrompt() = runBlocking {
        val guardrail = AiProviderClient.SYSTEM_GUARDRAIL
        val lower = guardrail.lowercase()

        // Assert explicit faithfulness clauses in SYSTEM_GUARDRAIL
        assertTrue(
            "Guardrail must explicitly state transforming ONLY the user's original text",
            lower.contains("transform only the user's original text")
        )
        assertTrue(
            "Guardrail must explicitly preserve meaning, facts, names, numbers, and context",
            lower.contains("preserve") &&
                lower.contains("meaning") &&
                lower.contains("facts") &&
                lower.contains("names") &&
                lower.contains("numbers") &&
                lower.contains("context")
        )
        assertTrue(
            "Guardrail must forbid inventing new content or drifting",
            lower.contains("never invent") && lower.contains("drift")
        )
        assertTrue(
            "Guardrail must demand outputting ONLY transformed text",
            lower.contains("output only the transformed text")
        )
        // Item 15: Same-language / same-script rule and translation faithfulness rule
        assertTrue(
            "Guardrail must enforce same-language and same-script rule including Bangla",
            lower.contains("same language and script") &&
                lower.contains("bangla") &&
                lower.contains("never silently translate to english")
        )
        assertTrue(
            "Guardrail must enforce translation faithfulness rule",
            lower.contains("translation faithfulness rule") && lower.contains("target language")
        )

        // Collect every built-in AI command from Rephraz_commands.json + AiCommand enum + aliases
        val jsonFile = listOf(
            File("src/main/assets/Rephraz_commands.json"),
            File("app/src/main/assets/Rephraz_commands.json")
        ).first { it.exists() }
        val jsonArray = JSONArray(jsonFile.readText())

        val allCommands = linkedMapOf<String, String>()
        for (cmd in AiCommand.entries) {
            allCommands[cmd.trigger.lowercase()] = cmd.instruction
            cmd.alias?.let { allCommands[it.lowercase()] = cmd.instruction }
        }
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val trigger = obj.getString("trigger").trim().lowercase()
            val alias = obj.optString("alias", "").trim().lowercase().takeIf { it.isNotEmpty() }
            val prompt = obj.getString("prompt").trim()
            val isAi = obj.optString("type", "AI").equals("AI", ignoreCase = true)
            if (isAi) {
                allCommands[trigger] = prompt
                alias?.let { allCommands[it] = prompt }
            }
        }
        assertEquals("Expected exact 32 visible commands + 12 visible aliases = 44 triggers", 44, allCommands.size)

        val client = createClient(speedMode = SpeedMode.FAST, pinnedModel = null)
        val samplePayload = "Alice owes Bob $45 for the May 12 dinner."

        allCommands.forEach { (trigger, instruction) ->
            server.enqueue(geminiSuccessResponse("OK $trigger"))
            val res = client.transform(samplePayload, instruction, trigger)
            assertTrue("Command $trigger failed: $res", res is AiResult.Success)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
            val rawBody = recorded.body.readUtf8()
            assertFalse("Gemini 3.5 Lite must NEVER send thinkingBudget for $trigger", rawBody.contains("thinkingBudget"))
            val body = JSONObject(rawBody)
            val sysText = body
                .getJSONObject("system_instruction")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            assertEquals("System prompt for $trigger must equal guardrail + current date", EXPECTED_SYSTEM_CONTEXT, sysText)

            val userText = body
                .getJSONArray("contents")
                .getJSONObject(0)
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            assertEquals(
                "User prompt for $trigger must preserve full verbatim instruction and payload",
                "$instruction\n\n---\n\n$samplePayload",
                userText
            )
            assertGenerationConfigWithThinkingLevel(
                body.getJSONObject("generationConfig"),
                expectedLevel = "minimal",
                context = "default FAST $trigger"
            )
        }
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

    private fun assertStandardSystemInstruction(json: JSONObject) {
        val sys = json.getJSONObject("system_instruction")
        assertEquals(setOf("parts"), sys.keySet())
        val parts = sys.getJSONArray("parts")
        assertEquals(1, parts.length())
        val part = parts.getJSONObject(0)
        assertEquals(setOf("text"), part.keySet())
        assertEquals(EXPECTED_SYSTEM_CONTEXT, part.getString("text"))
    }

    private fun assertStandardUserContents(json: JSONObject, instruction: String, payload: String) {
        val contents = json.getJSONArray("contents")
        assertEquals(1, contents.length())
        val turn = contents.getJSONObject(0)
        assertEquals(setOf("role", "parts"), turn.keySet())
        assertEquals("user", turn.getString("role"))
        val parts = turn.getJSONArray("parts")
        assertEquals(1, parts.length())
        val part = parts.getJSONObject(0)
        assertEquals(setOf("text"), part.keySet())
        assertEquals("$instruction\n\n---\n\n$payload", part.getString("text"))
    }

    private fun assertBaseGenerationParams(genConfig: JSONObject, context: String = "") {
        assertEquals("temperature mismatch ($context)", 0.3, genConfig.getDouble("temperature"), 1e-6)
        assertEquals("maxOutputTokens mismatch ($context)", 4096, genConfig.getInt("maxOutputTokens"))
        assertEquals("topP mismatch ($context)", 0.9, genConfig.getDouble("topP"), 1e-6)
        assertEquals("topK mismatch ($context)", 40, genConfig.getInt("topK"))
    }

    private fun assertGenerationConfigWithThinkingLevel(
        genConfig: JSONObject,
        expectedLevel: String,
        context: String = ""
    ) {
        assertEquals(
            "Exact generationConfig keys mismatch ($context)",
            setOf("temperature", "maxOutputTokens", "topP", "topK", "thinkingConfig"),
            genConfig.keySet()
        )
        assertBaseGenerationParams(genConfig, context)
        val thinkingConfig = genConfig.getJSONObject("thinkingConfig")
        assertEquals("thinkingConfig must contain ONLY thinkingLevel ($context)", setOf("thinkingLevel"), thinkingConfig.keySet())
        assertEquals("thinkingLevel mismatch ($context)", expectedLevel, thinkingConfig.getString("thinkingLevel"))
        assertFalse("thinkingBudget must NEVER appear on Gemini 3 ($context)", thinkingConfig.has("thinkingBudget"))
    }

    private fun assertGenerationConfigWithoutThinking(genConfig: JSONObject, context: String = "") {
        assertEquals(
            "Exact generationConfig keys mismatch ($context)",
            setOf("temperature", "maxOutputTokens", "topP", "topK"),
            genConfig.keySet()
        )
        assertBaseGenerationParams(genConfig, context)
        assertFalse("thinkingConfig must be absent ($context)", genConfig.has("thinkingConfig"))
        assertFalse("thinkingBudget must be absent ($context)", genConfig.has("thinkingBudget"))
    }
}
