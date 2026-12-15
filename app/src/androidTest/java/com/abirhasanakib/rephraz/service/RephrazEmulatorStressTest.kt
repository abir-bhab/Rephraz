// app/src/androidTest/java/com/abirhasanakib/rephraz/service/RephrazEmulatorStressTest.kt
package com.abirhasanakib.rephraz.service
import com.abirhasanakib.rephraz.settleUi

import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.abirhasanakib.rephraz.RephrazApp
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.debug.TestEditorActivity
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.engine.SetupManager
import com.abirhasanakib.rephraz.engine.SpeedMode
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit

/**
 * End-to-end Android emulator instrumentation stress test exercising the REAL
 * [TextReplaceService] AccessibilityService, real Android [android.widget.EditText],
 * real `ACTION_SET_TEXT` + `ACTION_SET_SELECTION`, real [ClipboardManager], and real
 * [AiProviderClient] over loopback HTTP against [MockWebServer].
 */
@RunWith(AndroidJUnit4::class)
class RephrazEmulatorStressTest {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var testQuotaTracker: QuotaTracker
    private lateinit var testModelPreferences: ModelPreferences
    private var previousEnabledServices: String = ""
    private var previousAccessibilityEnabled: String = ""

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val serviceComponent = "${targetContext.packageName}/${TextReplaceService::class.java.name}"

        runShell("settings put global hide_error_dialogs 1")
        runShell("input keyevent KEYCODE_WAKEUP")
        runShell("wm dismiss-keyguard")
        runShell("cmd statusbar collapse")
        runShell("am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
        runShell("appops set ${targetContext.packageName} ACCESS_RESTRICTED_SETTINGS allow")

        previousEnabledServices = runShell("settings get secure enabled_accessibility_services").trim()
        previousAccessibilityEnabled = runShell("settings get secure accessibility_enabled").trim()

        // Force a clean bind cycle if the service was already bound
        if (TextReplaceService.instance != null) {
            runShell("settings delete secure enabled_accessibility_services")
            waitUntil(timeoutMs = 5_000L, description = "TextReplaceService unbind before test") {
                TextReplaceService.instance == null
            }
            ServiceDiagnostics.resetAll()
        }

        // Enable our debug TextReplaceService via UiAutomation shell command
        runShell("settings put secure enabled_accessibility_services $serviceComponent")
        runShell("settings put secure accessibility_enabled 1")

        // Wait up to 20s for Android to bind TextReplaceService and load commands
        waitUntil(timeoutMs = 20_000L, description = "TextReplaceService onServiceConnected + commands ready") {
            val svc = TextReplaceService.instance
            svc != null && svc.getCoordinatorForTesting().commandRegistry.sortedTriggers.isNotEmpty()
        }

        // Allow our debug TestEditorActivity (in com.abirhasanakib.rephraz.debug) to be processed by the service
        TextReplaceService.setAllowSelfPackageForTesting(true)

        // Start MockWebServer on loopback and wire a real AiProviderClient with tight test timeouts
        mockWebServer = MockWebServer()
        mockWebServer.start(InetAddress.getByName("127.0.0.1"), 0)

        val keyManager = KeyManager.createForTesting(
            keys = mapOf(KeyManager.Provider.GEMINI to listOf("emulator-test-key-4321")),
            activeProvider = KeyManager.Provider.GEMINI
        )
        testQuotaTracker = QuotaTracker.createForTesting()
        testModelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST)
        val testClient = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = testQuotaTracker,
            modelPreferences = testModelPreferences,
            clientFactory = {
                OkHttpClient.Builder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(1200, TimeUnit.MILLISECONDS)
                    .writeTimeout(2, TimeUnit.SECONDS)
                    .callTimeout(3000, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(true)
                    .build()
            },
            geminiModelUrlBuilder = { modelId, _ ->
                mockWebServer.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { 50L },
            onDiagnostic = { tag, detail -> ServiceDiagnostics.log(tag, detail) }
        )
        TextReplaceService.setClientOverrideForTesting(testClient)
    }

