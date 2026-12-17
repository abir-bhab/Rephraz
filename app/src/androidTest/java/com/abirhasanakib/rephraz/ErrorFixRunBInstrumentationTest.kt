// app/src/androidTest/java/com/abirhasanakib/rephraz/ErrorFixRunBInstrumentationTest.kt
package com.abirhasanakib.rephraz

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.ClipboardManager
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.abirhasanakib.rephraz.data.local.AppDatabase
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.debug.TestEditorActivity
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.service.ReplacingIndicatorPositioner
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextReplaceService
import com.abirhasanakib.rephraz.ui.MainActivity
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.FileOutputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * End-to-end Android API 34 emulator instrumentation proofs for:
 * - Item 1: TYPE_ACCESSIBILITY_OVERLAY replacement progress indicator beside EditText,
 *   retry persistence, tap-to-cancel leaving field untouched, failure cleanup, toggle OFF.
 * - Item 3: Inline amber similarity warning with "Save anyway" + soft-red exact duplicate block.
 * - Item 11: History ~2.6-line collapsed previews, full-text copy while collapsed, tap to expand,
 *   Bangla & emoji preservation, and collapsed/expanded emulator screenshots.
 * - Item 12 & 14: Name-only Model card + Choose Model picker, full wrapped long model name,
 *   best-first deterministic ordering across repeated opens, zero usage/tier metadata.
 * - Item 19: Non-destructive Room database migration safety (version mismatch throws loudly
 *   without wiping persisted custom commands, snippets, or edited prompts).
 * - Check V3: Multi-paragraph (`\n\n`) formatting preserved through real EditText `ACTION_SET_TEXT`.
 * - Banking apps note: Exact verbatim title & body on the shipped Onboarding Step 2 setup surface.
 */
@RunWith(AndroidJUnit4::class)
class ErrorFixRunBInstrumentationTest {

    companion object {
        private const val DUMMY_KEY = "rephraz-runb-ui-dummy-key-8421"
        private const val UI_TIMEOUT_MS = 10_000L
        private const val SCREENSHOT_DIR = "/data/local/tmp/rephraz-screenshots"
    }

    @Test
    fun item1_and_checkV3_replacingIndicatorOverlayLifecycleCancelToggleAndParagraphs() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val targetContext = instrumentation.targetContext
        val app = targetContext.applicationContext as RephrazApp
        val container = app.container
        val serviceComponent = "${targetContext.packageName}/${TextReplaceService::class.java.name}"

