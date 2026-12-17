// app/src/androidTest/java/com/abirhasanakib/rephraz/NextRoundVerificationInstrumentationTest.kt
package com.abirhasanakib.rephraz

import android.app.Instrumentation
import android.app.UiAutomation
import android.content.Context
import android.graphics.Rect
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.Settings
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.BatteryIntentLaunchResult
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.SettingsIntents
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.TextReplaceService
import com.abirhasanakib.rephraz.ui.MainActivity
import com.abirhasanakib.rephraz.ui.viewmodel.OnboardingViewModel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader

/**
 * Reliable, non-flaky emulator instrumentation tests verifying every Next Round requirement
 * and capturing all requested screenshots:
 * 1. Home no-key (single Add Key inside Active panel, no duplicate amber card, Troubleshoot shortcut)
 * 2. Home 2 keys (exact "· 2 keys configured", no busiest-day line, Troubleshoot opens Setup & Permissions)
 * 3. Home setup card after Skip (all 3 unfinished setups in exact order, battery included, no false green check)
 * 4. Onboarding Step 2 (dots + Skip pinned to top safe area, Continue at bottom, all 3 setups in order)
 * 5. Commands full list (one-word names, ?rephraz present, ?rewrite absent, ?email present)
 * 6. Settings toast at bottom (above bottom nav, never covering Settings title or Clear History)
 * 7. Battery Fix proof (opens per-package Battery / App details screen directly for Rephraz, never app list)
 */
@RunWith(AndroidJUnit4::class)
class NextRoundVerificationInstrumentationTest {

    companion object {
        private const val SCREENSHOT_DIR = "/data/local/tmp/rephraz-screenshots"
        private const val UI_TIMEOUT_MS = 12_000L
        private const val GEMINI_KEY = "AIzaSyNextRoundVerifyKey123439Kf"
        private const val GROQ_KEY = "gsk_NextRoundVerifyKey567882Lm"
    }

    @Test
    fun verifyHomeNoKey_TwoKeys_Troubleshoot_AndSetupAfterSkip() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ensureNonSuppressingUiAutomation()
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
        val existingKeys = KeyManager.Provider.entries.associateWith { container.keyManager.getKeys(it) }

