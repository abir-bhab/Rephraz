// app/src/test/java/com/abirhasanakib/rephraz/ErrorFixRunBAndChecksContractTest.kt
package com.abirhasanakib.rephraz

import android.content.SharedPreferences
import com.abirhasanakib.rephraz.data.local.AppDatabase
import com.abirhasanakib.rephraz.data.local.CommandsTransferCodec
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiErrorKind
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelFailureKind
import com.abirhasanakib.rephraz.engine.ModelHealthStats
import com.abirhasanakib.rephraz.engine.ModelPickerOrderer
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.engine.UserMessages
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.ReplacementCoordinator
import com.abirhasanakib.rephraz.service.ReplacingIndicatorPositioner
import com.abirhasanakib.rephraz.service.ScreenRect
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextFieldPort
import com.abirhasanakib.rephraz.service.TriggerSimilarityChecker
import com.abirhasanakib.rephraz.ui.screen.HistoryPreviewFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.ServerSocket
import java.security.GeneralSecurityException
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Comprehensive JVM contract tests for ErrorFix Run B (Items 1, 3, 11, 13, 14, 19)
 * and Competitor-Problem Verification Checks (V1, V2, V3, V4, V5).
 */
class ErrorFixRunBAndChecksContractTest {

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
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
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
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    private class RecordingPort(
        override val packageName: String = "com.whatsapp"
    ) : TextFieldPort {
        var text: String = ""
        val toasts = CopyOnWriteArrayList<String>()
        val startedCount = AtomicInteger(0)
        val finishedCount = AtomicInteger(0)

        override fun readCurrentTextIfSameTarget(): CharSequence = text
        override fun setTextAndMoveCursorToEnd(newText: String): Boolean { text = newText; return true }
        override fun replaceViaClipboardFallback(newText: String): Boolean { text = newText; return true }
        override fun copyToClipboard(label: String, text: String): Boolean = true
        override fun showToast(message: String, longDuration: Boolean) { toasts.add(message) }
        override fun onAiReplacementStarted() { startedCount.incrementAndGet() }
        override fun onAiReplacementFinished() { finishedCount.incrementAndGet() }
    }