    @After
    fun tearDown() {
        TextReplaceService.clearClientOverrideForTesting()
        TextReplaceService.setAllowSelfPackageForTesting(false)
        if (::mockWebServer.isInitialized) {
            runCatching { mockWebServer.shutdown() }
        }
        // Restore prior accessibility settings cleanly
        if (previousEnabledServices.isBlank() || previousEnabledServices == "null") {
            runShell("settings delete secure enabled_accessibility_services")
        } else {
            runShell("settings put secure enabled_accessibility_services $previousEnabledServices")
        }
        if (previousAccessibilityEnabled.isBlank() || previousAccessibilityEnabled == "null") {
            runShell("settings put secure accessibility_enabled 0")
        } else {
            runShell("settings put secure accessibility_enabled $previousAccessibilityEnabled")
        }
    }

    @Test
    fun twentyPlusConsecutiveReplacements_includingTimeoutRecoveryAndAllKeyCommands() {
        val targetPackage = InstrumentationRegistry.getInstrumentation().targetContext.packageName
        // Non-blocking dispatcher: any Cycle #12 timeout retry/fallback request (body contains "will time out")
        // ALWAYS gets NO_RESPONSE without ever blocking on a QueueDispatcher or stealing Cycle #13+'s response.
        val responseQueue = ConcurrentLinkedQueue<MockResponse>()
        mockWebServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val bodyText = request.body.clone().readUtf8()
                if (bodyText.contains("will time out")) {
                    return MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)
                }
                return responseQueue.poll()
                    ?: MockResponse()
                        .setResponseCode(500)
                        .setBody("""{"error":{"message":"Unexpected request with empty test queue"}}""")
            }
        }

        ActivityScenario.launch(TestEditorActivity::class.java).use { scenario ->
            // Wait until TestEditorActivity has window focus and EditText holds input focus.
            // If a headless-emulator system dialog/keyguard steals focus, dismiss it via shell
            // (preserving FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) and re-focus the activity.
            var lastNudgeMs = System.currentTimeMillis()
            waitUntil(timeoutMs = 15_000L, description = "TestEditorActivity window & EditText focus") {
                var hasWinFocus = false
                var hasEditFocus = false
                scenario.onActivity { activity ->
                    if (!activity.editText.hasFocus()) {
                        activity.editText.requestFocus()
                    }
                    hasWinFocus = activity.hasWindowFocus()
                    hasEditFocus = activity.editText.hasFocus()
                }
                if (hasWinFocus && hasEditFocus) {
                    return@waitUntil true
                }
                val now = System.currentTimeMillis()
                if (!hasWinFocus && now - lastNudgeMs >= 2_000L) {
                    lastNudgeMs = now
                    runShell("input keyevent KEYCODE_WAKEUP")
                    runShell("wm dismiss-keyguard")
                    runShell("cmd statusbar collapse")
                    val focusInfo = queryWindowFocusSummary()
                    if (!focusInfo.contains(TestEditorActivity::class.java.simpleName)) {
                        runShell("input keyevent KEYCODE_BACK")
                        runShell("am start -n $targetPackage/${TestEditorActivity::class.java.name} --activity-single-top")
                    }
                }
                false
            }

            // ── 1. Verify NO premature firing before Space (?hum must not hijack ?human!) ──
            setEditorText(scenario, "hello wrld ?human")
            settleUi()
            assertEquals("hello wrld ?human", getEditorText(scenario))
            assertEquals("Must not call API before Space is pressed", 0, mockWebServer.requestCount)

            // ── 1b. Verify Item 2: ?fixation + Space NEVER fires, while no-space `I am happy?fix ` replaces cleanly ──
            setEditorText(scenario, "I am happy?fixation ")
            settleUi()
            assertEquals("I am happy?fixation ", getEditorText(scenario))
            assertEquals("?fixation must never call API", 0, mockWebServer.requestCount)

            responseQueue.add(geminiSuccessResponse("I am happy."))
            setEditorText(scenario, "I am happy?fix ")
            awaitReplacement(scenario, "I am happy.", "Item 2 no-space ?fix")

            // ── 1c. Verify hidden triggers (?imp, ?slgn) AND old full forms (?shorten, ?answer) NEVER fire ──
            setEditorText(scenario, "make this better ?imp ")
            settleUi()
            assertEquals("Hidden trigger ?imp must NOT fire", "make this better ?imp ", getEditorText(scenario))
            setEditorText(scenario, "that is really cool ?slgn ")
            settleUi()
            assertEquals("Hidden trigger ?slgn must NOT fire", "that is really cool ?slgn ", getEditorText(scenario))
            setEditorText(scenario, "make this shorter ?shorten ")
            settleUi()
            assertEquals("Old full form ?shorten must NOT fire", "make this shorter ?shorten ", getEditorText(scenario))
            setEditorText(scenario, "what is two plus two ?answer ")
            settleUi()
            assertEquals("Old full form ?answer must NOT fire", "what is two plus two ?answer ", getEditorText(scenario))
            assertEquals("Blocked triggers must not call API", 1, mockWebServer.requestCount)

            // ── 2. Cycles 1..5: ?human, ?fix, ?slang, ?improve, ?short ──
            val firstBatch = listOf(
                Triple("hello wrld ?human", " ", "Hey there world!"),
                Triple("i goes to store ?fix", " ", "I go to the store."),
                Triple("that is really great ?slang", " ", "yo thats fire ngl"),
                Triple("make this better ?improve", " ", "Please elevate this phrasing."),
                Triple("this is a very long sentence with filler ?short", " ", "Concise sentence.")
            )
            for ((index, spec) in firstBatch.withIndex()) {
                val (prefix, delimiter, aiOutput) = spec
                responseQueue.add(geminiSuccessResponse(aiOutput))
                setEditorText(scenario, prefix + delimiter)
                awaitReplacement(scenario, aiOutput, "Batch1 cycle #${index + 1}")
            }

            // ── 3. Cycles 6..7: Local ?undo -> ?redo chain ──
            // Current text is "Concise sentence." (from Cycle 5: "this is a very long sentence with filler" -> "Concise sentence.")
            appendEditorText(scenario, " ?undo ")
            awaitReplacement(scenario, "this is a very long sentence with filler", "Cycle 6 ?undo")

            // Typing ?red without space must NOT fire ?red while typing ?redo
            appendEditorText(scenario, " ?red")
            settleUi()
            assertTrue(getEditorText(scenario).endsWith("?red"))
            appendEditorText(scenario, "o ")
            awaitReplacement(scenario, "Concise sentence.", "Cycle 7 ?redo")

            // ── 4. Cycles 8..10: Local ?cut -> clipboard check -> ?undo -> ?redo ──
            setEditorText(scenario, "cut this exact text ?cut ")
            awaitReplacement(scenario, "", "Cycle 8 ?cut")
            val clipText = getClipboardText(scenario)
            assertEquals("cut this exact text", clipText)

            setEditorText(scenario, "?undo ")
            awaitReplacement(scenario, "cut this exact text", "Cycle 9 ?undo after ?cut")

            appendEditorText(scenario, " ?redo ")
            awaitReplacement(scenario, "", "Cycle 10 ?redo after ?cut")

            // ── 4b. Item 10 live built-ins: ?copy, ?paste, and ?replace old>new ──
            setEditorText(scenario, "copy this exact line ?copy ")
            awaitReplacement(scenario, "copy this exact line", "Item 10 ?copy keeps text and strips trigger")
            assertEquals("copy this exact line", getClipboardText(scenario))

            setEditorText(scenario, "Prefix: ?paste ")
            awaitReplacement(scenario, "Prefix: copy this exact line", "Item 10 ?paste inserts clipboard")

            setEditorText(scenario, "hello world world ?replace world>earth ")
            awaitReplacement(scenario, "hello earth earth", "Item 10 ?replace old>new")

            // ── 5. Cycle 11: Transient HTTP 503 -> automatic retry -> succeeds! ──
            responseQueue.add(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Temporarily overloaded"}}"""))
            responseQueue.add(geminiSuccessResponse("Recovered after 503"))
            setEditorText(scenario, "retry test ?fix ")
            awaitReplacement(scenario, "Recovered after 503", "Cycle 11 HTTP 503 recovery")

            // ── 6. Cycle 12: Server timeout across retries/fallbacks -> NET_RESET + releases lock ──
            // Dispatcher returns NO_RESPONSE for every request carrying "will time out".
            setEditorText(scenario, "will time out ?fix ")
            waitUntil(timeoutMs = 20_000L, description = "Cycle 12 timeout completes and releases isReplacing") {
                val svc = TextReplaceService.instance
                val snap = ServiceDiagnostics.snapshot()
                svc != null && !svc.isReplacingForTesting() &&
                    snap.any { it.contains("API_TIMEOUT") }
            }
            assertEquals("Field remains intact on timeout", "will time out ?fix ", getEditorText(scenario))

            // ── 7. Cycles 13..22: 10 MORE consecutive AI replacements after timeout (both full triggers & visible short aliases!) ──
            val postRecoveryTriggers = listOf(
                "?fix", "?improve", "?human", "?slang", "?ans",
                "?formal", "?casual", "?rephraz", "?opt", "?short"
            )
            postRecoveryTriggers.forEachIndexed { idx, trigger ->
                val cycleNum = 13 + idx
                val expected = "Post-recovery #$cycleNum via $trigger"
                responseQueue.add(geminiSuccessResponse(expected))
                setEditorText(scenario, "message $cycleNum $trigger ")
                awaitReplacement(scenario, expected, "Cycle #$cycleNum ($trigger)")
            }

            // ── 8. Final assertions: zero prompt leakage & complete Live Diagnostics ──
            var observedHistory: List<String> = emptyList()
            scenario.onActivity { activity ->
                observedHistory = activity.observedTexts.toList()
            }
            assertTrue("Should have recorded many EditText mutations", observedHistory.size >= 20)
            for (seen in observedHistory) {
                assertFalse("Instruction prompt leaked into EditText: $seen", seen.contains("Output ONLY"))
                assertFalse("Instruction prompt leaked into EditText: $seen", seen.contains("Fix grammar, spelling"))
                assertFalse("Instruction prompt leaked into EditText: $seen", seen.contains("Rewrite the text to significantly"))
            }

            val svc = TextReplaceService.instance
            assertNotNull("TextReplaceService must remain connected", svc)
            assertFalse("isReplacing must be false at end", svc!!.isReplacingForTesting())

            val logs = ServiceDiagnostics.snapshot()
            val health = ServiceDiagnostics.healthSnapshot()
            assertEquals("Service health state must be CONNECTED", "CONNECTED", health.serviceState)
            assertTrue("Diagnostics must record CONNECTED", logs.any { it.contains("CONNECTED") })
            assertTrue("Diagnostics must record API_OK", logs.any { it.contains("API_OK") })
            assertTrue("Diagnostics must record API_TIMEOUT", logs.any { it.contains("API_TIMEOUT") })
            assertTrue("Diagnostics must record NET_RESET", logs.any { it.contains("NET_RESET") })
            assertTrue("Diagnostics must record UNDO", logs.any { it.contains("UNDO") })
            assertTrue("Diagnostics must record REDO", logs.any { it.contains("REDO") })
            assertTrue("Diagnostics must record CUT", logs.any { it.contains("CUT") })
            assertTrue("Expected at least 16 successful AI cycles, got ${health.successCount}", health.successCount >= 16)
            assertTrue("Expected at least 1 NET_RESET, got ${health.netResetCount}", health.netResetCount >= 1)
            assertTrue(
                "Default Lite model quota counter must track initial requests",
                testQuotaTracker.getModelQuota(ModelCatalog.DEFAULT_GEMINI_MODEL).todayCount >= 6
            )
            val totalTrackedRequests = testQuotaTracker.snapshot().values.sumOf { it.todayCount }
            val totalTrackedSuccesses = testQuotaTracker.snapshot().values.sumOf { it.successCount }
            assertTrue(
                "Quota tracker must record all requests for the selected model (>= 16), got $totalTrackedRequests",
                totalTrackedRequests >= 16
            )
            assertTrue(
                "Quota tracker must record all honest successes for the selected model (>= 16), got $totalTrackedSuccesses",
                totalTrackedSuccesses >= 16
            )
        }
    }

    @Test
    fun manualModelSelection_daily429And404FailFast_setupDetection_andEngineSnapshot_onRealEmulator() {
        val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
        val targetPackage = targetContext.packageName

        // Verify Rule B Settings deep links resolve on API 34 and SetupManager detects running service
        val appInfoIntent = SettingsIntents.createRestrictedSettingsIntent(targetPackage)
        assertNotNull(
            "Restricted settings App Info intent must resolve on API 34",
            appInfoIntent.resolveActivity(targetContext.packageManager)
        )
        val a11yIntent = SettingsIntents.createAccessibilitySettingsIntent(targetPackage)
        assertNotNull(
            "Accessibility settings intent must resolve on API 34",
            a11yIntent.resolveActivity(targetContext.packageManager)
        )
        runShell("dumpsys deviceidle whitelist +$targetPackage")
        val setupManager = SetupManager(targetContext)
        val setupSnap = setupManager.currentState()
        assertTrue("Setup must auto-detect completion when TextReplaceService is connected and battery unrestricted", setupSnap.isSetupComplete)
        assertTrue(setupSnap.isAccessibilityRunning)
        assertTrue(setupSnap.isBatteryUnrestricted)

        ActivityScenario.launch(TestEditorActivity::class.java).use { scenario ->
            var lastNudgeMs = System.currentTimeMillis()
            waitUntil(timeoutMs = 15_000L, description = "TestEditorActivity focus for manual model test") {
                var hasWinFocus = false
                var hasEditFocus = false
                scenario.onActivity { activity ->
                    if (!activity.editText.hasFocus()) activity.editText.requestFocus()
                    hasWinFocus = activity.hasWindowFocus()
                    hasEditFocus = activity.editText.hasFocus()
                }
                if (hasWinFocus && hasEditFocus) return@waitUntil true
                val now = System.currentTimeMillis()
                if (!hasWinFocus && now - lastNudgeMs >= 2_000L) {
                    lastNudgeMs = now
                    runShell("input keyevent KEYCODE_WAKEUP")
                    runShell("wm dismiss-keyguard")
                    runShell("cmd statusbar collapse")
                }
                false
            }

            // 1. Starter default (gemini-3.5-flash-lite) hits daily-quota 429 -> 0 retries, NO automatic fallback!
            val daily429Body = """
                {
                  "error": {
                    "code": 429,
                    "message": "Quota exceeded for metric: generate_content_free_tier_requests per day",
                    "status": "RESOURCE_EXHAUSTED",
                    "details": [
                      {
                        "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                        "violations": [
                          {"quotaId": "GenerateRequestsPerDayPerProjectPerModel-FreeTier"}
                        ]
                      }
                    ]
                  }
                }
            """.trimIndent()
            mockWebServer.enqueue(MockResponse().setResponseCode(429).setBody(daily429Body))

            setEditorText(scenario, "daily quota test ?fix ")
            waitUntil(timeoutMs = 10_000L, description = "Daily 429 fail-fast on starter default") {
                val svc = TextReplaceService.instance
                testQuotaTracker.isExhausted("gemini-3.5-flash-lite") && svc != null && !svc.isReplacingForTesting()
            }

            val req1 = mockWebServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/gemini-3.5-flash-lite:generateContent", req1.path)
            assertEquals("Daily 429 must attempt ONLY the selected model (1 HTTP request)", 1, mockWebServer.requestCount)
            val req1Body = req1.body.readUtf8()
            assertFalse("Gemini 3.5 Flash-Lite must NEVER send thinkingBudget", req1Body.contains("thinkingBudget"))
            assertEquals(
                "Gemini 3.5 Flash-Lite FAST must send thinkingLevel=minimal",
                "minimal",
                JSONObject(req1Body).getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel")
            )
            assertTrue("Canonical service connection state must be true", TextReplaceService.isServiceConnected())
            assertTrue("Starter model must be marked exhausted locally", testQuotaTracker.isExhausted("gemini-3.5-flash-lite"))

            // Wait past failure cooldown before triggering next command
            Thread.sleep(1_500L)

            // 2. User manually switches to gemini-3.5-flash -> hits 404 -> 0 retries, NO fallback, persisted per key!
            testModelPreferences.setSelectedModel(KeyManager.Provider.GEMINI, "gemini-3.5-flash")
            val model404Body = """
                {
                  "error": {
                    "code": 404,
                    "message": "models/gemini-3.5-flash is not found for API version v1beta",
                    "status": "NOT_FOUND"
                  }
                }
            """.trimIndent()
            mockWebServer.enqueue(MockResponse().setResponseCode(404).setBody(model404Body))
            setEditorText(scenario, "model unavailable 404 test ?fix ")
            val keyFp = KeyManager.keyFingerprint("emulator-test-key-4321")
            waitUntil(timeoutMs = 10_000L, description = "HTTP 404 fail-fast on manually selected model") {
                val svc = TextReplaceService.instance
                testQuotaTracker.isUnavailableForKey(keyFp, "gemini-3.5-flash") && svc != null && !svc.isReplacingForTesting()
            }

            val req2 = mockWebServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/gemini-3.5-flash:generateContent", req2.path)
            assertEquals("HTTP 404 must attempt ONLY the selected model (2 total HTTP requests)", 2, mockWebServer.requestCount)
            assertTrue(
                "404 model must be persisted unavailable for active key",
                testQuotaTracker.isUnavailableForKey(keyFp, "gemini-3.5-flash")
            )

            // Wait past failure cooldown before triggering next command
            Thread.sleep(1_500L)

            // 3. User manually switches to gemini-3.8-flash -> succeeds cleanly in 1 HTTP call!
            testModelPreferences.setSelectedModel(KeyManager.Provider.GEMINI, "gemini-3.8-flash")
            mockWebServer.enqueue(geminiSuccessResponse("Direct to 3.8 Flash"))
            setEditorText(scenario, "third test ?fix ")
            awaitReplacement(scenario, "Direct to 3.8 Flash", "Manual switch to 3.8 Flash succeeds")

            val req3 = mockWebServer.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/v1beta/models/gemini-3.8-flash:generateContent", req3.path)
            assertFalse("Gemini 3.8 Flash must NEVER send thinkingBudget", req3.body.readUtf8().contains("thinkingBudget"))
            assertEquals("Exactly 3 HTTP requests total (zero retries, zero fallback)", 3, mockWebServer.requestCount)

            // 4. Verify EngineStateRepository snapshot reflects live connected service, history, last replacement & weekly usage
            val app = targetContext.applicationContext as RephrazApp
            val engineSnap = app.container.engineStateRepository.snapshot()
            assertTrue("EngineState must show service running", engineSnap.isServiceRunning)
            assertNotNull("EngineState must record lastSuccessfulReplacement", engineSnap.lastSuccessfulReplacement)
            assertEquals(targetPackage, engineSnap.lastSuccessfulReplacement?.packageName)
            assertTrue("EngineState must record history entries", engineSnap.historyEntries.isNotEmpty())
            assertTrue("EngineState must record weekly ?fix usage", (engineSnap.weeklyCommandUsageCounts["?fix"] ?: 0) >= 1)
        }
    }

    private fun awaitReplacement(
        scenario: ActivityScenario<TestEditorActivity>,
        expectedText: String,
        label: String
    ) {
        waitUntil(timeoutMs = 10_000L, description = "$label -> '$expectedText'") {
            val svc = TextReplaceService.instance
            getEditorText(scenario) == expectedText && (svc != null && !svc.isReplacingForTesting())
        }
        val (selStart, selEnd) = getSelection(scenario)
        assertEquals("$label: cursor start must be at text end", expectedText.length, selStart)
        assertEquals("$label: cursor end must be at text end", expectedText.length, selEnd)
    }

    private fun setEditorText(scenario: ActivityScenario<TestEditorActivity>, value: String) {
        scenario.onActivity { activity ->
            activity.editText.requestFocus()
            activity.editText.setText(value)
            activity.editText.setSelection(value.length)
        }
    }

    private fun appendEditorText(scenario: ActivityScenario<TestEditorActivity>, suffix: String) {
        scenario.onActivity { activity ->
            activity.editText.requestFocus()
            activity.editText.append(suffix)
        }
    }

    private fun getEditorText(scenario: ActivityScenario<TestEditorActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            result = activity.editText.text?.toString() ?: ""
        }
        return result
    }

    private fun getSelection(scenario: ActivityScenario<TestEditorActivity>): Pair<Int, Int> {
        var pair = 0 to 0
        scenario.onActivity { activity ->
            pair = activity.editText.selectionStart to activity.editText.selectionEnd
        }
        return pair
    }

    private fun getClipboardText(scenario: ActivityScenario<TestEditorActivity>): String? {
        var result: String? = null
        scenario.onActivity { activity ->
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            result = cm.primaryClip?.getItemAt(0)?.coerceToText(activity)?.toString()
        }
        return result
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
        }
        return MockResponse()
            .setResponseCode(200)
            .setHeader("Content-Type", "application/json")
            .setBody(body.toString())
    }

    private fun waitUntil(timeoutMs: Long, description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(75L)
        }
        val diagnostics = ServiceDiagnostics.exportReport()
        val windowFocus = queryWindowFocusSummary()
        val focusSuffix = if (windowFocus.isNotEmpty()) "\n--- Window Focus ---\n$windowFocus" else ""
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for: $description\n$diagnostics$focusSuffix")
    }

    private fun queryWindowFocusSummary(): String = runCatching {
        runShell("dumpsys window")
            .lineSequence()
            .filter { it.contains("mCurrentFocus") || it.contains("mFocusedApp") }
            .map { it.trim() }
            .joinToString("\n")
    }.getOrDefault("")

    private fun runShell(command: String): String {
        val pfd: ParcelFileDescriptor = InstrumentationRegistry.getInstrumentation()
            .getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            .executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            BufferedReader(InputStreamReader(input)).readText()
        }
    }
}