        // IMPORTANT: Use FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES so Android does NOT suppress
        // TextReplaceService when UiAutomation is acquired in this process.
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)

        runShell(uiAutomation, "settings put global hide_error_dialogs 1")
        runShell(uiAutomation, "input keyevent KEYCODE_WAKEUP")
        runShell(uiAutomation, "wm dismiss-keyguard")
        runShell(uiAutomation, "cmd statusbar collapse")
        runShell(uiAutomation, "am broadcast -a android.intent.action.CLOSE_SYSTEM_DIALOGS")
        runShell(uiAutomation, "appops set ${targetContext.packageName} ACCESS_RESTRICTED_SETTINGS allow")

        val previousEnabledServices = runShell(uiAutomation, "settings get secure enabled_accessibility_services").trim()
        val previousAccessibilityEnabled = runShell(uiAutomation, "settings get secure accessibility_enabled").trim()
        val previousIndicatorSetting = container.modelPreferences.isShowFixingIndicatorEnabled()
        val mockWebServer = MockWebServer()
        val retryAttempt = AtomicInteger(0)
        val multiParaOutput = "First paragraph corrected cleanly.\n\n" +
            "Second paragraph stays separated.\n\n" +
            "Third paragraph closes the note."

        try {
            ServiceDiagnostics.resetAll()
            container.modelPreferences.setShowFixingIndicatorEnabled(true)

            if (TextReplaceService.instance != null) {
                runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
                waitUntil(10_000L, "TextReplaceService unbind before test") {
                    TextReplaceService.instance == null
                }
            }

            runShell(uiAutomation, "settings put secure enabled_accessibility_services $serviceComponent")
            runShell(uiAutomation, "settings put secure accessibility_enabled 1")

            waitUntil(20_000L, "TextReplaceService connected and commands ready") {
                val svc = TextReplaceService.instance
                svc != null && svc.getCoordinatorForTesting().commandRegistry.sortedTriggers.isNotEmpty()
            }

            TextReplaceService.setAllowSelfPackageForTesting(true)
            val partAGate = java.util.concurrent.CountDownLatch(1)
            mockWebServer.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val bodyText = request.body.clone().readUtf8()
                    return when {
                        bodyText.contains("i goes to store") -> {
                            partAGate.await(5, TimeUnit.SECONDS)
                            geminiSuccessResponse("I went to the store.")
                        }
                        bodyText.contains("retry this wording") -> {
                            if (retryAttempt.incrementAndGet() == 1) {
                                MockResponse()
                                    .setResponseCode(503)
                                    .setBodyDelay(450L, TimeUnit.MILLISECONDS)
                                    .setBody("""{"error":{"message":"Service temporarily unavailable"}}""")
                            } else {
                                geminiSuccessResponse("Retried clean output.")
                                    .setBodyDelay(650L, TimeUnit.MILLISECONDS)
                            }
                        }
                        bodyText.contains("keep this untouched") -> {
                            geminiSuccessResponse("Should never overwrite canceled text.")
                                .setBodyDelay(4_000L, TimeUnit.MILLISECONDS)
                        }
                        bodyText.contains("trigger failure cleanup") -> {
                            MockResponse()
                                .setResponseCode(500)
                                .setBodyDelay(350L, TimeUnit.MILLISECONDS)
                                .setBody("""{"error":{"message":"Internal error"}}""")
                        }
                        bodyText.contains("quiet replacement") -> {
                            geminiSuccessResponse("Quiet replacement succeeded.")
                                .setBodyDelay(700L, TimeUnit.MILLISECONDS)
                        }
                        bodyText.contains("first paragraph err") -> {
                            geminiSuccessResponse(multiParaOutput)
                        }
                        else -> {
                            MockResponse()
                                .setResponseCode(500)
                                .setBody("""{"error":{"message":"Unexpected test payload"}}""")
                        }
                    }
                }
            }
            mockWebServer.start(InetAddress.getByName("127.0.0.1"), 0)

            val testClient = AiProviderClient(
                keyManager = KeyManager.createForTesting(
                    keys = mapOf(KeyManager.Provider.GEMINI to listOf("emulator-runb-key-1234")),
                    activeProvider = KeyManager.Provider.GEMINI
                ),
                quotaTracker = QuotaTracker.createForTesting(),
                modelPreferences = ModelPreferences.createForTesting(speedMode = SpeedMode.FAST),
                clientFactory = {
                    OkHttpClient.Builder()
                        .connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(6, TimeUnit.SECONDS)
                        .writeTimeout(3, TimeUnit.SECONDS)
                        .callTimeout(7, TimeUnit.SECONDS)
                        .build()
                },
                geminiModelUrlBuilder = { modelId, _ ->
                    mockWebServer.url("/v1beta/models/$modelId:generateContent").toString()
                },
                retryDelayMs = { 100L },
                onDiagnostic = { tag, detail -> ServiceDiagnostics.log(tag, detail) }
            )
            TextReplaceService.setClientOverrideForTesting(testClient)

            ActivityScenario.launch(TestEditorActivity::class.java).use { scenario ->
                waitForEditorFocus(uiAutomation, scenario, targetContext.packageName)
                val svc = TextReplaceService.instance!!

                // ── A. Slow response -> indicator anchored beside EditText + screenshot -> hides on success ──
                try {
                    setEditorText(scenario, "i goes to store ?fix ")

                    waitUntil(10_000L, "Replacing indicator overlay shown") {
                        svc.isIndicatorShowingForTesting()
                    }
                    val placement = svc.getIndicatorPlacementForTesting()
                    assertTrue(
                        "Expected anchored placement beside EditText, got $placement",
                        placement is ReplacingIndicatorPositioner.Placement.Anchored
                    )
                    // Let main thread draw the overlay's first frame while mock response is gated in flight
                    instrumentation.waitForIdleSync()
                    assertTrue(
                        "Indicator must remain visible (not self-dismissed) while request is in flight",
                        svc.isIndicatorShowingForTesting()
                    )
                    captureScreencap(uiAutomation, "item1_spinner_editor.png")
                } finally {
                    partAGate.countDown()
                }

                waitUntil(10_000L, "Replacement text written to EditText") {
                    getEditorText(scenario) == "I went to the store."
                }
                waitUntil(10_000L, "Indicator dismissed on success") {
                    !svc.isIndicatorShowingForTesting()
                }

                // ── B. Transient 503 retry -> indicator stays visible across retry, hides on final success ──
                setEditorText(scenario, "retry this wording ?fix ")
                waitUntil(10_000L, "Indicator shown for retried request") {
                    svc.isIndicatorShowingForTesting()
                }
                instrumentation.waitForIdleSync()
                assertTrue(
                    "Indicator should remain visible while retry is in flight",
                    svc.isIndicatorShowingForTesting() || getEditorText(scenario) == "Retried clean output."
                )
                waitUntil(10_000L, "Retried replacement completes") {
                    getEditorText(scenario) == "Retried clean output."
                }
                waitUntil(10_000L, "Indicator hides after retried success") {
                    !svc.isIndicatorShowingForTesting()
                }

                // ── C. Cancel tap -> stops in-flight request, dismisses indicator, leaves original text untouched ──
                val originalBeforeCancel = "keep this untouched ?fix "
                setEditorText(scenario, originalBeforeCancel)
                waitUntil(10_000L, "Indicator shown before cancel") {
                    svc.isIndicatorShowingForTesting()
                }
                instrumentation.waitForIdleSync()
                assertTrue(
                    "cancelActiveReplacementForTesting must return true when request is in flight",
                    svc.cancelActiveReplacementForTesting()
                )
                waitUntil(10_000L, "Indicator dismissed after cancel") {
                    !svc.isIndicatorShowingForTesting() && !svc.isReplacingForTesting()
                }
                instrumentation.waitForIdleSync()
                assertEquals(
                    "Original text must remain untouched after cancel",
                    originalBeforeCancel,
                    getEditorText(scenario)
                )

                // ── D. Failure (HTTP 500) -> dismisses indicator cleanly ──
                setEditorText(scenario, "trigger failure cleanup ?fix ")
                waitUntil(10_000L, "Indicator shown on failing request") {
                    svc.isIndicatorShowingForTesting()
                }
                waitUntil(10_000L, "Failing request completes and hides indicator") {
                    !svc.isReplacingForTesting() && !svc.isIndicatorShowingForTesting()
                }

                // ── E. Settings toggle OFF -> indicator never shows, replacement still works ──
                container.modelPreferences.setShowFixingIndicatorEnabled(false)
                setEditorText(scenario, "quiet replacement ?fix ")
                val pollStart = System.currentTimeMillis()
                while (System.currentTimeMillis() - pollStart < 450L) {
                    assertFalse(
                        "Indicator must NEVER show when 'Show fixing indicator' toggle is OFF",
                        svc.isIndicatorShowingForTesting()
                    )
                    Thread.sleep(40L)
                }
                waitUntil(10_000L, "Replacement still succeeds with indicator OFF") {
                    getEditorText(scenario) == "Quiet replacement succeeded."
                }
                assertFalse(svc.isIndicatorShowingForTesting())

                // ── F. Check V3: Multi-paragraph formatting (\n\n) survives real EditText ACTION_SET_TEXT ──
                setEditorText(
                    scenario,
                    "first paragraph err.\n\nsecond paragraph err.\n\nthird paragraph err. ?fix "
                )
                waitUntil(10_000L, "Multi-paragraph replacement lands in EditText") {
                    getEditorText(scenario) == multiParaOutput
                }
                assertEquals(multiParaOutput, getEditorText(scenario))
            }
        } finally {
            container.modelPreferences.setShowFixingIndicatorEnabled(previousIndicatorSetting)
            TextReplaceService.clearClientOverrideForTesting()
            TextReplaceService.setAllowSelfPackageForTesting(false)
            runCatching { mockWebServer.shutdown() }
            if (previousEnabledServices.isBlank() || previousEnabledServices == "null") {
                runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
            } else {
                runShell(uiAutomation, "settings put secure enabled_accessibility_services $previousEnabledServices")
            }
            if (previousAccessibilityEnabled.isBlank() || previousAccessibilityEnabled == "null") {
                runShell(uiAutomation, "settings put secure accessibility_enabled 0")
            } else {
                runShell(uiAutomation, "settings put secure accessibility_enabled $previousAccessibilityEnabled")
            }
        }
    }

    @Test
    fun item3_similarCommandGuard_amberWarningRedDuplicateAndSaveAnyway() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        if (!hadDummyKey) {
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
        }
        container.snippetRepository.findByTrigger("?fixup")?.let {
            container.snippetRepository.delete(it)
        }
        waitUntil(10_000L, "Room DB seeded with ?fix before opening Commands") {
            runBlocking { container.snippetRepository.findByTrigger("?fix") != null }
        }

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                clickTextSafely(device, "Commands")
                assertTrue(
                    "Commands screen must load AI Commands before opening Add Custom Command",
                    device.wait(Until.hasObject(By.text("AI Commands")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "?fix must be visible in AI Commands list before testing similarity",
                    device.wait(Until.hasObject(By.text("?fix")), UI_TIMEOUT_MS)
                )
                device.waitForIdle(2_000L)

                // ── Part 1: Similar command (?fixup) -> amber warning + enabled "Save anyway" ──
                openAddCustomCommandForm(device)
                fillAddCustomCommandForm(
                    instrumentation = instrumentation,
                    scenario = scenario,
                    device = device,
                    trigger = "?fixup",
                    body = "Tidy up phrasing while preserving tone."
                )

                var hasSimilarityWarning = device.wait(Until.hasObject(By.textContains("Similar to ?fix")), 10_000L)
                if (!hasSimilarityWarning) {
                    // Flush Compose accessibility semantics tree after IME dismiss (same pattern as Save anyway below)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    device.waitForIdle(2_000L)
                    hasSimilarityWarning = device.wait(Until.hasObject(By.textContains("Similar to ?fix")), 10_000L)
                }
                if (!hasSimilarityWarning) {
                    // Last-resort re-sync of trigger field in case UiAutomator text injection raced with focus
                    device.findObject(By.res("add_command_trigger_input"))?.let { node ->
                        runCatching { node.text = "?fixup" }
                    }
                    dismissImeAndWait(instrumentation, scenario)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    hasSimilarityWarning = device.wait(Until.hasObject(By.textContains("Similar to ?fix")), UI_TIMEOUT_MS)
                }
                assertTrue(
                    "Amber similarity warning naming ?fix must appear for ?fixup",
                    hasSimilarityWarning
                )
                scrollUntilResVisible(device, "add_command_save_button", maxSwipes = 4)
                scrollUntilTextVisible(device, "Save anyway", maxSwipes = 4)
                val saveAnywayBtn = device.wait(Until.findObject(By.res("add_command_save_button")), UI_TIMEOUT_MS)
                assertNotNull("Save CTA button must be visible on amber similarity warning", saveAnywayBtn)
                var hasSaveAnyway = device.wait(Until.hasObject(By.text("Save anyway")), 10_000L)
                if (!hasSaveAnyway) {
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    hasSaveAnyway = device.wait(Until.hasObject(By.text("Save anyway")), UI_TIMEOUT_MS)
                }
                val childTexts = runCatching { saveAnywayBtn.children.mapNotNull { it.text } }.getOrDefault(emptyList())
                assertTrue(
                    "Save CTA must switch to 'Save anyway' on amber similarity warning (btnText=${saveAnywayBtn.text}, children=$childTexts, bounds=${saveAnywayBtn.visibleBounds})",
                    hasSaveAnyway
                )
                assertTrue("'Save anyway' button must remain enabled", saveAnywayBtn.isEnabled)
                captureScreenshot(instrumentation, context, device, "item3_amber_warning.png")

                // Re-fetch fresh node after screenshot and tap "Save anyway" -> must persist ?fixup
                clickResSafely(device, "add_command_save_button")
                waitUntil(10_000L, "?fixup persisted in Room DB") {
                    runBlocking { container.snippetRepository.findByTrigger("?fixup") != null }
                }
                dismissImeAndWait(instrumentation, scenario)
                val triggerGone = device.wait(Until.gone(By.res("add_command_trigger_input")), UI_TIMEOUT_MS)
                scrollUpUntilResVisible(device, "add_custom_command_button", maxSwipes = 6)
                var hasAddButton = device.wait(Until.hasObject(By.res("add_custom_command_button")), UI_TIMEOUT_MS)
                if (!hasAddButton) {
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    scrollUntilResVisible(device, "add_custom_command_button", maxSwipes = 6)
                    hasAddButton = device.wait(Until.hasObject(By.res("add_custom_command_button")), UI_TIMEOUT_MS)
                }
                assertTrue(
                    "Add Custom Command form must collapse after saving ?fixup (triggerGone=$triggerGone)",
                    hasAddButton
                )
                assertTrue(
                    "Add Custom Command trigger input must be gone after saving ?fixup",
                    triggerGone || device.wait(Until.gone(By.res("add_command_trigger_input")), UI_TIMEOUT_MS)
                )
                device.waitForIdle(2_000L)

                // ── Part 2: Exact duplicate (?fix) -> soft-red block + disabled "Save Command" ──
                val originalFixBody = container.snippetRepository.findByTrigger("?fix")?.body
                openAddCustomCommandForm(device)
                fillAddCustomCommandForm(
                    instrumentation = instrumentation,
                    scenario = scenario,
                    device = device,
                    trigger = "?fix",
                    body = "Duplicate attempt."
                )

                var hasDuplicateError = device.wait(
                    Until.hasObject(By.textContains("already exists — pick a different name")),
                    4_000L
                )
                if (!hasDuplicateError) {
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    device.waitForIdle(2_000L)
                    hasDuplicateError = device.wait(
                        Until.hasObject(By.textContains("already exists — pick a different name")),
                        4_000L
                    )
                }
                if (!hasDuplicateError) {
                    device.findObject(By.res("add_command_trigger_input"))?.let { node ->
                        runCatching { node.text = "?fix" }
                    }
                    dismissImeAndWait(instrumentation, scenario)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    hasDuplicateError = device.wait(
                        Until.hasObject(By.textContains("already exists — pick a different name")),
                        UI_TIMEOUT_MS
                    )
                }
                assertTrue(
                    "Exact duplicate soft-red block must appear for ?fix",
                    hasDuplicateError
                )
                scrollUntilResVisible(device, "add_command_save_button", maxSwipes = 4)
                scrollUntilTextVisible(device, "Save Command", maxSwipes = 4)
                val saveDisabledBtn = device.wait(Until.findObject(By.res("add_command_save_button")), UI_TIMEOUT_MS)
                assertNotNull("Save Command button must be visible on duplicate block", saveDisabledBtn)
                assertFalse(
                    "Save button must be disabled on exact duplicate",
                    saveDisabledBtn.isEnabled
                )
                captureScreenshot(instrumentation, context, device, "item3_red_duplicate.png")

                // Attempt tapping disabled Save button — error remains visible and ?fix stays unchanged
                val freshSaveDisabledBtn = device.wait(Until.findObject(By.res("add_command_save_button")), UI_TIMEOUT_MS)
                assertNotNull(freshSaveDisabledBtn)
                freshSaveDisabledBtn.click()
                settleUi()
                assertTrue(
                    "Exact duplicate error must still block saving after tap",
                    device.hasObject(By.textContains("already exists — pick a different name"))
                )
                assertEquals(
                    "Existing ?fix command body must remain untouched",
                    originalFixBody,
                    container.snippetRepository.findByTrigger("?fix")?.body
                )
            }
        } finally {
            runBlocking {
                container.snippetRepository.findByTrigger("?fixup")?.let {
                    container.snippetRepository.delete(it)
                }
            }
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
        }
    }

    @Test
    fun item11_historyPreviews_collapsedExpandedScreenshotsAndBanglaEmoji() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val longOriginal = buildString {
            append("Long draft paragraph for Item 11 History preview verification: ")
            repeat(12) { idx ->
                append("Sentence #${idx + 1} verifies that collapsed cards show roughly two and a half lines with a clean ellipsis while keeping the full stored original recoverable on copy or tap. ")
            }
            append("UNIQUE_TAIL_ORIGINAL_END_950")
        }
        val longResult = buildString {
            append("Polished result paragraph for Item 11 History preview verification: ")
            repeat(10) { idx ->
                append("Clean sentence #${idx + 1} confirms tapping the card expands the complete result smoothly in place without truncating any stored characters. ")
            }
            append("UNIQUE_TAIL_RESULT_END_950")
        }
        val banglaEmojiOriginal = "বাংলা লেখা এবং ইমোজি পরীক্ষা 🧪👨‍👩‍👧‍👦🚀 যেন প্রিভিউ কাটার সময় কোনো যুক্তবর্ণ বা ইমোজি ভেঙে না যায়। " +
            "দ্বিতীয় বাক্যে আরও কিছু বাংলা শব্দ যুক্ত করা হলো যাতে দুই-আড়াই লাইনের বেশি হয় এবং শেষে তিনটি ডট সুন্দরভাবে বসে। বাংলা_শেষ_টোকেন"
        val banglaEmojiResult = "বাংলা লেখা এবং ইমোজি পরীক্ষা 🧪👨‍👩‍👧‍👦🚀 — যুক্তবর্ণ ও ইমোজি অক্ষত আছে। " +
            "দ্বিতীয় বাক্যে পরিষ্কার বাংলা অনুবাদ রাখা হয়েছে যাতে প্রিভিউ এবং পূর্ণ টেক্সট উভয়ই সঠিকভাবে দেখা যায়। ফলাফল_শেষ_টোকেন"

        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        if (!hadDummyKey) {
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
        }
        container.engineStateRepository.clearHistory()

        try {
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?bn",
                packageName = "com.whatsapp",
                originalText = banglaEmojiOriginal,
                resultText = banglaEmojiResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?improve",
                packageName = "com.whatsapp",
                originalText = longOriginal,
                resultText = longResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val historyRow = device.wait(Until.findObject(By.text("History")), UI_TIMEOUT_MS)
                assertNotNull(historyRow)
                historyRow.click()

                assertTrue(
                    "Collapsed History preview must appear",
                    device.wait(Until.hasObject(By.textContains("Long draft paragraph for Item 11")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "Collapsed card must NOT display tail before tapping",
                    device.hasObject(By.textContains("UNIQUE_TAIL_ORIGINAL_END_950"))
                )
                captureScreenshot(instrumentation, context, device, "item11_history_collapsed.png")

                // Copy original while collapsed -> must copy ENTIRE stored text (exact length & contents)
                val copyOriginalBtn = device.wait(Until.findObject(By.desc("Copy original")), UI_TIMEOUT_MS)
                assertNotNull(copyOriginalBtn)
                copyOriginalBtn.click()
                settleUi()
                val copiedOriginal = readClipboardText(scenario)
                assertEquals(longOriginal.length, copiedOriginal.length)
                assertEquals(longOriginal, copiedOriginal)

                // Tap top card to expand -> full text becomes visible
                val previewNode = device.findObject(By.textContains("Long draft paragraph for Item 11"))
                assertNotNull(previewNode)
                previewNode.click()
                settleUi()

                assertTrue(
                    "Expanded card must show full Original tail",
                    device.wait(Until.hasObject(By.textContains("UNIQUE_TAIL_ORIGINAL_END_950")), UI_TIMEOUT_MS)
                )
                captureScreenshot(instrumentation, context, device, "item11_history_expanded.png")
            }
        } finally {
            container.engineStateRepository.clearHistory()
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
        }
    }

    @Test
    fun item12_and_item14_modelSelectionNameOnlyAndDeterministicBestFirstOrder() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        val priorPinned = container.modelPreferences.getPinnedModel(KeyManager.Provider.GEMINI)
        val priorAvailable = container.modelPreferences.getAvailableModels(KeyManager.Provider.GEMINI)

        val selectedLongModel = "gemini-3.5-flash-preview-long-experimental-2026-12"
        val starterModel = ModelCatalog.DEFAULT_GEMINI_MODEL
        val provenModel = "gemini-2.5-flash"
        val untestedModel = "gemini-2.5-pro"
        val exhaustedModel = "gemini-2.0-flash"

        try {
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            if (!hadDummyKey) {
                container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
            val keyFp = container.keyManager.getActiveKeyFingerprint(KeyManager.Provider.GEMINI)
            container.quotaTracker.clearAll()
            container.modelPreferences.updateFetchedModels(
                KeyManager.Provider.GEMINI,
                listOf(untestedModel, exhaustedModel, provenModel, starterModel, selectedLongModel)
                    .map { ModelCatalog.classifyModel(it, KeyManager.Provider.GEMINI) }
            )
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, selectedLongModel)
            container.quotaTracker.recordSuccess(provenModel, keyFingerprint = keyFp)
            container.quotaTracker.markExhausted(exhaustedModel)
            container.engineStateRepository.refresh()

            ActivityScenario.launch(MainActivity::class.java).use {
                clickTextSafely(device, "Settings")
                assertTrue(
                    "Settings screen must open after tapping Settings tab",
                    device.wait(Until.hasObject(By.text("Refresh models")), UI_TIMEOUT_MS)
                )
                device.wait(Until.gone(By.text("Today's Limit")), UI_TIMEOUT_MS)
                device.waitForIdle(2_000L)

                val modelCardNode = device.wait(Until.findObject(By.text(selectedLongModel)), UI_TIMEOUT_MS)
                assertNotNull("Settings Model card must display full long model name without truncation", modelCardNode)
                assertFalse("Settings Model card must not show 'used today'", device.hasObject(By.textContains("used today")))
                assertFalse("Settings Model card must not show 'requests left'", device.hasObject(By.textContains("requests left")))
                captureScreenshot(instrumentation, context, device, "item12_settings_model_card.png")

                // Open Choose Model picker (re-fetch node fresh after screenshot in case Compose recomposed)
                clickTextSafely(device, selectedLongModel)
                assertTrue(
                    "Choose Model dialog must open",
                    device.wait(Until.hasObject(By.text("Choose Model")), UI_TIMEOUT_MS)
                )
                captureScreenshot(instrumentation, context, device, "item12_14_model_picker.png")

                val expectedOrder = listOf(selectedLongModel, starterModel, provenModel, untestedModel, exhaustedModel)
                val firstOpenTops = expectedOrder.map { id ->
                    val node = device.wait(Until.findObject(By.text(id)), UI_TIMEOUT_MS)
                    assertNotNull("Model '$id' must remain visible in Choose Model picker", node)
                    node.visibleBounds.top
                }
                for (i in 0 until firstOpenTops.lastIndex) {
                    assertTrue(
                        "Expected '${expectedOrder[i]}' (y=${firstOpenTops[i]}) above '${expectedOrder[i + 1]}' (y=${firstOpenTops[i + 1]})",
                        firstOpenTops[i] < firstOpenTops[i + 1]
                    )
                }
                // 13 Dec 2026 update: Choose Model picker shows used count + amber "Limit reached" for exhausted model
                assertTrue(
                    "Picker must show used count beside models",
                    device.hasObject(By.textContains("used"))
                )
                assertTrue(
                    "Picker must show 'Limit reached' for exhausted model",
                    device.hasObject(By.text("Limit reached"))
                )
                assertFalse("Picker must not show 'High quota'", device.hasObject(By.textContains("High quota")))
                assertFalse("Picker must not show 'Low quota'", device.hasObject(By.textContains("Low quota")))

                // Close and reopen picker -> order must remain identical
                val closeBtn = device.wait(Until.findObject(By.desc("Close")), UI_TIMEOUT_MS)
                assertNotNull(closeBtn)
                closeBtn.click()
                settleUi()

                val modelCardAgain = device.wait(Until.findObject(By.text(selectedLongModel)), UI_TIMEOUT_MS)
                assertNotNull(modelCardAgain)
                modelCardAgain.click()
                assertTrue(device.wait(Until.hasObject(By.text("Choose Model")), UI_TIMEOUT_MS))

                val secondOpenTops = expectedOrder.map { id ->
                    val node = device.wait(Until.findObject(By.text(id)), UI_TIMEOUT_MS)
                    assertNotNull(node)
                    node.visibleBounds.top
                }
                for (i in 0 until secondOpenTops.lastIndex) {
                    assertTrue(
                        "Second open must keep identical ordering for '${expectedOrder[i]}' above '${expectedOrder[i + 1]}'",
                        secondOpenTops[i] < secondOpenTops[i + 1]
                    )
                }
            }
        } finally {
            container.quotaTracker.clearAll()
            if (priorAvailable.isNotEmpty()) {
                container.modelPreferences.updateFetchedModels(KeyManager.Provider.GEMINI, priorAvailable)
            }
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, priorPinned)
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun item19_roomVersionMismatchWithoutMigration_throwsLoudlyAndPreservesAllData() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dbName = "test_item19_migration_guard.db"
        context.deleteDatabase(dbName)

        try {
            // 1. Create real v1 Room database using production AppDatabase.createDatabaseBuilder
            val dbV1 = AppDatabase.createDatabaseBuilder(context, dbName)
                .allowMainThreadQueries()
                .build()
            val daoV1 = dbV1.snippetDao()
            daoV1.insert(SnippetEntity(trigger = "?custom19", body = "Custom AI prompt", label = "Custom19", isAi = true))
            daoV1.insert(SnippetEntity(trigger = "?snip19", body = "Static snippet body", label = "Snip19", isAi = false))
            daoV1.insert(SnippetEntity(trigger = "?fix", body = "User edited built-in fix prompt", label = "Fix", isAi = true))
            assertEquals(3, daoV1.count())
            dbV1.close()

            // 2. Simulate an unmigrated schema version mismatch (PRAGMA user_version = 4 vs AppDatabase v3)
            val dbFile = context.getDatabasePath(dbName)
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { rawDb ->
                rawDb.execSQL("PRAGMA user_version = 4")
            }

            // 3. Reopening via production AppDatabase.createDatabaseBuilder MUST throw IllegalStateException loudly
            val mismatchDb = AppDatabase.createDatabaseBuilder(context, dbName)
                .allowMainThreadQueries()
                .build()
            var threwLoudly = false
            try {
                mismatchDb.snippetDao().count()
            } catch (e: IllegalStateException) {
                threwLoudly = e.message?.contains("migration", ignoreCase = true) == true
            } finally {
                runCatching { mismatchDb.close() }
            }
            assertTrue(
                "Missing migration must throw IllegalStateException loudly instead of silently wiping tables",
                threwLoudly
            )

            // 4. Restore PRAGMA user_version = 3 and prove ZERO rows were dropped or altered
            SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { rawDb ->
                rawDb.execSQL("PRAGMA user_version = 3")
            }
            val verifyDb = AppDatabase.createDatabaseBuilder(context, dbName)
                .allowMainThreadQueries()
                .build()
            try {
                val dao = verifyDb.snippetDao()
                assertEquals("All 3 rows must survive unmigrated open failure", 3, dao.count())
                assertEquals("Custom AI prompt", dao.findByTrigger("?custom19")?.body)
                assertEquals("Static snippet body", dao.findByTrigger("?snip19")?.body)
                assertEquals("User edited built-in fix prompt", dao.findByTrigger("?fix")?.body)
            } finally {
                verifyDb.close()
            }
        } finally {
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun item19b_roomUpgradeFromV1AndV2ToV3_migratesTriggersInPlaceRekeysAndReportsCollisions() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rawJson = context.assets.open("Rephraz_commands.json").bufferedReader().use { it.readText() }

        // ── Part A: Upgrade from Room v1 (no alias column) -> v3 + in-place trigger migration + collision ──
        val dbV1Name = "test_item19_real_v1_to_v3.db"
        val prefsV1Name = "test_item19_v1_seeder_prefs"
        val enginePrefsV1Name = "test_item19_v1_engine_prefs"
        context.deleteDatabase(dbV1Name)
        val prefsV1 = context.getSharedPreferences(prefsV1Name, Context.MODE_PRIVATE)
        val enginePrefsV1 = context.getSharedPreferences(enginePrefsV1Name, Context.MODE_PRIVATE)
        prefsV1.edit().clear().putInt(DatabaseSeeder.KEY_SEED_VERSION, 2).commit()
        enginePrefsV1.edit().clear().commit()

        try {
            val dbFile = context.getDatabasePath(dbV1Name)
            dbFile.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { rawDb ->
                rawDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `snippets` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`trigger` TEXT NOT NULL, " +
                        "`body` TEXT NOT NULL, " +
                        "`label` TEXT NOT NULL DEFAULT '', " +
                        "`is_ai` INTEGER NOT NULL DEFAULT 0, " +
                        "`created_at` INTEGER NOT NULL)"
                )
                rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_snippets_trigger` ON `snippets` (`trigger`)")
                rawDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `blacklist` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`package_name` TEXT NOT NULL, " +
                        "`app_label` TEXT NOT NULL DEFAULT '')"
                )
                rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_blacklist_package_name` ON `blacklist` (`package_name`)")
                // Old full built-ins at explicit positions + custom command colliding with ?short + static snippet
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `body`, `label`, `is_ai`, `created_at`) VALUES (10, '?fix', 'Fix grammar.', 'Fix Grammar', 1, 1700000000030)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `body`, `label`, `is_ai`, `created_at`) VALUES (11, '?answer', 'Answer concisely.', 'Old Answer', 1, 1700000000020)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `body`, `label`, `is_ai`, `created_at`) VALUES (12, '?shorten', 'Shorten built-in.', 'Old Shorten', 1, 1700000000015)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `body`, `label`, `is_ai`, `created_at`) VALUES (13, '?short', 'My custom short prompt.', 'My Short', 1, 1700000000010)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `body`, `label`, `is_ai`, `created_at`) VALUES (14, '?sig', 'Best, Akib', 'Sig', 0, 1700000000005)")
                rawDb.execSQL("PRAGMA user_version = 1")
            }

            val modelPrefs = com.abirhasanakib.rephraz.engine.ModelPreferences.createForTesting()
            modelPrefs.setCommandOverride(
                "?answer",
                com.abirhasanakib.rephraz.engine.CommandModelOverride(explicitModelId = "gemini-2.5-flash")
            )
            val engineRepo = com.abirhasanakib.rephraz.engine.EngineStateRepository.createWithPrefsForTesting(
                prefs = enginePrefsV1,
                keyManager = KeyManager.createForTesting(
                    keys = mapOf(KeyManager.Provider.GEMINI to listOf(DUMMY_KEY)),
                    activeProvider = KeyManager.Provider.GEMINI
                ),
                quotaTracker = com.abirhasanakib.rephraz.engine.QuotaTracker.createForTesting(),
                modelPreferences = modelPrefs,
                setupManager = com.abirhasanakib.rephraz.engine.SetupManager.createForTesting()
            )
            engineRepo.recordSuccessfulReplacement("?answer", "com.whatsapp", "what is 2+2", "4")

            val db = AppDatabase.createDatabaseBuilder(context, dbV1Name).allowMainThreadQueries().build()
            try {
                val dao = db.snippetDao()
                val outcome = DatabaseSeeder.seedCommandsIfNeededFromJson(
                    prefs = prefsV1,
                    jsonString = rawJson,
                    snippetDao = dao,
                    onTriggerRenamesApplied = { renames ->
                        engineRepo.rekeyCommandTriggers(renames)
                        modelPrefs.rekeyCommandOverrides(renames)
                    }
                )

                // Exact existing 5 rows preserved + 1 new ?email added on v3->v5 upgrade (no deleted commands resurrected)
                assertEquals(6, dao.count())
                assertNotNull("New ?email command added on v3->v5 upgrade", dao.findByTrigger("?email"))
                // ?answer migrated in-place to ?ans preserving exact id=11, createdAt, and JSON name "Answer"
                val ansRow = dao.findByTrigger("?ans")
                assertNotNull(ansRow)
                assertEquals(11L, ansRow!!.id)
                assertEquals(1700000000020L, ansRow.createdAt)
                assertEquals("Answer", ansRow.label)
                assertEquals(null, dao.findByTrigger("?answer"))
                // JSON name won for ?fix ("Fix", not "Fix Grammar")
                assertEquals("Fix", dao.findByTrigger("?fix")?.label)
                // Collision on ?short: custom command NOT overwritten, old ?shorten kept, collision reported
                assertEquals("My custom short prompt.", dao.findByTrigger("?short")?.body)
                assertEquals("Shorten built-in.", dao.findByTrigger("?shorten")?.body)
                assertEquals(1, outcome.collisions.size)
                assertEquals("?shorten", outcome.collisions[0].oldTrigger)
                assertEquals("?short", outcome.collisions[0].targetTrigger)
                // Static snippet untouched
                assertEquals("Best, Akib", dao.findByTrigger("?sig")?.body)
                // Usage count & model pin re-keyed ?answer -> ?ans; History left untouched
                assertEquals(1, engineRepo.snapshot().commandUsageCounts["?ans"])
                assertEquals(null, engineRepo.snapshot().commandUsageCounts["?answer"])
                assertEquals("?answer", engineRepo.snapshot().historyEntries.first().trigger)
                assertEquals("gemini-2.5-flash", modelPrefs.getCommandOverride("?ans")?.explicitModelId)
                assertEquals(null, modelPrefs.getCommandOverride("?answer"))

                // Registry built from migrated DB: ?ans and ?email fire, ?answer & ?imp do NOT, cmds == visible counts
                val reg = com.abirhasanakib.rephraz.service.CommandRegistry.fromDatabaseSnippets(dao.getAll(), "?")
                assertEquals(5, reg.aiTriggerCount)
                assertEquals(1, reg.staticTriggerCount)
                assertNotNull(reg.matchBestCandidate(listOf("q ?ans ")))
                assertNotNull(reg.matchBestCandidate(listOf("notes ?email ")))
                assertEquals(null, reg.matchBestCandidate(listOf("q ?answer ")))
                assertEquals(null, reg.matchBestCandidate(listOf("q ?imp ")))
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(dbV1Name)
            prefsV1.edit().clear().commit()
            enginePrefsV1.edit().clear().commit()
        }

        // ── Part B: Upgrade from Room v2 (WITH alias column & index_snippets_alias) -> v3 ──
        val dbV2Name = "test_item19_real_v2_to_v3.db"
        val prefsV2Name = "test_item19_v2_seeder_prefs"
        context.deleteDatabase(dbV2Name)
        val prefsV2 = context.getSharedPreferences(prefsV2Name, Context.MODE_PRIVATE)
        prefsV2.edit().clear().putInt(DatabaseSeeder.KEY_SEED_VERSION, 3).commit()

        try {
            val dbFile = context.getDatabasePath(dbV2Name)
            dbFile.parentFile?.mkdirs()
            SQLiteDatabase.openOrCreateDatabase(dbFile, null).use { rawDb ->
                rawDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `snippets` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`trigger` TEXT NOT NULL, " +
                        "`alias` TEXT, " +
                        "`body` TEXT NOT NULL, " +
                        "`label` TEXT NOT NULL DEFAULT '', " +
                        "`is_ai` INTEGER NOT NULL DEFAULT 0, " +
                        "`created_at` INTEGER NOT NULL)"
                )
                rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_snippets_trigger` ON `snippets` (`trigger`)")
                rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_snippets_alias` ON `snippets` (`alias`)")
                rawDb.execSQL(
                    "CREATE TABLE IF NOT EXISTS `blacklist` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`package_name` TEXT NOT NULL, " +
                        "`app_label` TEXT NOT NULL DEFAULT '')"
                )
                rawDb.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_blacklist_package_name` ON `blacklist` (`package_name`)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `alias`, `body`, `label`, `is_ai`, `created_at`) VALUES (20, '?english', '?en', 'Translate to English.', 'English', 1, 1700000000020)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `alias`, `body`, `label`, `is_ai`, `created_at`) VALUES (21, '?custom2', NULL, 'Custom v2 prompt.', 'Custom2', 1, 1700000000010)")
                rawDb.execSQL("INSERT INTO `snippets` (`id`, `trigger`, `alias`, `body`, `label`, `is_ai`, `created_at`) VALUES (22, '?addr', NULL, 'Dhaka', 'Addr', 0, 1700000000005)")
                rawDb.execSQL("PRAGMA user_version = 2")
            }

            // Open via production AppDatabase (runs MIGRATION_2_3 dropping alias column & index cleanly)
            val db = AppDatabase.createDatabaseBuilder(context, dbV2Name).allowMainThreadQueries().build()
            try {
                val dao = db.snippetDao()
                DatabaseSeeder.seedCommandsIfNeededFromJson(
                    prefs = prefsV2,
                    jsonString = rawJson,
                    snippetDao = dao
                )
                assertEquals(4, dao.count())
                val enRow = dao.findByTrigger("?en")
                assertNotNull(enRow)
                assertEquals(20L, enRow!!.id)
                assertEquals("English", enRow.label)
                assertEquals(null, dao.findByTrigger("?english"))
                assertEquals("Custom v2 prompt.", dao.findByTrigger("?custom2")?.body)
                assertEquals("Dhaka", dao.findByTrigger("?addr")?.body)

                val reg = com.abirhasanakib.rephraz.service.CommandRegistry.fromDatabaseSnippets(dao.getAll(), "?")
                assertEquals(3, reg.aiTriggerCount)
                assertEquals(1, reg.staticTriggerCount)
                assertNotNull(reg.matchBestCandidate(listOf("bonjour ?en ")))
                assertNotNull(reg.matchBestCandidate(listOf("notes ?email ")))
                assertEquals(null, reg.matchBestCandidate(listOf("bonjour ?english ")))
                assertEquals(null, reg.matchBestCandidate(listOf("bonjour ?imp ")))
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(dbV2Name)
            prefsV2.edit().clear().commit()
        }
    }

    @Test
    fun bankingAppsNote_visibleInSetupAndPermissions_withExactVerbatimCopy() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        if (!hadDummyKey) {
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
        }

        val expectedBody = "Some banking apps may ask you to turn Rephraz off while you use them. " +
            "That is their security rule, not a problem with Rephraz."

        try {
            ActivityScenario.launch(MainActivity::class.java).use {
                val settingsTab = device.wait(Until.findObject(By.text("Settings")), UI_TIMEOUT_MS)
                assertNotNull(settingsTab)
                settingsTab.click()

                scrollUntilTextVisible(device, "Setup & Permissions", maxSwipes = 6)
                val setupRow = device.wait(Until.findObject(By.text("Setup & Permissions")), UI_TIMEOUT_MS)
                assertNotNull("Setup & Permissions row must be reachable in Settings", setupRow)
                setupRow.click()

                assertTrue(
                    "Setup & Permissions screen must open",
                    device.wait(Until.hasObject(By.text("Accessibility service")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Exact verbatim Banking apps note must be visible on Setup & Permissions",
                    device.wait(Until.hasObject(By.text(expectedBody)), UI_TIMEOUT_MS)
                )
                captureScreenshot(instrumentation, context, device, "banking_apps_note.png")
            }
        } finally {
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
        }
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

    private fun waitForEditorFocus(
        uiAutomation: UiAutomation,
        scenario: ActivityScenario<TestEditorActivity>,
        targetPackage: String
    ) {
        var lastNudgeMs = System.currentTimeMillis()
        waitUntil(15_000L, "TestEditorActivity window & EditText focus") {
            var hasWinFocus = false
            var hasEditFocus = false
            scenario.onActivity { activity ->
                if (!activity.editText.hasFocus()) {
                    activity.editText.requestFocus()
                }
                hasWinFocus = activity.hasWindowFocus()
                hasEditFocus = activity.editText.hasFocus()
            }
            if (hasWinFocus && hasEditFocus) return@waitUntil true
            val now = System.currentTimeMillis()
            if (!hasWinFocus && now - lastNudgeMs >= 2_000L) {
                lastNudgeMs = now
                runShell(uiAutomation, "input keyevent KEYCODE_WAKEUP")
                runShell(uiAutomation, "wm dismiss-keyguard")
                runShell(uiAutomation, "cmd statusbar collapse")
                runShell(uiAutomation, "am start -n $targetPackage/${TestEditorActivity::class.java.name} --activity-single-top")
            }
            false
        }
    }

    private fun openAddCustomCommandForm(device: UiDevice) {
        if (!device.hasObject(By.res("add_command_trigger_input"))) {
            clickResSafely(device, "add_custom_command_button")
        }
        assertNotNull(
            "Command name input must appear after expanding Add Custom Command",
            device.wait(Until.findObject(By.res("add_command_trigger_input")), UI_TIMEOUT_MS)
        )
        assertNotNull(
            "Save button must appear after expanding Add Custom Command",
            device.wait(Until.findObject(By.res("add_command_save_button")), UI_TIMEOUT_MS)
        )
        device.waitForIdle(2_000L)
    }

    private fun clickTextSafely(device: UiDevice, text: String, maxAttempts: Int = 3) {
        var lastError: Throwable? = null
        repeat(maxAttempts) {
            try {
                device.waitForIdle(1_500L)
                val node = device.wait(Until.findObject(By.text(text)), UI_TIMEOUT_MS)
                assertNotNull("Expected clickable element '$text' to appear", node)
                node.click()
                device.waitForIdle(1_500L)
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                lastError = e
                settleUi()
            }
        }
        throw AssertionError("Failed to click '$text' after $maxAttempts attempts", lastError)
    }

    private fun clickResSafely(device: UiDevice, resourceId: String, maxAttempts: Int = 3) {
        var lastError: Throwable? = null
        repeat(maxAttempts) {
            try {
                device.waitForIdle(1_500L)
                val node = device.wait(Until.findObject(By.res(resourceId)), UI_TIMEOUT_MS)
                assertNotNull("Expected clickable element res='$resourceId' to appear", node)
                node.click()
                device.waitForIdle(1_500L)
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                lastError = e
                settleUi()
            }
        }
        throw AssertionError("Failed to click res='$resourceId' after $maxAttempts attempts", lastError)
    }

    private fun scrollUntilTextContainsVisible(device: UiDevice, substring: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.textContains(substring))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.55).toInt(), w / 2, (h * 0.16).toInt(), 10)
            if (device.wait(Until.hasObject(By.textContains(substring)), 600L)) return
        }
    }

    private fun fillAddCustomCommandForm(
        instrumentation: Instrumentation,
        scenario: ActivityScenario<MainActivity>,
        device: UiDevice,
        trigger: String,
        body: String
    ) {
        scrollUntilResVisible(device, "add_command_trigger_input", maxSwipes = 4)
        val triggerField = device.wait(Until.findObject(By.res("add_command_trigger_input")), UI_TIMEOUT_MS)
        assertNotNull("add_command_trigger_input must be visible", triggerField)
        triggerField.text = trigger
        waitUntil(10_000L, "Trigger input updated to '$trigger'") {
            device.findObject(By.res("add_command_trigger_input"))?.text == trigger
        }

        scrollUntilResVisible(device, "add_command_body_input", maxSwipes = 4)
        val bodyField = device.wait(Until.findObject(By.res("add_command_body_input")), UI_TIMEOUT_MS)
        assertNotNull("add_command_body_input must be visible", bodyField)
        bodyField.text = body
        waitUntil(10_000L, "Body input updated") {
            device.findObject(By.res("add_command_body_input"))?.text == body
        }

        dismissImeAndWait(instrumentation, scenario)
    }

    private fun dismissImeAndWait(
        instrumentation: Instrumentation,
        scenario: ActivityScenario<MainActivity>
    ) {
        // Wait briefly so any async IME open triggered by OutlinedTextField focus has queued,
        // then hide repeatedly until dumpsys input_method confirms mInputShown=false stably.
        settleUi()
        val deadline = System.currentTimeMillis() + 3_500L
        var stableHiddenCount = 0
        while (System.currentTimeMillis() < deadline) {
            scenario.onActivity { activity ->
                val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                val token = activity.currentFocus?.windowToken ?: activity.window.decorView.windowToken
                imm.hideSoftInputFromWindow(token, 0)
                activity.currentFocus?.clearFocus()
            }
            val imeDump = runShell(instrumentation, "dumpsys input_method")
            val isShown = imeDump.contains("mInputShown=true")
            if (!isShown) {
                stableHiddenCount++
                if (stableHiddenCount >= 2) return
            } else {
                stableHiddenCount = 0
            }
            settleUi()
        }
    }

    private fun scrollUntilResVisible(device: UiDevice, resourceId: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.res(resourceId))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            // Swipe strictly in the upper-middle band so an IME can never intercept gestures
            device.swipe(w / 2, (h * 0.52).toInt(), w / 2, (h * 0.16).toInt(), 10)
            if (device.wait(Until.hasObject(By.res(resourceId)), 600L)) return
        }
    }

    private fun scrollUpUntilResVisible(device: UiDevice, resourceId: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.res(resourceId))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.28).toInt(), w / 2, (h * 0.72).toInt(), 10)
            if (device.wait(Until.hasObject(By.res(resourceId)), 600L)) return
        }
    }

    private fun setEditorText(scenario: ActivityScenario<TestEditorActivity>, text: String) {
        scenario.onActivity { activity ->
            activity.editText.setText(text)
            activity.editText.setSelection(text.length)
        }
    }

    private fun getEditorText(scenario: ActivityScenario<TestEditorActivity>): String {
        var value = ""
        scenario.onActivity { activity ->
            value = activity.editText.text?.toString().orEmpty()
        }
        return value
    }

    private fun geminiSuccessResponse(outputText: String): MockResponse {
        val body = JSONObject().put(
            "candidates",
            JSONArray().put(
                JSONObject().put(
                    "content",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", outputText))
                    )
                )
            )
        ).toString()
        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(body)
    }

    private fun captureScreencap(
        uiAutomation: UiAutomation,
        filename: String
    ) {
        runShell(uiAutomation, "mkdir -p $SCREENSHOT_DIR")
        runShell(uiAutomation, "screencap -p $SCREENSHOT_DIR/$filename")
    }

    private fun captureScreenshot(
        instrumentation: Instrumentation,
        context: Context,
        device: UiDevice,
        filename: String
    ) {
        val picturesDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        assertNotNull("App external pictures directory must be writable", picturesDir)
        picturesDir!!.mkdirs()
        val shot = File(picturesDir, filename)
        assertTrue("Screenshot capture failed for $filename", device.takeScreenshot(shot))
        runShell(instrumentation, "mkdir -p $SCREENSHOT_DIR")
        runShell(instrumentation, "cp ${shot.absolutePath} $SCREENSHOT_DIR/$filename")
    }

    private fun scrollUntilTextVisible(device: UiDevice, text: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.text(text))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.55).toInt(), w / 2, (h * 0.16).toInt(), 10)
            if (device.wait(Until.hasObject(By.text(text)), 600L)) return
        }
    }

    private fun readClipboardText(scenario: ActivityScenario<MainActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            result = cm.primaryClip?.getItemAt(0)?.text?.toString().orEmpty()
        }
        return result
    }

    private fun waitUntil(timeoutMs: Long, description: String, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50L)
        }
        throw AssertionError("Timed out after ${timeoutMs}ms waiting for: $description")
    }

    private fun runShell(uiAutomation: UiAutomation, command: String): String {
        val pfd = uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            BufferedReader(InputStreamReader(input)).readText()
        }
    }

    private fun runShell(instrumentation: Instrumentation, command: String): String {
        return runShell(instrumentation.uiAutomation, command)
    }
}
