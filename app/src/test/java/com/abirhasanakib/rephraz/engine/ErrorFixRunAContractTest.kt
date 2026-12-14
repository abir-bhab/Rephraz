// app/src/test/java/com/abirhasanakib/rephraz/engine/ErrorFixRunAContractTest.kt
package com.abirhasanakib.rephraz.engine

import android.content.SharedPreferences
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiErrorKind
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.QuotaErrorClassifier
import com.abirhasanakib.rephraz.data.network.RateLimitType
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.ReplacementCoordinator
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextFieldPort
import com.abirhasanakib.rephraz.service.TriggerEngine
import com.abirhasanakib.rephraz.ui.ProcessTextActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Contract verification tests for ErrorFix Run A (Engine):
 * - Item 2: Triggers work identically with or without a space before the trigger symbol
 *   across presets, parameter commands, custom commands, snippets, and all trigger symbols
 *   while preserving the trailing activation boundary and byte-identical request bodies.
 * - Item 4: Per-minute 429 waits the provider-stated delay (+buffer) within the 15s cap
 *   and logs the parsed wait in NET_RETRY diagnostics.
 * - Item 6: Groq "Request too large" (OTPM) 429 classifies as REQUEST_TOO_LARGE in strict
 *   order, shrinks maxOutputTokens under the stated limit and retries once, persists the
 *   learned cap per provider+model, and fails honestly when rejected or unparseable.
 */
class ErrorFixRunAContractTest {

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