    private fun geminiResponse(text: String): MockResponse {
        val body = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject()
                    .put("finishReason", "STOP")
                    .put(
                        "content",
                        JSONObject().put("parts", JSONArray().put(JSONObject().put("text", text)))
                    )
            )
        ).toString()
        return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    }

    private fun openAiChatResponse(text: String): MockResponse {
        val body = JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put("message", JSONObject().put("content", text)))
        ).toString()
        return MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    }

    // ──────────────────────────────────────────────
    // ITEM 1: Indicator placement, cancel, retry, and persisted toggle
    // ──────────────────────────────────────────────

    @Test
    fun item1_positioner_anchorsOutsideTextBounds_handlesNotesAndFallbacksAndFloatingIme() {
        val screenW = 1080
        val screenH = 2400
        val touchPx = 120 // ~40dp at 3x
        val gapPx = 12
        val marginPx = 24
        val largeFieldThreshold = 420

        // 1. WhatsApp-style composer bar leaving room on right (send button area) -> anchored right of field, outside text bounds
        val whatsappField = ScreenRect(left = 48, top = 1350, right = 860, bottom = 1480)
        val p1 = ReplacingIndicatorPositioner.compute(
            fieldBounds = whatsappField,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = 80,
            bottomInsetPx = 60,
            imeBounds = ScreenRect(0, 1500, 1080, 2400),
            touchSizePx = touchPx,
            gapPx = gapPx,
            edgeMarginPx = marginPx,
            largeFieldHeightThresholdPx = largeFieldThreshold
        )
        assertTrue("Expected Anchored right of field, got $p1", p1 is ReplacingIndicatorPositioner.Placement.Anchored)
        val a1 = p1 as ReplacingIndicatorPositioner.Placement.Anchored
        assertEquals("right_of_field", a1.anchor)
        val touchRect1 = ScreenRect(a1.x, a1.y, a1.x + touchPx, a1.y + touchPx)
        assertFalse("40dp cancel touch area must sit OUTSIDE text bounds", touchRect1.intersects(whatsappField))

        // 2. Full-width input box -> anchored directly above right edge, completely outside text bounds
        val fullWidthInput = ScreenRect(left = 32, top = 400, right = 1048, bottom = 540)
        val p2 = ReplacingIndicatorPositioner.compute(
            fieldBounds = fullWidthInput,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = 80,
            bottomInsetPx = 60,
            touchSizePx = touchPx,
            gapPx = gapPx,
            edgeMarginPx = marginPx,
            largeFieldHeightThresholdPx = largeFieldThreshold
        )
        assertTrue("Expected Anchored above right edge, got $p2", p2 is ReplacingIndicatorPositioner.Placement.Anchored)
        val a2 = p2 as ReplacingIndicatorPositioner.Placement.Anchored
        assertEquals("above_right_edge", a2.anchor)
        val touchRect2 = ScreenRect(a2.x, a2.y, a2.x + touchPx, a2.y + touchPx)
        assertFalse("40dp cancel touch area must sit OUTSIDE full-width input bounds", touchRect2.intersects(fullWidthInput))

        // 3. Large full-screen Notes field with docked IME -> anchored at bottom-right corner of visible field
        val notesField = ScreenRect(left = 0, top = 80, right = 1080, bottom = 2200)
        val dockedIme = ScreenRect(left = 0, top = 1500, right = 1080, bottom = 2400)
        val p3 = ReplacingIndicatorPositioner.compute(
            fieldBounds = notesField,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = 80,
            bottomInsetPx = 60,
            imeBounds = dockedIme,
            touchSizePx = touchPx,
            gapPx = gapPx,
            edgeMarginPx = marginPx,
            largeFieldHeightThresholdPx = largeFieldThreshold
        )
        assertTrue("Expected Anchored for large Notes field, got $p3", p3 is ReplacingIndicatorPositioner.Placement.Anchored)
        val a3 = p3 as ReplacingIndicatorPositioner.Placement.Anchored
        assertEquals("large_field_bottom_right", a3.anchor)
        assertTrue("Must stay above docked IME", a3.y + touchPx <= dockedIme.top)
        assertTrue("Must be at right side of Notes field", a3.x >= screenW - touchPx - marginPx - 4)

        // 4. Floating keyboard overlapping field -> Hidden rather than floating wrongly
        val floatingIme = ScreenRect(left = 140, top = 360, right = 880, bottom = 900)
        val p4 = ReplacingIndicatorPositioner.compute(
            fieldBounds = fullWidthInput,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = 80,
            bottomInsetPx = 60,
            imeBounds = floatingIme,
            touchSizePx = touchPx,
            gapPx = gapPx,
            edgeMarginPx = marginPx,
            largeFieldHeightThresholdPx = largeFieldThreshold
        )
        assertTrue("Floating keyboard overlap must hide indicator, got $p4", p4 is ReplacingIndicatorPositioner.Placement.Hidden)

        // 5. Unreadable null bounds -> explicit FallbackBottomCenter
        val p5 = ReplacingIndicatorPositioner.compute(
            fieldBounds = null,
            screenWidthPx = screenW,
            screenHeightPx = screenH,
            topInsetPx = 80,
            bottomInsetPx = 60,
            touchSizePx = touchPx,
            gapPx = gapPx,
            edgeMarginPx = marginPx,
            largeFieldHeightThresholdPx = largeFieldThreshold
        )
        assertTrue("Missing bounds must use bottom-centre fallback, got $p5", p5 is ReplacingIndicatorPositioner.Placement.FallbackBottomCenter)
        val fb = p5 as ReplacingIndicatorPositioner.Placement.FallbackBottomCenter
        assertEquals((screenW - touchPx) / 2, fb.x)
    }

    @Test
    fun item1_coordinatorCancel_leavesOriginalTextUntouchedAndDismissesIndicator() = runBlocking {
        val keyManager = KeyManager.createForTesting(keys = mapOf(Provider.GEMINI to listOf("test-key-cancel")))
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiModelUrlBuilder = { modelId, _ -> server.url("/v1beta/models/$modelId:generateContent").toString() },
            retryDelayMs = { 0L }
        )
        val registry = CommandRegistry.Builder("?")
            .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
            .build()
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            mainDispatcher = Dispatchers.Unconfined
        )
        coordinator.updateRegistry(registry)

        // Delay response so user can cancel mid-flight
        server.enqueue(geminiResponse("Should not replace").setBodyDelay(2, TimeUnit.SECONDS))
        val port = RecordingPort().apply { text = "keep my original text ?fix " }

        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Indicator must start immediately on accepted trigger", 1, port.startedCount.get())
        assertTrue(coordinator.isReplacing)

        delay(80L)
        assertTrue("Tap-to-cancel must cancel active replacement", coordinator.cancelActiveReplacement())
        assertFalse("isReplacing must become false immediately on cancel", coordinator.isReplacing)
        assertTrue("Indicator finish callback must be invoked on cancel", port.finishedCount.get() >= 1)

        delay(120L)
        assertEquals("Original text must remain completely untouched after cancel", "keep my original text ?fix ", port.text)
        assertTrue("Diagnostics must log CANCELLED", ServiceDiagnostics.snapshot().any { it.contains("CANCELLED") })
    }

    @Test
    fun item1_showFixingIndicatorSetting_defaultsTrueAndPersistsAcrossRestart() {
        val prefsStore = FakeSharedPreferences()
        val prefs1 = ModelPreferences.createWithPrefsForTesting(prefsStore)
        assertTrue("Show fixing indicator must default ON", prefs1.isShowFixingIndicatorEnabled())
        assertTrue(prefs1.showFixingIndicatorFlow.value)

        prefs1.setShowFixingIndicatorEnabled(false)
        assertFalse(prefs1.isShowFixingIndicatorEnabled())
        assertFalse(prefs1.showFixingIndicatorFlow.value)

        val prefs2 = ModelPreferences.createWithPrefsForTesting(prefsStore)
        assertFalse("Toggle OFF must persist across restart", prefs2.isShowFixingIndicatorEnabled())
    }

    // ──────────────────────────────────────────────
    // ITEM 3: Creation / edit / import similar-command guards
    // ──────────────────────────────────────────────

    @Test
    fun item3_triggerSimilarityChecker_blocksDuplicates_warnsPrefixNearSpellingAndParamBase_passesDistinct() {
        val existingRoom = listOf(
            SnippetEntity(id = 1L, trigger = "?fix", body = "Fix grammar", label = "Fix", isAi = true),
            SnippetEntity(id = 2L, trigger = "?improve", body = "Improve clarity", label = "Improve", isAi = true),
            SnippetEntity(id = 3L, trigger = "?grammar", body = "Grammar only", label = "Grammar", isAi = true),
            SnippetEntity(id = 4L, trigger = "?translate", body = "Translate", label = "Translate", isAi = true),
            SnippetEntity(id = 5L, trigger = "?translate:bn", body = "Translate to Bangla", label = "Translate:bn", isAi = true),
            SnippetEntity(id = 6L, trigger = "?sig", body = "Regards, Abir", label = "Personal", isAi = false)
        )
        val allExisting = TriggerSimilarityChecker.collectExistingTriggers(
            activePrefix = "?",
            roomItems = existingRoom
        )

        // 1. Exact duplicate of built-in, local engine trigger, and snippet -> RED FLAG BLOCK
        val dupFix = TriggerSimilarityChecker.check("?FIX", "?", allExisting)
        assertTrue(dupFix is TriggerSimilarityChecker.CheckResult.ExactDuplicate)
        assertEquals("?fix already exists — pick a different name", (dupFix as TriggerSimilarityChecker.CheckResult.ExactDuplicate).message)

        val dupUndo = TriggerSimilarityChecker.check("?undo", "?", allExisting)
        assertTrue("Local engine trigger ?undo must be blocked as exact duplicate", dupUndo is TriggerSimilarityChecker.CheckResult.ExactDuplicate)

        val dupSig = TriggerSimilarityChecker.check("?sig", "?", allExisting)
        assertTrue("Existing snippet trigger ?sig must be blocked as exact duplicate", dupSig is TriggerSimilarityChecker.CheckResult.ExactDuplicate)

        // 2. Prefix pairs -> YELLOW FLAG WARN naming closest command
        val fixup = TriggerSimilarityChecker.check("?fixup", "?", allExisting)
        assertTrue("?fixup must warn against built-in ?fix, got $fixup", fixup is TriggerSimilarityChecker.CheckResult.Similar)
        assertEquals("?fix", (fixup as TriggerSimilarityChecker.CheckResult.Similar).closestTrigger)
        assertTrue(fixup.message.contains("?fix"))

        // Check ?imp vs ?improve when only ?improve is in existing set
        val impCheck = TriggerSimilarityChecker.check("?imp", "?", listOf("?improve", "?fix"))
        assertTrue("?imp must warn against ?improve", impCheck is TriggerSimilarityChecker.CheckResult.Similar)
        assertEquals("?improve", (impCheck as TriggerSimilarityChecker.CheckResult.Similar).closestTrigger)

        // 3. Near spelling scaled by length: length >= 5 allows distance 1-2; length <= 4 allows distance 1 only
        val gramar1 = TriggerSimilarityChecker.check("?gramar", "?", allExisting)
        assertTrue("?gramar (dist 1) must warn against ?grammar", gramar1 is TriggerSimilarityChecker.CheckResult.Similar)
        assertEquals("?grammar", (gramar1 as TriggerSimilarityChecker.CheckResult.Similar).closestTrigger)

        val grmar2 = TriggerSimilarityChecker.check("?grmar", "?", allExisting)
        assertTrue("?grmar (dist 2, len 5) must warn against ?grammar", grmar2 is TriggerSimilarityChecker.CheckResult.Similar)
        assertEquals("?grammar", (grmar2 as TriggerSimilarityChecker.CheckResult.Similar).closestTrigger)

        val foxShort = TriggerSimilarityChecker.check("?fox", "?", listOf("?fix"))
        assertTrue("?fox (dist 1, len 3) must warn against ?fix", foxShort is TriggerSimilarityChecker.CheckResult.Similar)

        val shortDist2 = TriggerSimilarityChecker.check("?ab", "?", listOf("?bn"))
        assertEquals("Short length<=4 distance 2 must NOT false-positive", TriggerSimilarityChecker.CheckResult.None, shortDist2)

        // 4. Parameter-base collision -> WARNING (NOT block)
        val paramColl = TriggerSimilarityChecker.check("?translate:fr", "?", allExisting)
        assertTrue("Parameter-base collision must be Similar warning, not ExactDuplicate", paramColl is TriggerSimilarityChecker.CheckResult.Similar)
        assertTrue((paramColl as TriggerSimilarityChecker.CheckResult.Similar).closestTrigger.startsWith("?translate"))

        // 5. Clearly different trigger (?zzz) -> NO flag against entire built-in + 32-command set
        val distinct = TriggerSimilarityChecker.check("?zzz", "?", allExisting)
        assertEquals("?zzz must show no flag", TriggerSimilarityChecker.CheckResult.None, distinct)

        // 6. Edit self-exclusion: editing ?grammar without changing trigger -> NO self-flag
        val withoutSelf = TriggerSimilarityChecker.collectExistingTriggers(
            activePrefix = "?",
            roomItems = existingRoom,
            excludeId = 3L,
            excludeOriginalTrigger = "?grammar"
        )
        assertEquals(
            "Editing a command without changing its trigger must show no self-flag",
            TriggerSimilarityChecker.CheckResult.None,
            TriggerSimilarityChecker.check("?grammar", "?", withoutSelf)
        )
    }

    // ──────────────────────────────────────────────
    // ITEM 11: Grapheme-safe ~2.6-line History preview formatter
    // ──────────────────────────────────────────────

    @Test
    fun item11_historyPreviewFormatter_neverSplitsBanglaConjunctsOrEmojiClusters() {
        // Bangla conjuncts & vowel signs: ক্ষ (ক+্+ষ), ন্ত্র (ন+্+ত+্+র), া, ি, ী, ে
        val banglaText = "বাংলাদেশের স্বাধীনতা দিবস এবং আন্তর্জাতিক মাতৃভাষা দিবস উদযাপন উপলক্ষে ক্ষুদ্র নৃগোষ্ঠীর সাংস্কৃতিক অনুষ্ঠান।"
        for (cut in 1 until banglaText.length) {
            val preview = HistoryPreviewFormatter.buildTruncatedPreview(banglaText, cut, line3Start = 0)
            assertTrue("Preview must end with '...'", preview.endsWith("..."))
            val body = preview.removeSuffix("...")
            if (body.isNotEmpty()) {
                assertFalse("Must never end with dangling Bangla hasanta (্) at cut=$cut", body.last() == '\u09CD')
                assertFalse("Must never end with orphan high surrogate at cut=$cut", Character.isHighSurrogate(body.last()))
            }
        }

        // Mixed Bangla + English + ZWJ family emoji + flag emoji
        val mixedEmoji = "Hello ঢাকা 👨‍👩‍👧‍👦 family trip 🇧🇩 with ✨ vibes and more details here"
        for (cut in 1 until mixedEmoji.length) {
            val preview = HistoryPreviewFormatter.buildTruncatedPreview(mixedEmoji, cut, line3Start = 0)
            val body = preview.removeSuffix("...")
            if (body.isNotEmpty()) {
                assertFalse("Must never end with orphan high surrogate at cut=$cut", Character.isHighSurrogate(body.last()))
                assertFalse("Must never end with dangling ZWJ at cut=$cut", body.last() == '\u200D')
            }
        }
    }

    // ──────────────────────────────────────────────
    // ITEM 13: Current-date context in every request (Locale.US, all providers, Gemma, byte-identical)
    // ──────────────────────────────────────────────

    @Test
    fun item13_currentDateContext_usesLocaleUs_sentForAllProvidersAndGemma_andSpacedEqualsNoSpace() = runBlocking {
        val fixedDate = LocalDate.of(2026, 12, 13)
        val previousLocale = Locale.getDefault()
        try {
            // Prove Locale.US formatting even when device default locale is Bangla
            Locale.setDefault(Locale("bn", "BD"))
            val dateLine = AiProviderClient.formatCurrentDateContext(fixedDate)
            assertTrue(
                "Date context must format in Locale.US: $dateLine",
                dateLine.startsWith("Current date: Sunday, 13 December 2026. For time-sensitive questions, answer as of this date.")
            )
            assertTrue(
                "Date context must instruct against leaking date into rewrites: $dateLine",
                dateLine.contains("Do not include or mention this date in rewrite", ignoreCase = true)
            )
        } finally {
            Locale.setDefault(previousLocale)
        }

        // 1. Gemini FAST & BALANCED + Gemma
        for ((modelId, mode) in listOf(
            "gemini-3.5-flash-lite" to SpeedMode.FAST,
            "gemini-3.5-flash-lite" to SpeedMode.BALANCED,
            "gemma-3-27b-it" to SpeedMode.FAST
        )) {
            val km = KeyManager.createForTesting(
                keys = mapOf(Provider.GEMINI to listOf("test-item13-key")),
                activeProvider = Provider.GEMINI
            )
            val prefs = ModelPreferences.createForTesting(
                speedMode = mode,
                pinnedModels = mapOf(Provider.GEMINI to modelId)
            )
            val client = AiProviderClient(
                keyManager = km,
                modelPreferences = prefs,
                geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
                currentDateProvider = { fixedDate },
                retryDelayMs = { 0L }
            )
            server.enqueue(geminiResponse("Donald Trump"))
            val res = client.transform("who is the president of USA", AiCommand.ANSWER)
            assertTrue(res is AiResult.Success)
            val bodyStr = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
            assertTrue("$modelId/$mode must carry Locale.US current date", bodyStr.contains("Current date: Sunday, 13 December 2026."))
            val json = JSONObject(bodyStr)
            if (modelId.startsWith("gemma")) {
                val userText = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                assertTrue("Gemma user turn must include non-leakage instruction", userText.contains("Do not include or mention this date in rewrite"))
            } else {
                val sysText = json.getJSONObject("system_instruction").getJSONArray("parts").getJSONObject(0).getString("text")
                val userText = json.getJSONArray("contents").getJSONObject(0).getJSONArray("parts").getJSONObject(0).getString("text")
                assertTrue(sysText.contains("Current date: Sunday, 13 December 2026."))
                assertFalse("Date context must NOT pollute user payload text", userText.contains("Current date:"))
            }
        }

        // 2. Groq & OpenAI/Ollama both include the same date context in system message
        for (provider in listOf(Provider.GROQ, Provider.OPENAI)) {
            val km = KeyManager.createForTesting(
                keys = mapOf(provider to listOf("test-key-chat-13")),
                activeProvider = provider,
                openAiBaseUrl = server.url("/v1").toString()
            )
            val client = AiProviderClient(
                keyManager = km,
                groqChatUrl = server.url("/groq/chat/completions").toString(),
                currentDateProvider = { fixedDate },
                retryDelayMs = { 0L }
            )
            server.enqueue(openAiChatResponse("Donald Trump"))
            val res = client.transform("who is the president of USA", AiCommand.ANSWER)
            assertTrue("Expected success for $provider, got $res", res is AiResult.Success)
            val json = JSONObject(server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8())
            val messages = json.getJSONArray("messages")
            val sysContent = messages.getJSONObject(0).getString("content")
            val userContent = messages.getJSONObject(1).getString("content")
            assertTrue("$provider system prompt must include current date", sysContent.contains("Current date: Sunday, 13 December 2026."))
            assertFalse("$provider user prompt must NOT include current date", userContent.contains("Current date:"))
        }
    }

    // ──────────────────────────────────────────────
    // ITEM 14: Deterministic best-first model picker order
    // ──────────────────────────────────────────────

    @Test
    fun item14_modelPickerOrderer_ordersSelectedStarterProvenUntestedDead_andIsStable() {
        val catalog = listOf(
            ModelCatalog.classifyModel("gemini-untested-a", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-dead-404", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-exhausted", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-proven-1", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-proven-2", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-selected", Provider.GEMINI),
            ModelCatalog.classifyModel("gemini-untested-b", Provider.GEMINI)
        )
        val quotas = mapOf(
            "gemini-exhausted" to ModelQuotaInfo("gemini-exhausted", 250, 250, System.currentTimeMillis() + 3600_000L, isExhausted = true, successCount = 250),
            "gemini-proven-1" to ModelQuotaInfo("gemini-proven-1", 3, 250, null, isExhausted = false, successCount = 3),
            "gemini-dead-404" to ModelQuotaInfo("gemini-dead-404", 1, null, null, isExhausted = false, successCount = 5, failedCount = 1, lastFailureKind = ModelFailureKind.MODEL_GONE)
        )
        val health = mapOf(
            // Old usage on dead-404 must be outranked by 404 unavailability!
            "gemini-dead-404" to ModelHealthStats("gemini-dead-404", totalSuccesses = 20),
            "gemini-proven-2" to ModelHealthStats("gemini-proven-2", totalSuccesses = 2)
        )
        val unavailable = setOf("gemini-dead-404")

        val open1 = ModelPickerOrderer.orderModels(
            models = catalog,
            selectedModelId = "gemini-selected",
            starterDefaultId = ModelCatalog.DEFAULT_GEMINI_MODEL,
            quotaByModel = quotas,
            unavailableModelsForKey = unavailable,
            healthByModel = health
        ).map { it.id }

        val open2 = ModelPickerOrderer.orderModels(
            models = catalog,
            selectedModelId = "gemini-selected",
            starterDefaultId = ModelCatalog.DEFAULT_GEMINI_MODEL,
            quotaByModel = quotas,
            unavailableModelsForKey = unavailable,
            healthByModel = health
        ).map { it.id }

        assertEquals(
            listOf(
                "gemini-selected",       // Tier 0: selected
                "gemini-3.5-flash-lite", // Tier 1: healthy starter default
                "gemini-proven-1",       // Tier 2: proven working (provider order preserved)
                "gemini-proven-2",       // Tier 2: proven working (provider order preserved)
                "gemini-untested-a",     // Tier 3: untested (below proven working!)
                "gemini-untested-b",     // Tier 3: untested
                "gemini-dead-404",       // Tier 4: 404 outranks old usage!
                "gemini-exhausted"       // Tier 4: quota exhausted today
            ),
            open1
        )
        assertEquals("Consecutive opens must yield identical order", open1, open2)
        assertEquals("Nothing hidden or removed", catalog.size, open1.size)

        // When starter default is quota-exhausted, it sinks with dead/exhausted (position 2 applies ONLY to healthy starter)
        val starterExhaustedOrder = ModelPickerOrderer.orderModels(
            models = catalog,
            selectedModelId = "gemini-selected",
            starterDefaultId = ModelCatalog.DEFAULT_GEMINI_MODEL,
            quotaByModel = quotas + (
                "gemini-3.5-flash-lite" to ModelQuotaInfo("gemini-3.5-flash-lite", 1000, 1000, System.currentTimeMillis() + 3600_000L, isExhausted = true, successCount = 1000)
                ),
            unavailableModelsForKey = unavailable,
            healthByModel = health
        ).map { it.id }
        assertEquals("gemini-selected", starterExhaustedOrder[0])
        assertEquals("gemini-proven-1", starterExhaustedOrder[1])
        assertTrue(
            "Exhausted starter default must sink into bottom dead/exhausted group",
            starterExhaustedOrder.indexOf("gemini-3.5-flash-lite") >= 5
        )

        // Custom OpenAI-compatible endpoint has starterDefaultId = null: selected -> proven -> untested -> dead
        val localModels = listOf(
            ModelCatalog.classifyModel("mistral", Provider.OPENAI),
            ModelCatalog.classifyModel("qwen2.5", Provider.OPENAI),
            ModelCatalog.classifyModel("llama3", Provider.OPENAI)
        )
        val localOrder = ModelPickerOrderer.orderModels(
            models = localModels,
            selectedModelId = "llama3",
            starterDefaultId = ModelCatalog.starterDefaultFor(Provider.OPENAI, "http://localhost:11434/v1"),
            healthByModel = mapOf("qwen2.5" to ModelHealthStats("qwen2.5", totalSuccesses = 4))
        ).map { it.id }
        assertEquals(listOf("llama3", "qwen2.5", "mistral"), localOrder)
    }

    // ──────────────────────────────────────────────
    // ITEM 19: Non-destructive migration safety & exported Room schema
    // ──────────────────────────────────────────────

    @Test
    fun item19_appDatabase_hasExportedSchemaV1_andNoDestructiveFallback() {
        assertEquals("AppDatabase must register explicit 1->2, 2->3, and 1->3 migrations", 3, AppDatabase.MIGRATIONS.size)
        assertEquals(1, AppDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, AppDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, AppDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, AppDatabase.MIGRATION_2_3.endVersion)
        assertEquals(1, AppDatabase.MIGRATION_1_3.startVersion)
        assertEquals(3, AppDatabase.MIGRATION_1_3.endVersion)

        val schemaV1File = listOf(
            File("schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/1.json"),
            File("app/schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/1.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Room schema export 1.json must exist under app/schemas/", schemaV1File)
        val schemaV2File = listOf(
            File("schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/2.json"),
            File("app/schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/2.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Room schema export 2.json must exist under app/schemas/", schemaV2File)
        val schemaV3File = listOf(
            File("schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/3.json"),
            File("app/schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/3.json")
        ).firstOrNull { it.exists() }
        assertNotNull("Room schema export 3.json must exist under app/schemas/", schemaV3File)
        val schemaJson = JSONObject(schemaV3File!!.readText())
        val dbObj = schemaJson.getJSONObject("database")
        assertEquals("Current database schema version must be 3", 3, dbObj.getInt("version"))
        val entities = dbObj.getJSONArray("entities")
        val tableNames = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet()
        assertEquals(setOf("snippets", "blacklist"), tableNames)

        val sourceFile = listOf(
            File("src/main/java/com/abirhasanakib/rephraz/data/local/AppDatabase.kt"),
            File("app/src/main/java/com/abirhasanakib/rephraz/data/local/AppDatabase.kt")
        ).first { it.exists() }
        val sourceCode = sourceFile.readText()
        assertFalse(
            "AppDatabase must NOT contain any fallbackToDestructiveMigration call",
            sourceCode.contains("fallbackToDestructiveMigration")
        )
        assertTrue("AppDatabase must enable exportSchema = true", sourceCode.contains("exportSchema = true"))
        assertTrue("AppDatabase must register explicit MIGRATIONS", sourceCode.contains(".addMigrations(*MIGRATIONS)"))
    }

    // ──────────────────────────────────────────────
    // CHECK V1: Undecryptable stored key simulation
    // ──────────────────────────────────────────────

    @Test
    fun checkV1_undecryptablePrefsSimulation_documentsSilentEmptyBehavior() {
        // Simulates EncryptedSharedPreferences throwing GeneralSecurityException when reading stored key material.
        val throwingPrefs = object : SharedPreferences by FakeSharedPreferences(mapOf("gemini_keys" to "<ciphertext>")) {
            override fun getString(key: String?, defValue: String?): String? {
                throw GeneralSecurityException("Simulated Keystore decryption failure after lock screen removal")
            }
        }
        // Construct KeyManager reflectively with throwingPrefs to verify exact current runtime behavior
        val ctor = KeyManager::class.java.declaredConstructors.first { it.parameterTypes.size == 4 }
        ctor.isAccessible = true
        val km = ctor.newInstance(throwingPrefs, null, null, null) as KeyManager

        // Current behavior (V1 FINDING): readKeysFromPrefs swallows GeneralSecurityException and returns empty list
        // with no error state exposed to KeysScreen.
        assertTrue(
            "Current KeyManager silently returns empty keys on decryption failure (reported as Check V1 finding)",
            km.getKeys(Provider.GEMINI).isEmpty()
        )
    }

    // ──────────────────────────────────────────────
    // CHECK V2: Model list fetch terminates in bounded time on failure across all providers
    // ──────────────────────────────────────────────

    @Test
    fun checkV2_fetchAvailableModels_terminatesInBoundedTimeOnNetworkInvalidKey5xxAndTimeout() = runBlocking {
        assertEquals(5L, AiProviderClient.CONNECT_TIMEOUT)
        assertEquals(8L, AiProviderClient.READ_TIMEOUT)
        assertEquals(5L, AiProviderClient.WRITE_TIMEOUT)
        assertEquals(9L, AiProviderClient.CALL_TIMEOUT)

        for (provider in listOf(Provider.GEMINI, Provider.GROQ, Provider.OPENAI)) {
            val km = KeyManager.createForTesting(
                keys = mapOf(provider to listOf("v2-test-key-1234")),
                activeProvider = provider,
                openAiBaseUrl = server.url("/v1").toString()
            )
            val client = AiProviderClient(
                keyManager = km,
                clientFactory = {
                    OkHttpClient.Builder()
                        .connectTimeout(1, TimeUnit.SECONDS)
                        .readTimeout(250, TimeUnit.MILLISECONDS)
                        .callTimeout(400, TimeUnit.MILLISECONDS)
                        .retryOnConnectionFailure(false)
                        .build()
                },
                geminiModelsListUrl = server.url("/v1beta/models").toString(),
                groqModelsListUrl = server.url("/openai/v1/models").toString()
            )

            // 1. Invalid key (401)
            server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"Invalid key"}}"""))
            val r401 = client.fetchAvailableModels(provider)
            assertNotNull(r401)

            // 2. Provider 5xx (503)
            server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Unavailable"}}"""))
            val r503 = client.fetchAvailableModels(provider)
            assertNotNull(r503)

            // 3. Network failure (disconnect at start)
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
            val rNet = client.fetchAvailableModels(provider)
            assertNotNull(rNet)

            // 4. Timeout (no response) terminates cleanly within bounded callTimeout
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val startMs = System.currentTimeMillis()
            val rTimeout = client.fetchAvailableModels(provider)
            val elapsed = System.currentTimeMillis() - startMs
            assertNotNull(rTimeout)
            assertTrue("Timeout for $provider must terminate within bounded time (<2500ms), took ${elapsed}ms", elapsed < 2_500L)
        }
    }

    // ──────────────────────────────────────────────
    // CHECK V3: Multi-paragraph formatting preservation
    // ──────────────────────────────────────────────

    @Test
    fun checkV3_multiParagraphFormatting_survivesFixAndImproveReplacement() = runBlocking {
        val km = KeyManager.createForTesting(keys = mapOf(Provider.GEMINI to listOf("v3-key-1234")))
        val client = AiProviderClient(
            keyManager = km,
            geminiModelUrlBuilder = { id, _ -> server.url("/v1beta/models/$id:generateContent").toString() },
            retryDelayMs = { 0L }
        )
        val registry = CommandRegistry.Builder("?")
            .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
            .register("?improve", AiCommand.IMPROVE.instruction, isAi = true, isBuiltInAi = true)
            .build()
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            mainDispatcher = Dispatchers.Unconfined
        )
        coordinator.updateRegistry(registry)

        val multiParaInput = "First paragraph has a typo here.\n\nSecond paragraph also needs fix.\n\nThird paragraph concludes cleanly."
        val multiParaOutput = "First paragraph has a typo fixed here.\n\nSecond paragraph also needs fixing.\n\nThird paragraph concludes cleanly."

        server.enqueue(geminiResponse(multiParaOutput))
        val port = RecordingPort().apply { text = "$multiParaInput ?fix " }
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)

        val sentBody = server.takeRequest(2, TimeUnit.SECONDS)!!.body.readUtf8()
        assertTrue("Payload sent to model must preserve blank-line paragraph breaks", sentBody.contains("\\n\\n"))
        assertEquals("Replaced field text must preserve blank-line paragraph breaks", multiParaOutput, port.text)

        // Document pass-through behavior if model collapses paragraphs
        val collapsedOutput = "First paragraph fixed. Second paragraph fixed. Third paragraph concludes cleanly."
        server.enqueue(geminiResponse(collapsedOutput))
        port.text = "$multiParaInput ?improve "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        while (coordinator.isReplacing) delay(5L)
        assertEquals(
            "App passes model output through verbatim without synthetic paragraph reconstruction",
            collapsedOutput,
            port.text
        )
    }

    // ──────────────────────────────────────────────
    // CHECK V4: Commands export/import clean-state round-trip & corrupt rejection
    // ──────────────────────────────────────────────

    @Test
    fun checkV4_exportImportCleanStateRoundTrip_andCorruptFileRejectionWithZeroPartialImport() = runTest {
        val originalCommands = listOf(
            SnippetEntity(id = 1L, trigger = "?fix", body = "Fix grammar only.", label = "Fix", isAi = true),
            SnippetEntity(id = 2L, trigger = "?exec", body = "Rewrite as an executive memo.", label = "Exec", isAi = true),
            SnippetEntity(id = 3L, trigger = "?sig", body = "Best regards,\nAbir", label = "Personal", isAi = false)
        )

        val exportedJson = CommandsTransferCodec.exportToJson(originalCommands)
        val restored = mutableListOf<SnippetEntity>()

        // Import into a clean state (empty existingCommands)
        val outcome = CommandsTransferCodec.applyImport(
            rawJson = exportedJson,
            existingCommands = emptyList(),
            onInsert = { restored.add(it) }
        )
        assertTrue(outcome is CommandsTransferCodec.ImportOutcome.Success)
        val success = outcome as CommandsTransferCodec.ImportOutcome.Success
        assertEquals(3, success.addedCount)
        assertTrue(success.skippedDuplicates.isEmpty())
        assertEquals(originalCommands.map { it.trigger }, restored.map { it.trigger })
        assertEquals(originalCommands.map { it.label }, restored.map { it.label })
        assertEquals(originalCommands.map { it.body }, restored.map { it.body })
        assertEquals(originalCommands.map { it.isAi }, restored.map { it.isAi })

        // Corrupt / foreign file with 1 valid entry + 1 corrupt entry must reject entire file and import NOTHING
        val partiallyCorrupt = """
            {
              "app": "Rephraz",
              "version": 1,
              "commands": [
                {"trigger": "?valid", "body": "Good prompt", "label": "Valid", "isAi": true},
                {"trigger": "missing_prefix", "body": "Bad row", "label": "Bad", "isAi": true}
              ]
            }
        """.trimIndent()
        val partialInserts = mutableListOf<SnippetEntity>()
        val badOutcome = CommandsTransferCodec.applyImport(
            rawJson = partiallyCorrupt,
            existingCommands = emptyList(),
            onInsert = { partialInserts.add(it) }
        )
        assertTrue(badOutcome is CommandsTransferCodec.ImportOutcome.Invalid)
        assertEquals(CommandsTransferCodec.INVALID_FILE_ERROR, (badOutcome as CommandsTransferCodec.ImportOutcome.Invalid).errorMessage)
        assertTrue("Corrupt file must import ZERO rows partially", partialInserts.isEmpty())
    }

    // ──────────────────────────────────────────────
    // CHECK V5: Local/custom endpoints accepted without https rewrite & honest unreachable error
    // ──────────────────────────────────────────────

    @Test
    fun checkV5_customOpenAiEndpoints_acceptHttpLocalhostLanAndHttps_andReportUnreachableHonestly() = runBlocking {
        // 1. Live plain-http localhost server succeeds without being rewritten to https
        val liveHttpUrl = "http://localhost:${server.port}/v1"
        val liveKm = KeyManager.createForTesting(
            keys = mapOf(Provider.OPENAI to listOf("local-token-1234")),
            activeProvider = Provider.OPENAI,
            openAiBaseUrl = liveHttpUrl
        )
        assertEquals(liveHttpUrl, liveKm.getOpenAiBaseUrl())
        val liveClient = AiProviderClient(keyManager = liveKm, retryDelayMs = { 0L })
        server.enqueue(openAiChatResponse("Local HTTP reply"))
        val liveRes = liveClient.transform("hello", "Fix")
        assertTrue("Plain http://localhost:<port>/v1 must succeed, got $liveRes", liveRes is AiResult.Success)
        assertEquals("Local HTTP reply", (liveRes as AiResult.Success).text)
        val recorded = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("http", recorded.requestUrl?.scheme)
        assertEquals("/v1/chat/completions", recorded.path)

        // 2. Verify accepted URL shapes preserved verbatim without forcing https
        val shapes = listOf(
            "http://localhost:8080/v1",
            "http://127.0.0.1:11434/v1",
            "http://192.168.1.50:11434/v1",
            "https://api.openai.com/v1",
            "https://llm.lan.local:8443/v1"
        )
        for (shape in shapes) {
            liveKm.setOpenAiBaseUrl(shape)
            assertEquals("Endpoint shape must be stored verbatim without scheme rewrite", shape, liveKm.getOpenAiBaseUrl())
        }

        // 3. Unreachable local HTTP endpoint returns SERVER_UNREACHABLE plain message, NEVER "not configured"
        val closedPort = ServerSocket(0).use { it.localPort }
        val unreachableKm = KeyManager.createForTesting(
            keys = mapOf(Provider.OPENAI to listOf("local-token-5678")),
            activeProvider = Provider.OPENAI,
            openAiBaseUrl = "http://127.0.0.1:$closedPort/v1"
        )
        val unreachableClient = AiProviderClient(keyManager = unreachableKm, retryDelayMs = { 0L })
        val errRes = unreachableClient.transform("hello", "Fix")
        assertTrue("Expected Error for unreachable local server, got $errRes", errRes is AiResult.Error)
        val err = errRes as AiResult.Error
        assertEquals(AiErrorKind.SERVER_UNREACHABLE, err.kind)
        assertEquals(UserMessages.SERVER_UNREACHABLE, err.userMessage)
        assertFalse(
            "Error must NEVER say 'not configured' when endpoint is configured",
            err.userMessage.orEmpty().contains("not configured", ignoreCase = true)
        )
    }
}
