// app/src/androidTest/java/com/abirhasanakib/rephraz/PresentationScreensScreenshotTest.kt
package com.abirhasanakib.rephraz

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.view.inputmethod.InputMethodManager
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.debug.TestEditorActivity
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.service.TextReplaceService
import com.abirhasanakib.rephraz.ui.MainActivity
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.OnboardingViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Emulator verification and screenshot capture for all 30 final presentation layer states
 * (Screens 01-30) against the real Rephraz engine, Room DB, and AccessibilityService.
 */
@RunWith(AndroidJUnit4::class)
class PresentationScreensScreenshotTest {

    companion object {
        private const val SCREENSHOT_DIR = "/data/local/tmp/rephraz-screenshots"
        private const val UI_TIMEOUT_MS = 10_000L
        private const val GEMINI_KEY = "AIzaSyDemoPresentationKey123439Kf"
        private const val GROQ_KEY = "gsk_DemoPresentationKey567882Lm"
    }

    @Test
    fun captureHomeStates_01_to_05_and_30() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container
        val uiPrefs = context.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
        val targetPackage = context.packageName

        runShell(uiAutomation, "appops set $targetPackage ACCESS_RESTRICTED_SETTINGS allow")
        val prevServices = runShell(uiAutomation, "settings get secure enabled_accessibility_services").trim()
        val prevEnabled = runShell(uiAutomation, "settings get secure accessibility_enabled").trim()
        val hadGemini = GEMINI_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        val hadGroq = GROQ_KEY in container.keyManager.getKeys(KeyManager.Provider.GROQ)
        val priorPinned = container.modelPreferences.getPinnedModel(KeyManager.Provider.GEMINI)
        val modelId = ModelCatalog.DEFAULT_GEMINI_MODEL
        val altModel = "gemini-2.5-flash"

        try {
            // Enable AccessibilityService + whitelist battery so Screen 01 is genuinely Healthy
            enableService(uiAutomation, targetPackage)
            runShell(uiAutomation, "dumpsys deviceidle whitelist +$targetPackage")
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
                .commit()

            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            if (!hadGemini) container.keyManager.addKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            if (!hadGroq) container.keyManager.addKey(KeyManager.Provider.GROQ, GROQ_KEY)
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, modelId)
            container.quotaTracker.clearAll()
            repeat(43) { container.quotaTracker.recordSuccess(modelId) }
            repeat(12) { container.quotaTracker.recordSuccess(altModel) }
            container.engineStateRepository.seedUsageForTesting(
                dailyCountsEndingToday = listOf(4, 9, 6, 11, 14, 7, 13),
                monthlyTotal = 186,
                commandCounts = mapOf("?fix" to 92, "?formal" to 41, "?polish" to 28)
            )