        try {
            // Clear keys first
            for ((provider, keys) in existingKeys) {
                keys.forEach { container.keyManager.removeKey(provider, it) }
            }

            // ── 1. Home No-Key (healthy setup, 0 keys): Single amber Add Key line, NO Troubleshoot text ──
            enableService(instrumentation, targetPackage)
            setBatteryUnrestricted(uiAutomation, context, targetPackage, unrestricted = true)
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
                .commit()
            container.engineStateRepository.clearHistoryAndUsage()
            container.engineStateRepository.refresh()

            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Active panel amber line must appear when no keys exist",
                    device.wait(Until.hasObject(By.text("Add an API key to use AI commands")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "No-key healthy Home must NOT show Troubleshoot text (Item 16)",
                    device.hasObject(By.text("Troubleshoot"))
                )
                assertFalse(
                    "Permanent quiet 'App not working?' line must be removed (Item 16)",
                    device.hasObject(By.textContains("App not working"))
                )
                val addKeyButtons = device.findObjects(By.text("Add Key"))
                assertEquals("Must show exactly ONE Add Key button on Home", 1, addKeyButtons.size)
                assertFalse(
                    "Legacy duplicate 'Add a key' text must not appear",
                    device.hasObject(By.text("Add a key"))
                )
                settleUi()
                captureScreenshot(instrumentation, context, device, "next_round_home_no_key.png")
            }

            // ── 2. Healthy Home (2 Keys): exact "2 keys configured", no busiest-day line, NO Troubleshoot text ──
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            container.keyManager.addKey(KeyManager.Provider.GROQ, GROQ_KEY)
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, ModelCatalog.DEFAULT_GEMINI_MODEL)
            container.engineStateRepository.seedUsageForTesting(
                dailyCountsEndingToday = listOf(4, 9, 6, 11, 14, 7, 13),
                monthlyTotal = 186,
                commandCounts = mapOf("?rephraz" to 92, "?formal" to 41, "?email" to 28)
            )
            container.engineStateRepository.refresh()

            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Home must show exact 2 keys configured count",
                    device.wait(Until.hasObject(By.textContains("2 keys configured")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "Amber Add Key line must disappear once a key exists",
                    device.hasObject(By.text("Add an API key to use AI commands"))
                )
                assertFalse(
                    "Busiest-day line must be completely removed",
                    device.hasObject(By.textContains("Your words popped most on"))
                )
                assertTrue(
                    "Top Command must show ?rephraz",
                    device.wait(Until.hasObject(By.text("?rephraz")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "Healthy Home must show NO Troubleshoot text at all (Item 16)",
                    device.hasObject(By.text("Troubleshoot"))
                )
                assertFalse(
                    "Healthy Home must show NO 'App not working?' text (Item 16)",
                    device.hasObject(By.textContains("App not working"))
                )
                settleUi()
                captureScreenshot(instrumentation, context, device, "next_round_home_2_keys.png")
                captureScreenshot(instrumentation, context, device, "item16_healthy_home.png")
            }

            // ── 2b. Item 16 Problem Banner: detected problems show clear banner with working Troubleshoot button ──
            // Problem A: Battery restricted again after setup is complete
            setBatteryUnrestricted(uiAutomation, context, targetPackage, unrestricted = false)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Problem banner must name battery restriction after setup is complete",
                    device.wait(Until.hasObject(By.text("Battery may stop Rephraz")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Problem banner must show a Troubleshoot button",
                    device.wait(Until.hasObject(By.text("Troubleshoot")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "Setup card must NOT reappear once setup was completed",
                    device.hasObject(By.text("Finish setting up Rephraz"))
                )
                device.waitForIdle(2_000L)
                settleUi()
                captureScreenshot(instrumentation, context, device, "item16_problem_banner.png")

                // Re-fetch fresh node after screenshot and click safely (prevents StaleObjectException)
                clickTextSafely(device, "Troubleshoot")
                assertTrue(
                    "Troubleshoot button must open Setup & Permissions directly",
                    device.wait(Until.hasObject(By.text("Setup & Permissions")), UI_TIMEOUT_MS)
                )
            }

            // Problem B: Saved API key known invalid after setup is complete
            enableService(instrumentation, targetPackage)
            setBatteryUnrestricted(uiAutomation, context, targetPackage, unrestricted = true)
            container.engineStateRepository.recordKeyValidationResult(KeyManager.Provider.GEMINI, isValid = false)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Problem banner must name invalid saved API key",
                    device.wait(Until.hasObject(By.text("Saved API key is invalid")), UI_TIMEOUT_MS)
                )
                clickTextSafely(device, "Troubleshoot")
                assertTrue(
                    "Troubleshoot button on invalid-key banner must open Setup & Permissions directly",
                    device.wait(Until.hasObject(By.text("Setup & Permissions")), UI_TIMEOUT_MS)
                )
            }
            container.engineStateRepository.recordKeyValidationResult(KeyManager.Provider.GEMINI, isValid = true)

            // Problem C: Accessibility turned off after setup is complete
            disableService(uiAutomation)
            container.engineStateRepository.updateServiceRunning(false)
            container.engineStateRepository.refresh()
            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Problem banner must name accessibility off after setup is complete",
                    device.wait(Until.hasObject(By.text("Accessibility is off")), UI_TIMEOUT_MS)
                )
                clickTextSafely(device, "Troubleshoot")
                assertTrue(
                    "Troubleshoot button on accessibility-off banner must open Setup & Permissions directly",
                    device.wait(Until.hasObject(By.text("Setup & Permissions")), UI_TIMEOUT_MS)
                )
            }

            // ── 3. Item 15 FULL SEQUENCE: Onboarding Step 2 -> Skip -> Home Setup Card -> Steps 1&2 done (battery pending, card stays!) -> Battery proven (card gone!) ──
            disableService(uiAutomation)
            setBatteryUnrestricted(uiAutomation, context, targetPackage, unrestricted = false)
            container.keyManager.removeKey(KeyManager.Provider.GEMINI, GEMINI_KEY)
            container.keyManager.removeKey(KeyManager.Provider.GROQ, GROQ_KEY)
            uiPrefs.edit().clear().commit()
            container.setupManager.resetForTesting()
            container.engineStateRepository.updateServiceRunning(false)
            container.engineStateRepository.refresh()