    private class FakeSharedPreferences(
        initial: Map<String, Any?> = emptyMap()
    ) : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>(initial)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            if (data.containsKey(key)) data[key] as? String ?: defValue else defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }

    private class RecordingPort(
        override val packageName: String = "com.whatsapp"
    ) : TextFieldPort {
        var text: String = ""
        var clipboard: String? = null
        val toasts = CopyOnWriteArrayList<String>()

        fun type(value: String) {
            text = value
        }

        override fun readCurrentTextIfSameTarget(): CharSequence = text
        override fun setTextAndMoveCursorToEnd(newText: String): Boolean {
            text = newText
            return true
        }

        override fun replaceViaClipboardFallback(newText: String): Boolean {
            text = newText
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

    private fun groqSuccessResponse(text: String): MockResponse {
        val body = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().put("message", JSONObject().put("content", text)))
            })
        }.toString()
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json")
            .setBody(body)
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
            .setHeader("Content-Type", "application/json")
            .setBody(body)
    }

    // ──────────────────────────────────────────────
    // ITEM 2: Parser Matrix (Spaced vs No-Space across all trigger kinds & symbols)
    // ──────────────────────────────────────────────

    @Test
    fun item2_parserMatrix_spacedAndNoSpaceIdenticalAcrossKindsAndTriggerSymbols() {
        val symbols = listOf("?", "!", "/", "~", ">>", ":")
        val basePayload = "I am happy"

        for (symbol in symbols) {
            val registry = CommandRegistry.Builder(activePrefix = symbol)
                .registerLocalTriggers("undo", "redo", "cut")
                .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
                .register("?imp", AiCommand.IMPROVE.instruction, isAi = true, isBuiltInAi = true)
                .register("?bn", AiCommand.BANGLA.instruction, isAi = true, isBuiltInAi = true)
                .register("?translate", AiCommand.TRANSLATE.instruction, isAi = true, isBuiltInAi = true)
                .register("?mycustom", "Rewrite like a pirate.", isAi = true, fromDatabase = true)
                .register("?sig", "Best regards, Abir", isAi = false, fromDatabase = true)
                .build()

            // Row 1: Preset (?fix) with letter, digit, punctuation, and trailing newline
            val presetTrigger = "${symbol}fix"
            val spacedPreset = registry.matchBestCandidate(listOf("$basePayload $presetTrigger "))
            val noSpacePreset = registry.matchBestCandidate(listOf("$basePayload$presetTrigger "))
            val digitPreset = registry.matchBestCandidate(listOf("order 42$presetTrigger "))
            val punctPreset = registry.matchBestCandidate(listOf("I am happy.$presetTrigger "))
            val newlinePreset = registry.matchBestCandidate(listOf("$basePayload$presetTrigger\n"))
            assertNotNull("Spaced preset failed for $symbol", spacedPreset)
            assertNotNull("No-space preset failed for $symbol", noSpacePreset)
            assertNotNull("Digit-preceded preset failed for $symbol", digitPreset)
            assertNotNull("Punctuation-preceded preset failed for $symbol", punctPreset)
            assertNotNull("Newline-delimited no-space preset failed for $symbol", newlinePreset)
            assertEquals(presetTrigger, spacedPreset!!.second)
            assertEquals(presetTrigger, noSpacePreset!!.second)
            assertEquals(
                basePayload,
                TriggerEngine.extractPayload(spacedPreset.first, spacedPreset.second)
            )
            assertEquals(
                basePayload,
                TriggerEngine.extractPayload(noSpacePreset.first, noSpacePreset.second)
            )
            assertEquals("order 42", TriggerEngine.extractPayload(digitPreset!!.first, digitPreset.second))
            assertEquals("I am happy.", TriggerEngine.extractPayload(punctPreset!!.first, punctPreset.second))
            assertEquals(basePayload, TriggerEngine.extractPayload(newlinePreset!!.first, newlinePreset.second))

            // Row 2: Parameter command (?translate:bn) — longest match beats ?translate (and beats :bn when symbol == ":")
            val paramTrigger = "${symbol}translate:bn"
            val spacedParam = registry.matchBestCandidate(listOf("$basePayload $paramTrigger "))
            val noSpaceParam = registry.matchBestCandidate(listOf("$basePayload$paramTrigger "))
            assertEquals("$basePayload $paramTrigger" to paramTrigger, spacedParam)
            assertEquals("$basePayload$paramTrigger" to paramTrigger, noSpaceParam)
            assertEquals(
                TriggerEngine.extractPayload(spacedParam!!.first, spacedParam.second),
                TriggerEngine.extractPayload(noSpaceParam!!.first, noSpaceParam.second)
            )
            assertEquals(registry.getInstruction(spacedParam.second), registry.getInstruction(noSpaceParam.second))
            assertTrue(registry.getInstruction(noSpaceParam.second).contains("Bangla", ignoreCase = true))

            // Row 3: Custom command
            val customTrigger = "${symbol}mycustom"
            val spacedCustom = registry.matchBestCandidate(listOf("$basePayload $customTrigger "))
            val noSpaceCustom = registry.matchBestCandidate(listOf("$basePayload$customTrigger "))
            assertEquals(customTrigger, spacedCustom?.second)
            assertEquals(customTrigger, noSpaceCustom?.second)
            assertEquals("Rewrite like a pirate.", registry.getInstruction(noSpaceCustom!!.second))
            assertEquals(
                TriggerEngine.extractPayload(spacedCustom!!.first, spacedCustom.second),
                TriggerEngine.extractPayload(noSpaceCustom.first, noSpaceCustom.second)
            )

            // Row 4: Static snippet — spaced and no-space expand identically
            val snippetTrigger = "${symbol}sig"
            val spacedSnippet = registry.matchBestCandidate(listOf("Thanks, $snippetTrigger "))
            val noSpaceSnippet = registry.matchBestCandidate(listOf("Thanks,$snippetTrigger "))
            assertEquals(snippetTrigger, spacedSnippet?.second)
            assertEquals(snippetTrigger, noSpaceSnippet?.second)
            val spacedExpanded = TriggerEngine.expandStaticSnippet(
                spacedSnippet!!.first,
                spacedSnippet.second,
                registry.getStaticSnippet(spacedSnippet.second)!!
            )
            val noSpaceExpanded = TriggerEngine.expandStaticSnippet(
                noSpaceSnippet!!.first,
                noSpaceSnippet.second,
                registry.getStaticSnippet(noSpaceSnippet.second)!!
            )
            assertEquals("Thanks," to "Thanks, Best regards, Abir", spacedExpanded)
            assertEquals(spacedExpanded, noSpaceExpanded)
        }
    }

    @Test
    fun item2_negativeAndMidTypingGuards_neverFirePrematurelyAndLeaveTypedWordsUntouched() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-item2")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiModelUrlBuilder = { modelId, _ -> server.url("/v1beta/models/$modelId:generateContent").toString() },
            retryDelayMs = { 0L }
        )
        val registry = CommandRegistry.Builder(activePrefix = "?")
            .registerLocalTriggers("undo", "redo", "cut")
            .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
            .register("?imp", AiCommand.IMPROVE.instruction, isAi = true, isBuiltInAi = true)
            .register("?improve", "Improve the writing.", isAi = true, fromDatabase = true)
            .build()

        var nowMs = 1_000L
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = Dispatchers.Unconfined
        )
        coordinator.updateRegistry(registry)
        val port = RecordingPort()

        // 1. Mid-typing character-by-character: ?fixation, ?important, ?fixes, ?fixed + Space -> NEVER fire!
        val dangerousWords = listOf("text?fixation ", "text?important ", "text?fixes ", "text?fixed ")
        for (fullWord in dangerousWords) {
            val typed = StringBuilder()
            for (ch in fullWord) {
                typed.append(ch)
                nowMs += 80L
                port.type(typed.toString())
                assertFalse(
                    "Mid-typing '$typed' must NEVER fire",
                    coordinator.onTextCandidates(listOf(port.text), port)
                )
            }
            assertEquals("Typed word must stay untouched", fullWord, port.text)
        }

        // 2. Unknown suffix, mid-text trigger, and trigger alone -> NEVER call the API!
        val negatives = listOf(
            "I am happy?unknown ",
            "I am ?fix happy ",
            "I am?fix happy ",
            "I am?translate:bn later "
        )
        for (input in negatives) {
            nowMs += 200L
            port.type(input)
            assertFalse("Negative case '$input' must not fire", coordinator.onTextCandidates(listOf(port.text), port))
            assertEquals(input, port.text)
        }

        // Trigger alone with no text before it -> no-change notice, 0 API calls
        nowMs += 200L
        port.type("?fix ")
        assertFalse("Trigger alone must not launch AI replacement", coordinator.onTextCandidates(listOf(port.text), port))
        assertTrue(
            "Trigger alone must surface empty-payload notice",
            port.toasts.contains(UserMessages.emptyTriggerPayload("?fix"))
        )
        assertEquals("Zero API calls across all negative & mid-typing cases", 0, server.requestCount)

        // 3. Now type `text?fix` character-by-character (must NOT fire before Space), then Space -> fires normally!
        val valid = "text?fix"
        val partial = StringBuilder()
        for (ch in valid) {
            partial.append(ch)
            nowMs += 80L
            port.type(partial.toString())
            assertFalse("Must not fire before activation boundary: '$partial'", coordinator.onTextCandidates(listOf(port.text), port))
        }
        assertEquals(0, server.requestCount)

        server.enqueue(geminiSuccessResponse("Fixed text."))
        nowMs += 80L
        port.type("text?fix ")
        assertTrue("Activation Space after text?fix must fire", coordinator.onTextCandidates(listOf(port.text), port))
        val deadline = System.currentTimeMillis() + 5_000L
        while (coordinator.isReplacing && System.currentTimeMillis() < deadline) {
            delay(10L)
        }
        assertEquals("Fixed text.", port.text)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun item2_strippingAndWireParity_spacedVsNoSpaceRequestBodiesAreByteIdentical() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-wire")),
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
            geminiModelUrlBuilder = { modelId, _ -> server.url("/v1beta/models/$modelId:generateContent").toString() },
            retryDelayMs = { 0L }
        )
        val registry = CommandRegistry.Builder(activePrefix = "?")
            .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
            .register("?translate", AiCommand.TRANSLATE.instruction, isAi = true, isBuiltInAi = true)
            .build()

        var nowMs = 1_000L
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = Dispatchers.Unconfined,
            onReplacementSuccess = { trig, pkg, orig, res, model, prov ->
                engineState.recordSuccessfulReplacement(trig, pkg, orig, res, model, prov)
            }
        )
        coordinator.updateRegistry(registry)
        val port = RecordingPort(packageName = "com.whatsapp")

        // Pair 1: Spaced vs No-Space preset (`?fix`)
        server.enqueue(geminiSuccessResponse("I am happy."))
        port.type("I am happy ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)
        val spacedFixBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertEquals("I am happy.", port.text)

        nowMs += 600L
        server.enqueue(geminiSuccessResponse("I am happy."))
        port.type("I am happy?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)
        val noSpaceFixBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertEquals("I am happy.", port.text)

        assertEquals("Spaced and no-space ?fix wire bodies must be BYTE-IDENTICAL", spacedFixBody, noSpaceFixBody)
        assertFalse("Trigger must never be sent to model", noSpaceFixBody.contains("?fix"))

        // Pair 2: Spaced vs No-Space parameter command (`?translate:bn`)
        nowMs += 600L
        server.enqueue(geminiSuccessResponse("আমি খুশি।"))
        port.type("I am happy ?translate:bn ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)
        val spacedTransBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()

        nowMs += 600L
        server.enqueue(geminiSuccessResponse("আমি খুশি।"))
        port.type("I am happy?translate:bn ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)
        val noSpaceTransBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()

        assertEquals(
            "Spaced and no-space ?translate:bn wire bodies must be BYTE-IDENTICAL",
            spacedTransBody,
            noSpaceTransBody
        )
        assertFalse("Parameter trigger must never be sent to model", noSpaceTransBody.contains("?translate:bn"))

        // Limit counting & History entries are identical for spaced and no-space triggers
        assertEquals(4, quotaTracker.getModelQuota(ModelCatalog.DEFAULT_GEMINI_MODEL).todayCount)
        assertEquals(4, quotaTracker.getModelQuota(ModelCatalog.DEFAULT_GEMINI_MODEL).successCount)
        val history = engineState.snapshot().historyEntries
        assertEquals(4, history.size)
        // Newest two are ?translate:bn (no-space & spaced); next two are ?fix (no-space & spaced)
        assertEquals(history[0].trigger, history[1].trigger)
        assertEquals(history[0].originalPreview, history[1].originalPreview)
        assertEquals(history[2].trigger, history[3].trigger)
        assertEquals(history[2].originalPreview, history[3].originalPreview)
    }

    @Test
    fun item2_processTextSurface_handlesSpacedAndNoSpaceIdentically() {
        // Spaced & no-space preset
        val spaced = ProcessTextActivity.resolveTrailingCommand("I am happy ?formal", "?")
        val noSpace = ProcessTextActivity.resolveTrailingCommand("I am happy?formal", "?")
        assertNotNull(spaced)
        assertEquals(spaced, noSpace)
        assertEquals("?formal", noSpace!!.trigger)
        assertEquals("I am happy", TriggerEngine.extractPayload("I am happy?formal", noSpace.trigger))

        // Spaced & no-space dynamic parameter with custom trigger symbol
        val spacedBang = ProcessTextActivity.resolveTrailingCommand("I am happy !translate:bn", "!")
        val noSpaceBang = ProcessTextActivity.resolveTrailingCommand("I am happy!translate:bn", "!")
        assertNotNull(spacedBang)
        assertEquals(spacedBang, noSpaceBang)
        assertEquals("!translate:bn", noSpaceBang!!.trigger)
        assertEquals("I am happy", TriggerEngine.extractPayload("I am happy!translate:bn", noSpaceBang.trigger))

        // Unknown / extended suffixes do NOT match
        assertNull(ProcessTextActivity.resolveTrailingCommand("I am happy?fixation", "?"))
        assertNull(ProcessTextActivity.resolveTrailingCommand("I am happy?important", "?"))
        assertNull(ProcessTextActivity.resolveTrailingCommand("I am happy?unknown", "?"))

        // Trigger alone resolves trigger with empty payload (handled as no-change notice)
        val alone = ProcessTextActivity.resolveTrailingCommand("?fix", "?")
        assertNotNull(alone)
        assertEquals("", TriggerEngine.extractPayload("?fix", alone!!.trigger))
    }

    // ──────────────────────────────────────────────
    // ITEM 4: Per-minute 429 waits provider-stated delay within 15s cap
    // ──────────────────────────────────────────────

    @Test
    fun item4_perMinute429WithStatedDelay_waitsProviderDelayAndSucceedsWithoutMarkingModelFailed() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GROQ to listOf("gsk_test_item4_wait_1234")),
            activeProvider = Provider.GROQ
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.GROQ to "allam-2-7b")
        )
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) },
            overallBudgetMs = 15_000L
        )

        val tpm429Body = """
            {
              "error": {
                "message": "Rate limit reached for model `allam-2-7b` in organization `org_test` on tokens per minute (TPM): Limit 6000, Used 3200, Requested 4100. Please try again in 2s.",
                "type": "tokens",
                "code": "rate_limit_exceeded"
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(429).setBody(tpm429Body))
        server.enqueue(groqSuccessResponse("Improved sentence after waiting."))

        val req1TimeMs: Long
        val req2TimeMs: Long
        val startMs = System.currentTimeMillis()
        val result = client.transform("make this better", AiCommand.IMPROVE)
        val totalElapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected Success after waiting stated 2s delay, got $result", result is AiResult.Success)
        val success = result as AiResult.Success
        assertEquals("Improved sentence after waiting.", success.text)
        assertEquals("allam-2-7b", success.modelUsed)
        assertEquals(2, server.requestCount)
        assertTrue(
            "Next attempt must leave >= 2s later (elapsed=${totalElapsedMs}ms)",
            totalElapsedMs >= 2_000L
        )

        val req1 = server.takeRequest(2, TimeUnit.SECONDS)!!
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)!!
        req1TimeMs = JSONObject(req1.body.readUtf8()).getInt("max_tokens").toLong()
        req2TimeMs = JSONObject(req2.body.readUtf8()).getInt("max_tokens").toLong()
        assertEquals("PER_MINUTE retry must keep the SAME max_tokens (4096)", 4096L, req1TimeMs)
        assertEquals("PER_MINUTE retry must keep the SAME max_tokens (4096)", 4096L, req2TimeMs)

        // Diagnostics records parsed wait and PER_MINUTE reason
        val retryLine = diagnostics.firstOrNull { it.first == "NET_RETRY" }?.second
        assertNotNull("Expected NET_RETRY diagnostic line, got $diagnostics", retryLine)
        assertTrue("NET_RETRY must include wait=2.0s: $retryLine", retryLine!!.contains("wait=2.0s"))
        assertTrue("NET_RETRY must include reason=PER_MINUTE: $retryLine", retryLine.contains("reason=PER_MINUTE"))

        // Model selection unchanged & NOT marked failed for health purposes because command succeeded
        assertEquals("allam-2-7b", modelPreferences.getSelectedModel(Provider.GROQ))
        val quota = quotaTracker.getModelQuota("allam-2-7b")
        assertEquals(1, quota.successCount)
        assertEquals(0, quota.failedCount)
        assertNull(quota.lastFailureKind)
        assertFalse(quota.isExhausted)
        assertEquals(0, quotaTracker.getModelHealth("allam-2-7b", KeyManager.keyFingerprint("gsk_test_item4_wait_1234")).totalFailures)
    }

    @Test
    fun item4_perMinute429WithWaitBeyondBudgetCap_failsFastInsideCapWithRateLimitReason() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GROQ to listOf("gsk_test_item4_cap_5678")),
            activeProvider = Provider.GROQ
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.GROQ to "allam-2-7b")
        )
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) },
            overallBudgetMs = 15_000L
        )

        val longWait429 = """
            {
              "error": {
                "message": "Rate limit reached for model `allam-2-7b` on tokens per minute (TPM): Limit 6000. Please try again in 30s.",
                "type": "tokens",
                "code": "rate_limit_exceeded"
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(429).setBody(longWait429))

        val startMs = System.currentTimeMillis()
        val result = client.transform("hello world", AiCommand.FIX)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected RATE_LIMITED error, got $result", result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(AiErrorKind.RATE_LIMITED, err.kind)
        assertEquals(429, err.code)
        assertEquals(UserMessages.RATE_LIMITED, err.userMessage)
        assertEquals("Must NOT wait 30s or send a second attempt", 1, server.requestCount)
        assertTrue("Must fail fast inside cap (< 3000ms), took ${elapsedMs}ms", elapsedMs < 3_000L)
        assertTrue(
            "Diagnostics must record skipped wait due to cap: $diagnostics",
            diagnostics.any { (tag, detail) ->
                tag == "NET_RETRY_SKIP" && detail.contains("wait=30.0s") && detail.contains("reason=PER_MINUTE")
            }
        )
    }

    @Test
    fun item4_regressions_dailyQuotaNoCreditsAnd503TimeoutUnchanged() = runBlocking {
        // 1. Parser unit proofs for Item 4 delay extraction
        assertEquals(6_240L, QuotaErrorClassifier.parseRetryDelayMs("Please try again in 6.24s."))
        assertEquals(2_000L, QuotaErrorClassifier.parseRetryDelayMs("Please try again in 2s"))
        assertEquals(30_000L, QuotaErrorClassifier.parseRetryDelayMs("Please try again in 30s"))
        assertEquals(500L, QuotaErrorClassifier.parseRetryDelayMs("Please try again in 500ms"))
        assertEquals(62_500L, QuotaErrorClassifier.parseRetryDelayMs("Please try again in 1m2.5s"))
        assertEquals(4_000L, QuotaErrorClassifier.parseRetryDelayMs("""{"retryDelay":"4s"}"""))
        assertEquals(3_000L, QuotaErrorClassifier.parseRetryDelayMs("Rate limited", retryAfterHeader = "3"))
        assertNull(QuotaErrorClassifier.parseRetryDelayMs("Resource exhausted"))

        // 2. 503 retry still uses short retryDelayMs unchanged
        val backoffCalls = CopyOnWriteArrayList<Int>()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-reg-1111")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = QuotaTracker.createForTesting(),
            geminiModelUrlBuilder = { modelId, _ -> server.url("/v1beta/models/$modelId:generateContent").toString() },
            clientFactory = {
                OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .callTimeout(300, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
            },
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Overloaded"}}"""))
        server.enqueue(geminiSuccessResponse("Recovered 503"))
        val res503 = client.transform("hello", AiCommand.FIX)
        assertTrue(res503 is AiResult.Success)
        assertEquals(listOf(1), backoffCalls)

        // 3. Timeout retry unchanged
        backoffCalls.clear()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(geminiSuccessResponse("Recovered timeout"))
        val resTimeout = client.transform("hello", AiCommand.FIX)
        assertTrue(resTimeout is AiResult.Success)
        assertEquals(listOf(1), backoffCalls)
    }

    // ──────────────────────────────────────────────
    // ITEM 6: Groq "Request too large" (OTPM) 429 — classify, shrink, remember, honest failure
    // ──────────────────────────────────────────────

    @Test
    fun item6_classificationOrder_noCreditsThenRequestTooLargeThenDailyThenPerMinute() {
        // (a) NO_CREDITS beats everything (even if body mentions "request too large" or "per day")
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"You have no credits remaining. Request too large. Limit 1000 per day."}}"""
            )
        )

        // (b) REQUEST_TOO_LARGE beats DAILY_QUOTA and PER_MINUTE (even though OTPM contains "per minute" / "tpm")
        assertEquals(
            RateLimitType.REQUEST_TOO_LARGE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Request too large for model `qwen/qwen3.8-27b` in organization `org_1` service tier `on_demand` on output tokens per minute (OTPM): Limit 1000, Requested 3322, please reduce max_tokens and try again."}}"""
            )
        )
        assertEquals(
            RateLimitType.REQUEST_TOO_LARGE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Exceeded OTPM limit 1000"}}"""
            )
        )
        assertEquals(
            RateLimitType.REQUEST_TOO_LARGE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Please reduce max_tokens and try again."}}"""
            )
        )

        // (c) DAILY_QUOTA beats PER_MINUTE
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Quota exceeded for requests per day (RPD) and per minute"}}"""
            )
        )

        // (d) Genuine PER_MINUTE TPM/RPM with stated wait stays PER_MINUTE
        assertEquals(
            RateLimitType.PER_MINUTE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Rate limit reached for model `allam-2-7b` on tokens per minute (TPM): Limit 6000, Used 3100, Requested 3500. Please try again in 6.24s."}}"""
            )
        )

        // Token limit parser & reducer proofs
        assertEquals(1000, QuotaErrorClassifier.parseTokenLimit("OTPM: Limit 1000, Requested 3322"))
        assertEquals(1000, QuotaErrorClassifier.parseTokenLimit("Limit: 1,000, Requested: 3,322"))
        assertNull(QuotaErrorClassifier.parseTokenLimit("Request too large, reduce max_tokens"))
        val reduced1000 = QuotaErrorClassifier.computeReducedMaxTokens(1000)
        assertNotNull(reduced1000)
        assertTrue("Reduced cap ($reduced1000) must be strictly below 1000", reduced1000!! < 1000)
        assertTrue("Reduced cap ($reduced1000) must stay usable (>= 500)", reduced1000 >= 500)
    }

    @Test
    fun item6_otpm429_shrinksAndRetriesOnce_learnsPerModelCapAcrossRestart_andLeavesOtherModelsAt4096() = runBlocking {
        val prefsStore = FakeSharedPreferences()
        val quotaTracker = QuotaTracker.createWithPrefsForTesting(prefsStore)
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.GROQ to listOf("gsk_test_otpm_1111"),
                Provider.GEMINI to listOf("test-gemini-otpm-2222"),
                Provider.OPENAI to listOf("sk-openai-otpm-3333")
            ),
            activeProvider = Provider.GROQ,
            openAiBaseUrl = server.url("/openai/v1").toString()
        )
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(
                Provider.GROQ to "qwen/qwen3.8-27b",
                Provider.GEMINI to "gemini-3.5-flash-lite",
                Provider.OPENAI to "gpt-4.1-mini"
            )
        )
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/groq/v1/chat/completions").toString(),
            geminiModelUrlBuilder = { modelId, _ -> server.url("/gemini/v1beta/models/$modelId:generateContent").toString() },
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        val otpm429Body = """
            {
              "error": {
                "message": "Request too large for model `qwen/qwen3.8-27b` in organization `org_test` service tier `on_demand` on output tokens per minute (OTPM): Limit 1000, Requested 3322, please reduce max_tokens and try again.",
                "type": "tokens",
                "code": "rate_limit_exceeded"
              }
            }
        """.trimIndent()

        // Command 1: Attempt 1 (4096) hits OTPM 429 -> shrinks to <1000 and retries ONCE -> succeeds!
        server.enqueue(MockResponse().setResponseCode(429).setBody(otpm429Body))
        server.enqueue(groqSuccessResponse("Improved short text."))

        val startMs = System.currentTimeMillis()
        val res1 = client.transform("make this better please", AiCommand.IMPROVE)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected Success after shrunk retry, got $res1", res1 is AiResult.Success)
        assertEquals("Improved short text.", (res1 as AiResult.Success).text)
        assertEquals("Must send exactly 1 initial + 1 shrunk retry = 2 requests", 2, server.requestCount)
        assertTrue("OTPM shrink retry must NOT apply per-minute wait (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)

        val req1Json = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        val req2Json = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals(4096, req1Json.getInt("max_tokens"))
        val learnedCap = req2Json.getInt("max_tokens")
        assertTrue("Shrunk retry max_tokens ($learnedCap) must be strictly below 1000", learnedCap < 1000)
        assertTrue("Shrunk retry max_tokens ($learnedCap) must be usable", learnedCap >= 500)

        // Diagnostics records distinct REQUEST_TOO_LARGE classification, parsed limit, and reduced max_tokens
        assertTrue(
            "NET_HTTP_429 must log type=REQUEST_TOO_LARGE and limit=1000: $diagnostics",
            diagnostics.any { (tag, detail) ->
                tag == "NET_HTTP_429" && detail.contains("type=REQUEST_TOO_LARGE") && detail.contains("limit=1000")
            }
        )
        assertTrue(
            "NET_RETRY must log type=REQUEST_TOO_LARGE, limit=1000, and max_tokens=$learnedCap: $diagnostics",
            diagnostics.any { (tag, detail) ->
                tag == "NET_RETRY" &&
                    detail.contains("type=REQUEST_TOO_LARGE") &&
                    detail.contains("limit=1000") &&
                    detail.contains("max_tokens=$learnedCap")
            }
        )

        // Command 2 (after simulated restart reading same SharedPreferences): sends learned cap on attempt 1, NO 429!
        val restartedTracker = QuotaTracker.createWithPrefsForTesting(prefsStore)
        assertEquals(learnedCap, restartedTracker.getLearnedOutputCap(Provider.GROQ, "qwen/qwen3.8-27b"))
        val clientAfterRestart = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = restartedTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/groq/v1/chat/completions").toString(),
            geminiModelUrlBuilder = { modelId, _ -> server.url("/gemini/v1beta/models/$modelId:generateContent").toString() },
            retryDelayMs = { 0L }
        )

        server.enqueue(groqSuccessResponse("Succeeded on first attempt!"))
        val res2 = clientAfterRestart.transform("second command", AiCommand.FIX)
        assertTrue("Expected Success on attempt 1 with learned cap, got $res2", res2 is AiResult.Success)
        assertEquals("Second command must make only 1 HTTP call (no 429)", 3, server.requestCount)
        val req3Json = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals("Attempt 1 must send persisted learned cap", learnedCap, req3Json.getInt("max_tokens"))

        // Per-model isolation: another Groq model, Gemini, and OpenAI MUST keep 4096!
        modelPreferences.setSelectedModel(Provider.GROQ, "allam-2-7b")
        server.enqueue(groqSuccessResponse("Groq other model ok"))
        assertTrue(clientAfterRestart.transform("hello", AiCommand.FIX) is AiResult.Success)
        val otherGroqJson = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals("Other Groq model must keep 4096", 4096, otherGroqJson.getInt("max_tokens"))

        keyManager.setActiveProvider(Provider.GEMINI)
        server.enqueue(geminiSuccessResponse("Gemini ok"))
        assertTrue(clientAfterRestart.transform("hello", AiCommand.FIX) is AiResult.Success)
        val geminiJson = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals(
            "Gemini must keep maxOutputTokens=4096",
            4096,
            geminiJson.getJSONObject("generationConfig").getInt("maxOutputTokens")
        )

        keyManager.setActiveProvider(Provider.OPENAI)
        server.enqueue(groqSuccessResponse("OpenAI ok"))
        assertTrue(clientAfterRestart.transform("hello", AiCommand.FIX) is AiResult.Success)
        val openAiJson = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals("OpenAI must keep max_tokens=4096", 4096, openAiJson.getInt("max_tokens"))
    }

    @Test
    fun item6_otpm429_reducedRetryRejectedOrUnparseableLimit_failsHonestlyWithNoThirdAttemptOrPerMinuteWait() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GROQ to listOf("gsk_test_otpm_fail_9999")),
            activeProvider = Provider.GROQ
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.GROQ to "qwen/qwen3.8-27b")
        )
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/groq/v1/chat/completions").toString(),
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        // 1. Both attempt 1 (4096) and reduced retry attempt 2 (<1000) rejected -> fail honestly, NO 3rd attempt
        val otpmRejected = """
            {
              "error": {
                "message": "Request too large for model `qwen/qwen3.8-27b` on output tokens per minute (OTPM): Limit 1000, Requested 1118. Please reduce max_tokens.",
                "type": "tokens",
                "code": "rate_limit_exceeded"
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(429).setBody(otpmRejected))
        server.enqueue(MockResponse().setResponseCode(429).setBody(otpmRejected))
        server.enqueue(groqSuccessResponse("Third attempt must never happen"))

        val startMs = System.currentTimeMillis()
        val res = client.transform("very long text", AiCommand.IMPROVE)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected Error when reduced retry is also rejected, got $res", res is AiResult.Error)
        val err = res as AiResult.Error
        assertEquals(AiErrorKind.REQUEST_TOO_LARGE, err.kind)
        assertEquals(429, err.code)
        assertEquals(UserMessages.REQUEST_TOO_LARGE, err.userMessage)
        assertEquals(UserMessages.REQUEST_TOO_LARGE, UserMessages.forError(err))
        assertFalse(
            "Must NEVER surface generic 'Too many requests — wait a moment' for REQUEST_TOO_LARGE",
            err.userMessage!!.contains("Too many requests", ignoreCase = true)
        )
        assertEquals("Must stop after 1 initial + 1 reduced retry = 2 requests (no 3rd attempt)", 2, server.requestCount)
        assertTrue("Must NOT apply per-minute wait behaviour (elapsed=${elapsedMs}ms)", elapsedMs < 2_000L)

        val r1 = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        val r2 = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
        assertEquals(4096, r1.getInt("max_tokens"))
        assertTrue(r2.getInt("max_tokens") < 1000)

        assertEquals(ModelFailureKind.REQUEST_TOO_LARGE, quotaTracker.getModelQuota("qwen/qwen3.8-27b").lastFailureKind)
        assertEquals("Model output limit too small", UserMessages.failureReasonCaption(ModelFailureKind.REQUEST_TOO_LARGE))

        // 2. Unparseable limit -> 0 retries (1 HTTP call), fails honestly with REQUEST_TOO_LARGE
        val freshTracker = QuotaTracker.createForTesting()
        val beforeUnparseable = server.requestCount
        val server2 = MockWebServer()
        server2.start()
        try {
            val client2 = AiProviderClient(
                keyManager = keyManager,
                quotaTracker = freshTracker,
                modelPreferences = modelPreferences,
                groqChatUrl = server2.url("/groq/v1/chat/completions").toString(),
                retryDelayMs = { 0L }
            )
            server2.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .setBody("""{"error":{"message":"Request too large for model, please reduce max_tokens."}}""")
            )
            val unparseableRes = client2.transform("hello", AiCommand.IMPROVE)
            assertTrue(unparseableRes is AiResult.Error)
            val unparseableErr = unparseableRes as AiResult.Error
            assertEquals(AiErrorKind.REQUEST_TOO_LARGE, unparseableErr.kind)
            assertEquals(UserMessages.REQUEST_TOO_LARGE, unparseableErr.userMessage)
            assertEquals("Unparseable REQUEST_TOO_LARGE must fail fast with 0 retries", 1, server2.requestCount)
        } finally {
            runCatching { server2.shutdown() }
        }
        assertEquals(beforeUnparseable, server.requestCount)

        // 3. Defensive persistence: corrupt learnedOutputCaps entries are safely discarded while valid entries load
        val corruptPrefs = FakeSharedPreferences(
            mapOf(
                "quota_state_json" to JSONObject().apply {
                    put("pacificDate", QuotaTracker.pacificDateString(System.currentTimeMillis()))
                    put("learnedOutputCaps", JSONObject().apply {
                        put("GROQ|qwen/qwen3.8-27b", 850)
                        put("GROQ|bad-zero", 0)
                        put("GROQ|bad-neg", -100)
                        put("UNKNOWN|some-model", 500)
                        put("malformed_key", 500)
                        put("GROQ|bad-type", "not-a-number")
                    })
                }.toString()
            )
        )
        val defensiveTracker = QuotaTracker.createWithPrefsForTesting(corruptPrefs)
        assertEquals(850, defensiveTracker.getLearnedOutputCap(Provider.GROQ, "qwen/qwen3.8-27b"))
        assertNull(defensiveTracker.getLearnedOutputCap(Provider.GROQ, "bad-zero"))
        assertNull(defensiveTracker.getLearnedOutputCap(Provider.GROQ, "bad-neg"))
        assertNull(defensiveTracker.getLearnedOutputCap(Provider.GROQ, "bad-type"))
        assertNull(defensiveTracker.getLearnedOutputCap(Provider.GEMINI, "qwen/qwen3.8-27b"))
    }
}