            // ── Screen 01: Home Healthy ──
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Home header must appear for Screen 01",
                    device.wait(Until.hasObject(By.text("Today's Limit")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_01_home_healthy.png")

                // ── Screen 05: Home Limit Expanded ──
                val expandBtn = device.wait(Until.findObject(By.desc("Expand other models")), UI_TIMEOUT_MS)
                assertNotNull("Expand other models chevron must appear when multiple models used today", expandBtn)
                expandBtn.click()
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_05_home_limit_expanded.png")
            }

            // ── Screen 04: Home Limit Reached ──
            container.quotaTracker.markExhausted(modelId)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Limit reached state must show Limit reached for today",
                    device.wait(Until.hasObject(By.textContains("Limit reached for today")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_04_home_limit_reached.png")
            }
            container.quotaTracker.clearAll()
            repeat(15) { container.quotaTracker.recordSuccess(modelId) }

            // ── Screen 02: Home Bad Day (battery optimization restricted) ──
            runShell(uiAutomation, "dumpsys deviceidle whitelist -$targetPackage")
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Battery banner must appear on Screen 02",
                    device.wait(Until.hasObject(By.text("Battery may stop Rephraz")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_02_home_bad_day.png")
            }

            // ── Screen 03: Home No Key (service connected / setup completed, 0 keys) ──
            runShell(uiAutomation, "dumpsys deviceidle whitelist +$targetPackage")
            container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            container.keyManager.removeKey(KeyManager.Provider.GROQ, GROQ_KEY)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "No-key Home must show Add Key CTA",
                    device.wait(Until.hasObject(By.text("Add Key")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_03_home_no_key.png")
            }

            // ── Screen 30: Home Setup Incomplete ──
            disableService(uiAutomation)
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, false)
                .putBoolean(OnboardingViewModel.KEY_SKIPPED_ONBOARDING_INCOMPLETE, true)
                .commit()
            container.engineStateRepository.updateServiceRunning(false)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Setup incomplete Home must show Finish setting up Rephraz card",
                    device.wait(Until.hasObject(By.text("Finish setting up Rephraz")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_30_home_setup_incomplete.png")
            }
        } finally {
            restoreAccessibility(uiAutomation, prevServices, prevEnabled)
            runShell(uiAutomation, "dumpsys deviceidle whitelist +$targetPackage")
            uiPrefs.edit().clear().commit()
            container.quotaTracker.clearAll()
            container.engineStateRepository.clearHistoryAndUsage()
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, priorPinned)
            if (!hadGemini) container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            if (!hadGroq) container.keyManager.removeKey(KeyManager.Provider.GROQ, GROQ_KEY)
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun captureCommandsSnippetsPlayground_06_to_15_27_29() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container
        val uiPrefs = context.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
        val hadGemini = GEMINI_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)

        try {
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, true)
                .putBoolean("has_ever_created_snippet", false)
                .commit()
            if (!hadGemini) {
                container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
                container.keyManager.addKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            }
            container.engineStateRepository.seedUsageForTesting(
                dailyCountsEndingToday = listOf(4, 9, 6, 11, 14, 7, 13),
                monthlyTotal = 186,
                commandCounts = mapOf("?fix" to 92, "?formal" to 41, "?polish" to 28)
            )

            // Seed a temporary custom command we can delete cleanly for Screen 27
            container.snippetRepository.findByTrigger("?zdemo")?.let { container.snippetRepository.delete(it) }
            container.snippetRepository.insert(
                SnippetEntity(
                    trigger = "?zdemo",
                    body = "Rewrite this into one crisp sentence.",
                    label = "Demo Note",
                    isAi = true
                )
            )
            // Clear any existing offline snippets so Screen 12 is empty first
            val existingSnippets = container.snippetRepository.getAllOnce().filter { !it.isAi }
            for (snippet in existingSnippets) {
                container.snippetRepository.delete(snippet)
            }

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val commandsTab = device.wait(Until.findObject(By.text("Commands")), UI_TIMEOUT_MS)
                assertNotNull(commandsTab)
                commandsTab.click()
                assertTrue(device.wait(Until.hasObject(By.text("AI Commands")), UI_TIMEOUT_MS))
                Thread.sleep(350L)

                // ── Screen 06: Commands Default ──
                captureScreenshot(instrumentation, context, device, "screen_06_commands_default.png")

                // ── Screen 09: Commands Menu Open ──
                val menuBtn = device.wait(Until.findObject(By.desc("Commands menu")), UI_TIMEOUT_MS)
                assertNotNull("Commands overflow menu button must be visible", menuBtn)
                menuBtn.click()
                assertTrue(device.wait(Until.hasObject(By.text("Export commands (.json)")), UI_TIMEOUT_MS))
                Thread.sleep(250L)
                captureScreenshot(instrumentation, context, device, "screen_09_commands_menu_open.png")
                device.pressBack()
                Thread.sleep(250L)

                // ── Screen 07: Commands One Expanded ──
                scrollUntilTextVisible(device, "?fix", maxSwipes = 4)
                val fixRow = device.wait(Until.findObject(By.text("?fix")), UI_TIMEOUT_MS)
                assertNotNull(fixRow)
                fixRow.click()
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_07_commands_one_expanded.png")

                // ── Screen 08: Commands All Expanded ──
                val expandAllBtn = device.wait(Until.findObject(By.desc("Expand all AI commands")), UI_TIMEOUT_MS)
                    ?: device.wait(Until.findObject(By.desc("Collapse all AI commands")), UI_TIMEOUT_MS)
                assertNotNull("Master expand chevron must be visible", expandAllBtn)
                expandAllBtn.click()
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_08_commands_all_expanded.png")
                // Collapse back
                device.findObject(By.desc("Collapse all AI commands"))?.click()
                Thread.sleep(250L)

                // ── Screen 10: Commands Import Error ──
                scrollToTop(device)
                scenario.onActivity { activity ->
                    val vm = ViewModelProvider(activity)[CommandsViewModel::class.java]
                    vm.importCommandsJson("{ invalid json file")
                }
                assertTrue(
                    "Import error banner must appear",
                    device.wait(Until.hasObject(By.text("This isn't a Rephraz commands file.")), UI_TIMEOUT_MS)
                )
                Thread.sleep(250L)
                captureScreenshot(instrumentation, context, device, "screen_10_commands_import_error.png")
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[CommandsViewModel::class.java].dismissImportError()
                }
                Thread.sleep(200L)

                // ── Screen 29: Commands Empty Search ──
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[CommandsViewModel::class.java].updateSearchQuery("zzznomatch")
                }
                assertTrue(
                    "Empty search state must appear",
                    device.wait(Until.hasObject(By.text("No commands match zzznomatch")), UI_TIMEOUT_MS)
                )
                Thread.sleep(250L)
                captureScreenshot(instrumentation, context, device, "screen_29_commands_empty_search.png")
                scenario.onActivity { activity ->
                    ViewModelProvider(activity)[CommandsViewModel::class.java].updateSearchQuery("")
                }
                Thread.sleep(250L)