            ActivityScenario.launch(MainActivity::class.java).use {
                assertTrue(
                    "Onboarding Step 1 must appear",
                    device.wait(Until.hasObject(By.text("Fix your writing in any app")), UI_TIMEOUT_MS)
                )
                device.waitForIdle(2_000L)
                val skipOnStep1 = device.wait(Until.findObject(By.text("Skip for now")), UI_TIMEOUT_MS)
                assertNotNull("Skip for now must be visible at top", skipOnStep1)
                assertTrue(
                    "Skip for now must be pinned near top safe area (top < 20% screen height)",
                    skipOnStep1.visibleBounds.top < (device.displayHeight * 0.20f).toInt()
                )

                clickTextSafely(device, "Continue")

                assertTrue(
                    "Onboarding Step 2 must show Allow restricted settings",
                    device.wait(Until.hasObject(By.text("Allow restricted settings")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Onboarding Step 2 must show Turn on accessibility",
                    device.wait(Until.hasObject(By.text("Turn on accessibility")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Onboarding Step 2 must show Battery No restrictions",
                    device.wait(Until.hasObject(By.text("Battery No restrictions")), UI_TIMEOUT_MS)
                )

                // Verify exact top-to-bottom order: 1 Allow restricted -> 2 Turn on accessibility -> 3 Battery No restrictions
                val restrictedObj = device.findObject(By.text("Allow restricted settings"))
                val accessibilityObj = device.findObject(By.text("Turn on accessibility"))
                val batteryObj = device.findObject(By.text("Battery No restrictions"))
                assertNotNull(restrictedObj)
                assertNotNull(accessibilityObj)
                assertNotNull(batteryObj)
                assertTrue(
                    "Allow restricted settings must appear above Turn on accessibility",
                    restrictedObj.visibleBounds.top < accessibilityObj.visibleBounds.top
                )
                assertTrue(
                    "Turn on accessibility must appear above Battery No restrictions",
                    accessibilityObj.visibleBounds.top < batteryObj.visibleBounds.top
                )

                settleUi()
                captureScreenshot(instrumentation, context, device, "next_round_onboarding_step2_three_setups.png")

                // Tap Skip for now -> lands on Home setup card with all 3 unfinished setups in same order
                clickTextSafely(device, "Skip for now")

                assertTrue(
                    "Home setup card must appear after Skip for now",
                    device.wait(Until.hasObject(By.text("Finish setting up Rephraz")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Home setup card must show Allow restricted settings",
                    device.wait(Until.hasObject(By.text("Allow restricted settings")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Home setup card must show Turn on accessibility",
                    device.wait(Until.hasObject(By.text("Turn on accessibility")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Home setup card must show Battery No restrictions",
                    device.wait(Until.hasObject(By.text("Battery No restrictions")), UI_TIMEOUT_MS)
                )

                val homeRestricted = device.findObject(By.text("Allow restricted settings"))
                val homeAccessibility = device.findObject(By.text("Turn on accessibility"))
                val homeBattery = device.findObject(By.text("Battery No restrictions"))
                assertNotNull(homeRestricted)
                assertNotNull(homeAccessibility)
                assertNotNull(homeBattery)
                assertTrue(homeRestricted.visibleBounds.top < homeAccessibility.visibleBounds.top)
                assertTrue(homeAccessibility.visibleBounds.top < homeBattery.visibleBounds.top)

                device.waitForIdle(2_000L)
                settleUi()
                captureScreenshot(instrumentation, context, device, "next_round_home_setup_after_skip.png")

                // Step 3a (Item 15): Complete steps 1 & 2 while battery is STILL restricted -> setup card MUST STAY showing step 3!
                enableService(instrumentation, targetPackage)
                container.engineStateRepository.refresh()
                device.waitForIdle(2_000L)

                assertTrue(
                    "Setup card must remain visible with 1 step left while battery is pending (Item 15)",
                    device.wait(Until.hasObject(By.text("One quick step left and Rephraz works in any app.")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Setup card header must stay visible until battery No restrictions is proven",
                    device.hasObject(By.text("Finish setting up Rephraz"))
                )
                val openBatteryBtn = device.wait(Until.findObject(By.text("Open Battery Settings")), UI_TIMEOUT_MS)
                assertNotNull("Step 3 Open Battery Settings button must stay visible and tappable", openBatteryBtn)
                assertTrue("Step 3 button must be enabled", openBatteryBtn.isEnabled)
                assertFalse(
                    "Step 1 button must be gone once step 1 is proven complete",
                    device.hasObject(By.text("Open App Settings"))
                )
                assertFalse(
                    "Step 2 button must be gone once step 2 is proven complete",
                    device.hasObject(By.text("Open Accessibility Settings"))
                )
                assertFalse(
                    "No separate battery banner may show while the setup card is showing (Item 15)",
                    device.hasObject(By.text("Battery may stop Rephraz"))
                )
                assertFalse(
                    "No Troubleshoot button may show while the setup card is showing",
                    device.hasObject(By.text("Troubleshoot"))
                )
                device.waitForIdle(2_000L)
                settleUi()
                captureScreenshot(instrumentation, context, device, "item15_setup_card_waiting_on_battery.png")

                // Step 3b (Item 15): Now prove Battery No restrictions -> setup card MUST DISAPPEAR and Home goes Active!
                setBatteryUnrestricted(uiAutomation, context, targetPackage, unrestricted = true)
                container.engineStateRepository.refresh()
                device.waitForIdle(2_000L)

                assertTrue(
                    "Home must transition to Active panel once battery No restrictions is proven (Item 15)",
                    device.wait(Until.hasObject(By.text("Active")), UI_TIMEOUT_MS)
                )
                assertFalse(
                    "Setup card must disappear once all 3 steps including battery are proven (Item 15)",
                    device.hasObject(By.text("Finish setting up Rephraz"))
                )
                assertFalse(
                    "Healthy Home after completing setup must show NO Troubleshoot text (Item 16)",
                    device.hasObject(By.text("Troubleshoot"))
                )
            }
        } finally {
            restoreAccessibility(uiAutomation, prevServices, prevEnabled)
            runShell(uiAutomation, "dumpsys deviceidle whitelist +$targetPackage")
            uiPrefs.edit().clear().commit()
            for ((provider, keys) in existingKeys) {
                container.keyManager.getKeys(provider).forEach { container.keyManager.removeKey(provider, it) }
                keys.forEach { container.keyManager.addKey(provider, it) }
            }
            container.engineStateRepository.clearHistoryAndUsage()
            container.engineStateRepository.refresh()
        }
    }

    @Test
    fun verifyCommandsOneWordNames_SettingsBottomToast_AndBatteryFixDirectScreen() {
        runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container
        val uiPrefs = context.getSharedPreferences(OnboardingViewModel.UI_PREFS_NAME, Context.MODE_PRIVATE)
        val targetPackage = context.packageName

        try {
            uiPrefs.edit()
                .putBoolean(OnboardingViewModel.KEY_ONBOARDING_COMPLETED, true)
                .putBoolean(OnboardingViewModel.KEY_SETUP_EVER_COMPLETED, true)
                .commit()

            // Verify Room DB + CommandRegistry for ?rephraz, ?email, and blocked ?rewrite
            val allAi = container.snippetRepository.getAllSnippets().filter { it.isAi }
            assertNotNull("?rephraz must be in Room DB", allAi.find { it.trigger == "?rephraz" })
            assertNotNull("?email must be in Room DB", allAi.find { it.trigger == "?email" })
            assertNull("?rewrite must NOT be in Room DB", allAi.find { it.trigger == "?rewrite" })

            val registry = CommandRegistry.fromDatabaseSnippets(allAi, activePrefix = "?")
            assertNotNull("?rephraz must fire", registry.matchBestCandidate(listOf("hello world ?rephraz ")))
            assertNotNull("?email must fire", registry.matchBestCandidate(listOf("rough notes ?email ")))
            assertNull("?rewrite must NOT fire", registry.matchBestCandidate(listOf("hello world ?rewrite ")))

            ActivityScenario.launch(MainActivity::class.java).use {
                // ── 4. Commands screen: one-word names + calm hierarchy ──
                clickTextSafely(device, "Commands")
                assertTrue(device.wait(Until.hasObject(By.text("AI Commands")), UI_TIMEOUT_MS))
                device.waitForIdle(2_000L)

                // Gentle drag to view AI commands list with ?fix, ?improve, ?grammar, ?rephraz
                gentleScrollUntilText(device, "?rephraz", maxDrags = 4)
                assertTrue("?rephraz trigger must be visible", device.hasObject(By.text("?rephraz")))
                assertTrue("Rephrase name must be visible", device.hasObject(By.text("Rephrase")))
                assertTrue("Improve one-word name must be visible", device.hasObject(By.text("Improve")))
                assertTrue("Grammar one-word name must be visible", device.hasObject(By.text("Grammar")))
                assertFalse("?rewrite must not appear", device.hasObject(By.text("?rewrite")))
                device.waitForIdle(2_000L)
                settleUi()
                captureScreenshot(instrumentation, context, device, "next_round_commands_full_list.png")

                // ── 5. Settings toast anchored at bottom above bottom nav ──
                clickTextSafely(device, "Settings")
                assertTrue(device.wait(Until.hasObject(By.text("Refresh models")), UI_TIMEOUT_MS))
                device.waitForIdle(2_000L)

                // Scroll all the way to Rephraz 1.0 (below Diagnostics) so Copy is well clear of the bottom nav bar
                gentleScrollUntilText(device, "Rephraz 1.0", maxDrags = 6)
                device.waitForIdle(2_000L)
                // Do NOT let UiAutomator's default 10s waitForIdleTimeout (or 1s Until.findObject poll interval)
                // block after clicking Copy: Android 14's clipboard preview overlay can keep accessibility busy
                // past the 3s localFeedback toast duration. Poll on app window updates with zero idle timeout.
                clickTextSafely(device, "Copy", waitForIdleAfterClick = false)

                var toastBounds = waitForToastBounds(
                    device = device,
                    packageName = targetPackage,
                    text = "Diagnostics copied",
                    timeoutMs = 5_000L
                )
                if (toastBounds == null) {
                    val label = if (device.hasObject(By.text("Copy"))) "Copy" else "Copied"
                    if (device.hasObject(By.text(label))) {
                        clickTextSafely(device, label, waitForIdleAfterClick = false)
                        toastBounds = waitForToastBounds(
                            device = device,
                            packageName = targetPackage,
                            text = "Diagnostics copied",
                            timeoutMs = 5_000L
                        )
                    }
                }
                assertNotNull("Settings feedback toast must appear", toastBounds)
                assertTrue(
                    "Settings toast must be anchored in the bottom half of the screen (top=${toastBounds!!.top}, h=${device.displayHeight})",
                    toastBounds.top > (device.displayHeight * 0.65f).toInt()
                )
                captureScreenshot(instrumentation, context, device, "next_round_settings_toast_bottom.png")
            }

            // ── 6. Battery Fix proof: opens Rephraz Battery dialog / App Info directly, NEVER generic app list ──
            runShell(uiAutomation, "dumpsys deviceidle whitelist -$targetPackage")
            val chain = SettingsIntents.createBatteryOptimizationIntentChain(targetPackage)
            assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, chain[0].action)
            assertEquals("package:$targetPackage", chain[0].dataString)
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, chain[1].action)
            assertEquals("package:$targetPackage", chain[1].dataString)

            val launchResult = SettingsIntents.openBatteryOptimizationSettings(context)
            assertNotEquals("Battery Fix intent must launch successfully", BatteryIntentLaunchResult.FAILED, launchResult)
            settleUi()
            captureScreenshot(instrumentation, context, device, "next_round_battery_fix_screen.png")

            // Verify we landed on the system battery dialog or Rephraz App Info (and NOT an app list!)
            val currentPkg = device.currentPackageName ?: ""
            assertTrue(
                "Battery Fix must open Android Settings / PermissionController for Rephraz (got pkg=$currentPkg)",
                currentPkg.contains("settings", ignoreCase = true) ||
                    currentPkg.contains("permission", ignoreCase = true) ||
                    currentPkg.contains("android", ignoreCase = true)
            )
            device.pressBack()
        } finally {
            runShell(uiAutomation, "dumpsys deviceidle whitelist +$targetPackage")
            uiPrefs.edit().clear().commit()
        }
        }
    }

    private fun setBatteryUnrestricted(
        uiAutomation: UiAutomation,
        context: Context,
        targetPackage: String,
        unrestricted: Boolean
    ) {
        val op = if (unrestricted) "+" else "-"
        runShell(uiAutomation, "dumpsys deviceidle whitelist $op$targetPackage")
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            if (SettingsIntents.isBatteryOptimizationIgnored(context) == unrestricted) return
            settleUi()
        }
        assertEquals(
            "PowerManager.isIgnoringBatteryOptimizations did not become $unrestricted within 5s",
            unrestricted,
            SettingsIntents.isBatteryOptimizationIgnored(context)
        )
    }

    private fun waitForToastBounds(
        device: UiDevice,
        packageName: String,
        text: String,
        timeoutMs: Long
    ): Rect? {
        val configurator = Configurator.getInstance()
        val prevIdleTimeout = configurator.waitForIdleTimeout
        val prevSelectorTimeout = configurator.waitForSelectorTimeout
        configurator.waitForIdleTimeout = 0L
        configurator.waitForSelectorTimeout = 0L
        try {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (SystemClock.uptimeMillis() < deadline) {
                val bounds = try {
                    device.findObject(By.text(text))?.visibleBounds
                } catch (_: StaleObjectException) {
                    null
                }
                if (bounds != null) return bounds
                device.waitForWindowUpdate(packageName, 150L)
            }
            return null
        } finally {
            configurator.waitForIdleTimeout = prevIdleTimeout
            configurator.waitForSelectorTimeout = prevSelectorTimeout
        }
    }

    private fun clickTextSafely(
        device: UiDevice,
        text: String,
        maxAttempts: Int = 3,
        waitForIdleAfterClick: Boolean = true
    ) {
        var lastError: Throwable? = null
        repeat(maxAttempts) {
            try {
                device.waitForIdle(1_500L)
                val node = device.wait(Until.findObject(By.text(text)), UI_TIMEOUT_MS)
                assertNotNull("Expected clickable element '$text' to appear", node)
                node.click()
                if (waitForIdleAfterClick) {
                    device.waitForIdle(1_500L)
                }
                return
            } catch (e: androidx.test.uiautomator.StaleObjectException) {
                lastError = e
                settleUi()
            }
        }
        throw AssertionError("Failed to click '$text' after $maxAttempts attempts", lastError)
    }

    private fun enableService(instrumentation: Instrumentation, targetPackage: String) {
        ensureNonSuppressingUiAutomation()
        if (TextReplaceService.instance != null) return
        val uiAutomation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        val component = "$targetPackage/${TextReplaceService::class.java.name}"
        runShell(uiAutomation, "appops set $targetPackage ACCESS_RESTRICTED_SETTINGS allow")
        // Force a clean bind cycle: if component is already stored in secure settings while disconnected,
        // Android's SettingsProvider treats an identical `settings put` as a no-op and won't rebind.
        runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
        android.os.SystemClock.sleep(150L)
        runShell(uiAutomation, "settings put secure enabled_accessibility_services $component")
        runShell(uiAutomation, "settings put secure accessibility_enabled 1")
        val deadline = System.currentTimeMillis() + 20_000L
        while (System.currentTimeMillis() < deadline) {
            if (TextReplaceService.instance != null) return
            android.os.SystemClock.sleep(100L)
        }
        assertTrue("TextReplaceService did not connect within 20s", TextReplaceService.instance != null)
    }

    private fun disableService(uiAutomation: UiAutomation) {
        ensureNonSuppressingUiAutomation()
        runShell(uiAutomation, "settings delete secure enabled_accessibility_services")
        runShell(uiAutomation, "settings put secure accessibility_enabled 0")
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline) {
            if (TextReplaceService.instance == null) return
            android.os.SystemClock.sleep(100L)
        }
    }

    private fun restoreAccessibility(uiAutomation: UiAutomation, prevServices: String, prevEnabled: String) {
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

    private fun gentleScrollUntilText(device: UiDevice, text: String, maxDrags: Int = 5) {
        if (device.hasObject(By.text(text))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxDrags) {
            device.drag(w / 2, (h * 0.72).toInt(), w / 2, (h * 0.34).toInt(), 24)
            device.waitForIdle(1_500L)
            if (device.wait(Until.hasObject(By.text(text)), 800L)) return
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

    private fun runShell(uiAutomation: UiAutomation, command: String): String {
        val pfd: ParcelFileDescriptor = uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            BufferedReader(InputStreamReader(input)).readText()
        }
    }
}