                // ── Screen 27: Commands Delete + Undo restores exact original middle position (Item 7) ──
                scrollToTop(device)
                val initialOrderedTriggers = container.snippetRepository.getAllSnippets()
                    .filter { it.isAi }
                    .map { it.trigger }
                val targetIndex = initialOrderedTriggers.indexOf("?formal").takeIf { it >= 0 } ?: 1
                val targetTrigger = initialOrderedTriggers[targetIndex]
                val targetLabel = CommandsViewModel.displayNameForCommand(
                    container.snippetRepository.findByTrigger(targetTrigger)!!,
                    container.modelPreferences.getTriggerPrefix()
                )
                val deleteTarget = device.wait(Until.findObject(By.desc("Delete $targetLabel")), 1_500L)
                    ?: run {
                        scrollUntilDescVisible(device, "Delete $targetLabel", maxSwipes = 14)
                        device.findObject(By.desc("Delete $targetLabel"))
                    }
                assertNotNull("Delete icon for middle command $targetLabel must be reachable", deleteTarget)
                deleteTarget!!.click()
                assertTrue(
                    "Undo bar must appear fixed at bottom after delete",
                    device.wait(Until.hasObject(By.text("Undo")), 4_000L)
                )
                Thread.sleep(200L)
                captureScreenshot(instrumentation, context, device, "screen_27_commands_delete_undo.png")
                // Tap Undo and prove the command returned to its EXACT original index
                device.findObject(By.text("Undo"))?.click()
                Thread.sleep(400L)
                val restoredOrderedTriggers = container.snippetRepository.getAllSnippets()
                    .filter { it.isAi }
                    .map { it.trigger }
                assertEquals(
                    "Delete + Undo must restore $targetTrigger to exact original index $targetIndex",
                    initialOrderedTriggers,
                    restoredOrderedTriggers
                )

                // ── Screen 11: Commands Add Expanded (button is pinned fixed at bottom, Item 6) ──
                val addCmdBtn = device.wait(Until.findObject(By.textContains("Add Custom Command")), UI_TIMEOUT_MS)
                assertNotNull("Add Custom Command button must stay pinned at bottom", addCmdBtn)
                addCmdBtn.click()
                assertTrue(
                    "Expanded add command form must show prompt field",
                    device.wait(Until.hasObject(By.text("What should it do")), UI_TIMEOUT_MS)
                )
                dismissIme(scenario)
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_11_commands_add_expanded.png")
                // Collapse add form
                device.findObject(By.desc("Collapse form"))?.click()
                Thread.sleep(200L)

                // ── Screen 12: Snippets Empty ──
                val snippetsTab = device.wait(Until.findObject(By.text("Snippets")), UI_TIMEOUT_MS)
                assertNotNull(snippetsTab)
                snippetsTab.click()
                assertTrue(
                    "Snippets empty state must show Example card",
                    device.wait(Until.hasObject(By.text("Example")), UI_TIMEOUT_MS)
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_12_snippets_empty.png")

                // ── Screen 14: Add / Edit Snippet ──
                val addSnippetBtn = device.wait(Until.findObject(By.textContains("Add Snippet")), UI_TIMEOUT_MS)
                assertNotNull(addSnippetBtn)
                addSnippetBtn.click()
                assertTrue(
                    "Add Snippet screen must open",
                    device.wait(Until.hasObject(By.text("Save Snippet")), UI_TIMEOUT_MS)
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_14_add_edit_snippet.png")
                device.pressBack()
                Thread.sleep(250L)

                // ── Screen 13: Snippets List ──
                container.snippetRepository.insert(
                    SnippetEntity(
                        trigger = "?mail",
                        body = "abir.akib@example.com",
                        label = "Mail",
                        isAi = false
                    )
                )
                container.snippetRepository.insert(
                    SnippetEntity(
                        trigger = "?addr",
                        body = "House 14, Road 7, Dhanmondi, Dhaka 1205",
                        label = "Addr",
                        isAi = false
                    )
                )
                assertTrue(
                    "Snippets list must show ?mail",
                    device.wait(Until.hasObject(By.text("?mail")), UI_TIMEOUT_MS)
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_13_snippets_list.png")

                // ── Screen 15: Restored Playground (Command + Speed dropdowns side by side, Item 11) ──
                val playgroundTab = device.wait(Until.findObject(By.text("Playground")), UI_TIMEOUT_MS)
                assertNotNull(playgroundTab)
                playgroundTab.click()
                assertTrue(
                    "Restored Playground must show Command dropdown",
                    device.wait(Until.hasObject(By.text("Command")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Restored Playground must show Speed dropdown",
                    device.wait(Until.hasObject(By.text("Speed")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Playground must show Run Test button",
                    device.wait(Until.hasObject(By.text("Run Test")), UI_TIMEOUT_MS)
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_15_playground.png")
            }
        } finally {
            container.snippetRepository.findByTrigger("?zdemo")?.let { container.snippetRepository.delete(it) }
            container.snippetRepository.findByTrigger("?mail")?.let { container.snippetRepository.delete(it) }
            container.snippetRepository.findByTrigger("?addr")?.let { container.snippetRepository.delete(it) }
            uiPrefs.edit().clear().commit()
            container.engineStateRepository.clearHistoryAndUsage()
            if (!hadGemini) container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun captureKeysSettingsHistorySetup_16_to_22() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container
        val uiPrefs = context.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
        val hadGemini = GEMINI_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        val hadGroq = GROQ_KEY in container.keyManager.getKeys(KeyManager.Provider.GROQ)
        val priorAvailable = container.modelPreferences.getAvailableModels(KeyManager.Provider.GEMINI)
        val priorPinned = container.modelPreferences.getPinnedModel(KeyManager.Provider.GEMINI)

        try {
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, true)
                .commit()

            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            if (!hadGemini) container.keyManager.addKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            if (!hadGroq) container.keyManager.addKey(KeyManager.Provider.GROQ, GROQ_KEY)

            // Seed models & quotas so Choose Model picker shows used count + amber "Limit reached"
            val starterModel = ModelCatalog.DEFAULT_GEMINI_MODEL
            val altModel = "gemini-2.5-flash"
            val exhaustedModel = "gemini-2.0-flash"
            container.modelPreferences.updateFetchedModels(
                KeyManager.Provider.GEMINI,
                listOf(starterModel, altModel, exhaustedModel)
                    .map { ModelCatalog.classifyModel(it, KeyManager.Provider.GEMINI) }
            )
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, starterModel)
            container.quotaTracker.clearAll()
            repeat(43) { container.quotaTracker.recordSuccess(starterModel) }
            repeat(8) { container.quotaTracker.recordSuccess(altModel) }
            container.quotaTracker.markExhausted(exhaustedModel)

            // Seed 3 history entries (short, long clamped, legacy no-original)
            container.engineStateRepository.clearHistory()
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?polish",
                packageName = "com.Slack",
                originalText = "",
                resultText = "Thanks for sending the updated deck. I'll review the slides and share feedback before noon.",
                modelUsed = starterModel,
                providerUsed = KeyManager.Provider.GEMINI
            )
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?formal",
                packageName = "com.google.android.gm",
                originalText = "hey sorry cant make it to the 3pm sync today because i got pulled into an urgent client call, can we move it to tomorrow morning around 10am instead if everyone is free",
                resultText = "Hi there, I won't be able to make our 3:00 PM sync today due to an urgent client call. Would tomorrow morning around 10:00 AM work for everyone instead?",
                modelUsed = starterModel,
                providerUsed = KeyManager.Provider.GEMINI
            )
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalText = "i has a meeting tommorow morning with the design team",
                resultText = "I have a meeting tomorrow morning with the design team.",
                modelUsed = starterModel,
                providerUsed = KeyManager.Provider.GEMINI
            )

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // ── Screen 20: History List ──
                scrollUntilTextVisible(device, "History")
                val historyRow = device.wait(Until.findObject(By.text("History")), UI_TIMEOUT_MS)
                assertNotNull(historyRow)
                historyRow.click()
                assertTrue(device.wait(Until.hasObject(By.text("Original not saved")), UI_TIMEOUT_MS))
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_20_history_list.png")

                // ── Screen 21: History Empty ──
                scenario.onActivity { container.engineStateRepository.clearHistory() }
                assertTrue(
                    "History empty copy must appear",
                    device.wait(Until.hasObject(By.text("No history yet. Your fixes will appear here.")), UI_TIMEOUT_MS)
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_21_history_empty.png")

                // ── Screen 16: Keys Saved ──
                val keysTab = device.wait(Until.findObject(By.text("Keys")), UI_TIMEOUT_MS)
                assertNotNull(keysTab)
                keysTab.click()
                assertTrue(device.wait(Until.hasObject(By.text("AIza••••••••39Kf")), UI_TIMEOUT_MS))
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_16_keys_saved.png")

                // ── Screen 17: Keys Empty ──
                scenario.onActivity {
                    container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
                    container.keyManager.removeKey(KeyManager.Provider.GROQ, GROQ_KEY)
                }
                assertTrue(
                    "Keys empty card must appear",
                    device.wait(
                        Until.hasObject(By.text("No keys yet. Add one to switch on the AI commands.")),
                        UI_TIMEOUT_MS
                    )
                )
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_17_keys_empty.png")

                // ── Screen 18: Keys Invalid ──
                val keyField = device.wait(Until.findObject(By.res("keys_api_key_input")), UI_TIMEOUT_MS)
                assertNotNull("keys_api_key_input must be visible", keyField)
                keyField.text = "AIza991"
                dismissIme(scenario)
                val addKeyBtn = device.wait(Until.findObject(By.res("keys_add_button")), UI_TIMEOUT_MS)
                assertNotNull("keys_add_button must be visible", addKeyBtn)
                addKeyBtn.click()
                assertTrue(
                    "Invalid key error must appear",
                    device.wait(
                        Until.hasObject(By.text("This key is invalid. Check it and try again.")),
                        UI_TIMEOUT_MS
                    )
                )
                Thread.sleep(250L)
                captureScreenshot(instrumentation, context, device, "screen_18_keys_invalid.png")

                // Re-add key for Settings + Setup screens
                scenario.onActivity {
                    container.keyManager.addKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
                }

                // ── Screen 19: Settings (Top, Bottom, and Choose Model Picker) ──
                val settingsTab = device.wait(Until.findObject(By.text("Settings")), UI_TIMEOUT_MS)
                assertNotNull(settingsTab)
                settingsTab.click()
                assertTrue(device.wait(Until.hasObject(By.text("Refresh models")), UI_TIMEOUT_MS))
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_19_settings.png")

                // Choose Model Picker (13 Dec 2026 spec: used count + amber Limit reached)
                val modelRow = device.wait(Until.findObject(By.text(starterModel)), UI_TIMEOUT_MS)
                assertNotNull(modelRow)
                modelRow.click()
                assertTrue(device.wait(Until.hasObject(By.text("Choose Model")), UI_TIMEOUT_MS))
                assertTrue(device.wait(Until.hasObject(By.text("43 used")), UI_TIMEOUT_MS))
                assertTrue(device.wait(Until.hasObject(By.text("Limit reached")), UI_TIMEOUT_MS))
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_19c_choose_model_picker.png")
                device.findObject(By.desc("Close"))?.click()
                Thread.sleep(250L)

                // Scroll down for Settings About & Privacy section
                scrollUntilTextVisible(device, "Setup & Permissions", maxSwipes = 6)
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_19b_settings_bottom.png")

                // ── Screen 22: Setup & Permissions ──
                val setupRow = device.wait(Until.findObject(By.text("Setup & Permissions")), UI_TIMEOUT_MS)
                assertNotNull(setupRow)
                setupRow.click()
                assertTrue(device.wait(Until.hasObject(By.text("Accessibility service")), UI_TIMEOUT_MS))
                Thread.sleep(300L)
                captureScreenshot(instrumentation, context, device, "screen_22_setup_permissions.png")
            }
        } finally {
            uiPrefs.edit().clear().commit()
            container.quotaTracker.clearAll()
            container.engineStateRepository.clearHistoryAndUsage()
            if (priorAvailable.isNotEmpty()) {
                container.modelPreferences.updateFetchedModels(KeyManager.Provider.GEMINI, priorAvailable)
            }
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, priorPinned)
            if (!hadGemini) container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            if (!hadGroq) container.keyManager.removeKey(KeyManager.Provider.GROQ, GROQ_KEY)
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun captureOnboarding_23_to_26() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container
        val uiPrefs = context.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
        val existingKeys = KeyManager.Provider.entries.associateWith { container.keyManager.getKeys(it) }

        try {
            // Clear onboarding flag & keys so MainActivity launches directly into Onboarding Step 1
            uiPrefs.edit().clear().commit()
            for ((provider, keys) in existingKeys) {
                keys.forEach { container.keyManager.removeKey(provider, it) }
            }

            ActivityScenario.launch(MainActivity::class.java).use {
                // ── Screen 23: Onboarding Step 1 (See It Work) ──
                assertTrue(
                    "Onboarding Step 1 must show Fix your writing in any app",
                    device.wait(Until.hasObject(By.text("Fix your writing in any app")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_23_onboarding_step1.png")

                // ── Screen 24: Onboarding Step 2 (Turn on Rephraz) ──
                val continueStep1 = device.wait(Until.findObject(By.text("Continue")), UI_TIMEOUT_MS)
                assertNotNull(continueStep1)
                continueStep1.click()
                assertTrue(
                    "Onboarding Step 2 must show Allow restricted settings",
                    device.wait(Until.hasObject(By.text("Allow restricted settings")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_24_onboarding_step2.png")

                // ── Screen 26: Onboarding Step 3 (You're ready) ──
                val continueSetupBtn = device.wait(Until.findObject(By.text("Continue setup")), UI_TIMEOUT_MS)
                assertNotNull(continueSetupBtn)
                continueSetupBtn.click()
                assertTrue(
                    "Onboarding Step 3 must show You're ready",
                    device.wait(Until.hasObject(By.text("You're ready")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_26_onboarding_step3.png")
            }

            // ── Screen 25: Onboarding Step 2 Escape ──
            uiPrefs.edit().clear().commit()
            ActivityScenario.launch(MainActivity::class.java).use {
                val continueStep1 = device.wait(Until.findObject(By.text("Continue")), UI_TIMEOUT_MS)
                assertNotNull(continueStep1)
                continueStep1.click()
                val escapeLink = device.wait(
                    Until.findObject(By.text("This option isn't on my phone.")),
                    UI_TIMEOUT_MS
                )
                assertNotNull("Escape link must appear on Step 2", escapeLink)
                escapeLink.click()
                assertTrue(
                    "Escape screen must hide Allow restricted settings",
                    device.wait(Until.gone(By.text("Allow restricted settings")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Escape screen must keep Step 2 of 3 heading (Item 21)",
                    device.wait(Until.hasObject(By.text("Step 2 of 3")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Escape screen must keep Continue setup button at bottom (Item 21)",
                    device.wait(Until.hasObject(By.text("Continue setup")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Escape screen must keep Skip for now at top (Item 21)",
                    device.wait(Until.hasObject(By.text("Skip for now")), UI_TIMEOUT_MS)
                )
                Thread.sleep(350L)
                captureScreenshot(instrumentation, context, device, "screen_25_onboarding_step2_escape.png")
            }
        } finally {
            uiPrefs.edit().clear().commit()
            for ((provider, keys) in existingKeys) {
                keys.forEach { container.keyManager.addKey(provider, it) }
            }
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun captureCommandErrorOverlay_28() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val targetPackage = context.packageName

        runShell(uiAutomation, "appops set $targetPackage ACCESS_RESTRICTED_SETTINGS allow")
        val prevServices = runShell(uiAutomation, "settings get secure enabled_accessibility_services").trim()
        val prevEnabled = runShell(uiAutomation, "settings get secure accessibility_enabled").trim()

        try {
            val svc = enableService(uiAutomation, targetPackage)
            ActivityScenario.launch(TestEditorActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.editText.setText("i has a meeting tommorow ?fix")
                    activity.editText.setSelection(activity.editText.text.length)
                }
                Thread.sleep(300L)

                svc.showErrorOverlayForTesting("No connection. Your text is unchanged. Try again.")
                waitUntil(3_000L, "CommandErrorOverlay showing") {
                    svc.isErrorOverlayShowingForTesting()
                }
                Thread.sleep(350L)

                runShell(uiAutomation, "mkdir -p $SCREENSHOT_DIR")
                runShell(uiAutomation, "screencap -p $SCREENSHOT_DIR/screen_28_command_error.png")

                svc.hideErrorOverlayForTesting()
            }
        } finally {
            restoreAccessibility(uiAutomation, prevServices, prevEnabled)
        }
    }

    // ──────────────────────────────────────────────
    // Helpers
    // ──────────────────────────────────────────────

    private fun enableService(uiAutomation: UiAutomation, targetPackage: String): TextReplaceService {
        val component = "$targetPackage/${TextReplaceService::class.java.name}"
        if (TextReplaceService.instance != null) {
            runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
            waitUntil(5_000L, "TextReplaceService unbind before enable") {
                TextReplaceService.instance == null
            }
        }
        runShell(uiAutomation, "settings put secure enabled_accessibility_services $component")
        runShell(uiAutomation, "settings put secure accessibility_enabled 1")
        waitUntil(20_000L, "TextReplaceService connected") {
            TextReplaceService.instance != null
        }
        return TextReplaceService.instance!!
    }

    private fun disableService(uiAutomation: UiAutomation) {
        runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
        runShell(uiAutomation, "settings put secure accessibility_enabled 0")
        Thread.sleep(400L)
    }

    private fun restoreAccessibility(
        uiAutomation: UiAutomation,
        prevServices: String,
        prevEnabled: String
    ) {
        if (prevServices.isBlank() || prevServices == "null") {
            runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
        } else {
            runShell(uiAutomation, "settings put secure enabled_accessibility_services $prevServices")
        }
        if (prevEnabled.isBlank() || prevEnabled == "null") {
            runShell(uiAutomation, "settings put secure accessibility_enabled 0")
        } else {
            runShell(uiAutomation, "settings put secure accessibility_enabled $prevEnabled")
        }
    }

    private fun captureScreenshot(
        instrumentation: Instrumentation,
        context: Context,
        device: UiDevice,
        filename: String
    ) {
        val picturesDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
        assertNotNull(picturesDir)
        picturesDir!!.mkdirs()
        val shot = File(picturesDir, filename)
        assertTrue("Screenshot capture failed for $filename", device.takeScreenshot(shot))
        val uiAuto = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        runShell(uiAuto, "mkdir -p $SCREENSHOT_DIR")
        runShell(uiAuto, "cp ${shot.absolutePath} $SCREENSHOT_DIR/$filename")
    }

    private fun scrollToTop(device: UiDevice, swipes: Int = 5) {
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(swipes) {
            device.swipe(w / 2, (h * 0.25).toInt(), w / 2, (h * 0.80).toInt(), 10)
        }
    }

    private fun scrollToBottomFast(device: UiDevice, swipes: Int = 6) {
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(swipes) {
            device.swipe(w / 2, (h * 0.80).toInt(), w / 2, (h * 0.12).toInt(), 4)
        }
    }

    private fun scrollUntilTextVisible(device: UiDevice, text: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.text(text))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.65).toInt(), w / 2, (h * 0.20).toInt(), 10)
            if (device.wait(Until.hasObject(By.text(text)), 600L)) return
        }
    }

    private fun scrollUntilTextContainsVisible(device: UiDevice, substring: String, maxSwipes: Int = 10) {
        if (device.hasObject(By.textContains(substring))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.65).toInt(), w / 2, (h * 0.20).toInt(), 10)
            if (device.wait(Until.hasObject(By.textContains(substring)), 600L)) return
        }
    }

    private fun scrollUntilDescVisible(device: UiDevice, desc: String, maxSwipes: Int = 14) {
        if (device.hasObject(By.desc(desc))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            // Gentle non-fling drag inside the scrollable list band so target rows are never overshot
            device.swipe(w / 2, (h * 0.60).toInt(), w / 2, (h * 0.35).toInt(), 40)
            if (device.wait(Until.hasObject(By.desc(desc)), 600L)) return
        }
    }

    private fun scrollUntilResVisible(device: UiDevice, resourceId: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.res(resourceId))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.55).toInt(), w / 2, (h * 0.18).toInt(), 10)
            if (device.wait(Until.hasObject(By.res(resourceId)), 600L)) return
        }
    }

    private fun dismissIme(scenario: ActivityScenario<MainActivity>) {
        Thread.sleep(200L)
        scenario.onActivity { activity ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            val token = activity.currentFocus?.windowToken ?: activity.window.decorView.windowToken
            imm.hideSoftInputFromWindow(token, 0)
            activity.currentFocus?.clearFocus()
        }
        Thread.sleep(250L)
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
}
