// app/src/androidTest/java/com/abirhasanakib/rephraz/Items7And9And10UiInstrumentationTest.kt
package com.abirhasanakib.rephraz

import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Environment
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.abirhasanakib.rephraz.data.local.AppDatabase
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.EngineStateRepository
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.SetupManager
import com.abirhasanakib.rephraz.ui.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream

/**
 * Emulator instrumentation verification for Items 7, 9, and 10:
 * - Item 7: Real Room DB fresh install (32 commands in exact file order via both getAll() and
 *   observeAll() ORDER BY created_at DESC), upgrade safety (existing ?imp + custom commands
 *   untouched), and Restore Defaults (restores the new 32-command set).
 * - Item 9: HistoryScreen renders both "Original" and "Result" with independent exact copy
 *   buttons for a 3-transformation chain (testing the 1st entry's full >180-char text), plus
 *   legacy entries without a saved original show "Original not saved" while Result still copies.
 * - Item 10: TodayLimitCard renders live quota counts, updates live, opens Settings/model picker
 *   via Switch Model, and captures an emulator screenshot for visual hierarchy verification.
 */
@RunWith(AndroidJUnit4::class)
class Items7And9And10UiInstrumentationTest {

    companion object {
        private const val DUMMY_KEY = "rephraz-ui-verify-dummy-key-9012"
        private const val UI_TIMEOUT_MS = 10_000L
    }

    @Test
    fun item7_realRoomDb_freshInstallUpgradeAndRestoreDefaults() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val rawJson = context.assets.open("Rephraz_commands.json").bufferedReader().use { it.readText() }
        val jsonArr = JSONArray(rawJson)
        assertEquals("Shipped asset must contain exactly 33 commands", 33, jsonArr.length())
        val expectedTriggers = (0 until jsonArr.length()).map { jsonArr.getJSONObject(it).getString("trigger") }

        // 1. Fresh install on real Room in-memory DB
        val freshDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val freshPrefsName = "test_item7_fresh_prefs"
        val freshPrefs = context.getSharedPreferences(freshPrefsName, Context.MODE_PRIVATE)
        freshPrefs.edit().clear().commit()
        try {
            val dao = freshDb.snippetDao()
            DatabaseSeeder.seedCommandsIfNeededFromJson(
                prefs = freshPrefs,
                jsonString = rawJson,
                snippetDao = dao
            )
            assertEquals("Fresh install must seed exactly 33 built-in commands", 33, dao.count())
            assertEquals(expectedTriggers, dao.getAll().map { it.trigger })
            val observedInDisplayOrder = dao.observeAll().first().map { it.trigger }
            assertEquals(
                "Commands display query (ORDER BY created_at DESC) must match exact file order",
                expectedTriggers,
                observedInDisplayOrder
            )

            // 3. Restore Defaults after deleting built-ins restores the new 33-command set
            val allBuiltIns = dao.getAll()
            allBuiltIns.forEach { dao.delete(it) }
            dao.insert(
                SnippetEntity(
                    trigger = "?mycustom",
                    body = "Keep this custom command untouched.",
                    label = "Mycustom",
                    isAi = true
                )
            )
            assertEquals(1, dao.count())

            val restoredCount = DatabaseSeeder.restoreDefaultCommands(context, dao, "?")
            assertEquals("Restore Defaults must restore all 33 built-in commands", 33, restoredCount)
            assertEquals(34, dao.count())
            assertTrue(expectedTriggers.all { dao.findByTrigger(it) != null })
            assertNotNull("Custom command must survive Restore Defaults", dao.findByTrigger("?mycustom"))
        } finally {
            freshDb.close()
            freshPrefs.edit().clear().commit()
        }

        // 2. Upgrade over existing install leaves legacy ?imp and custom commands untouched
        val upgradeDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val upgradePrefsName = "test_item7_upgrade_prefs"
        val upgradePrefs = context.getSharedPreferences(upgradePrefsName, Context.MODE_PRIVATE)
        upgradePrefs.edit().clear()
            .putInt(DatabaseSeeder.KEY_SEED_VERSION, DatabaseSeeder.CURRENT_SEED_VERSION)
            .commit()
        try {
            val dao = upgradeDb.snippetDao()
            dao.insert(SnippetEntity(trigger = "?imp", body = "Legacy imp prompt", label = "Imp", isAi = true))
            dao.insert(SnippetEntity(trigger = "?fix", body = "Custom edited fix", label = "Fix", isAi = true))
            dao.insert(SnippetEntity(trigger = "?custom", body = "Custom user trigger", label = "Custom", isAi = true))

            DatabaseSeeder.seedCommandsIfNeededFromJson(
                prefs = upgradePrefs,
                jsonString = rawJson,
                snippetDao = dao
            )

            assertEquals("Upgrade must not add or remove existing rows", 3, dao.count())
            assertEquals("Legacy imp prompt", dao.findByTrigger("?imp")?.body)
            assertEquals("Custom edited fix", dao.findByTrigger("?fix")?.body)
            assertEquals("Custom user trigger", dao.findByTrigger("?custom")?.body)
            assertNull("?improve must not be force-added on upgrade", dao.findByTrigger("?improve"))
        } finally {
            upgradeDb.close()
            upgradePrefs.edit().clear().commit()
        }
    }

    @Test
    fun item9_historyScreen_threeTransformationsAndLegacyEntryCopyExactTexts() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val firstOriginal = "First original paragraph exceeding 180 characters so we verify History keeps " +
            "the full text with zero truncation, zero added prefixes, and exact punctuation: alpha-1, beta-2, " +
            "gamma-3 — completely recoverable after two newer edits."
        val firstResult = "First transformed result paragraph also exceeding 180 characters to confirm " +
            "the Result copy action copies the exact transformed text verbatim without clipping or extra text: " +
            "alpha-1, beta-2, gamma-3."
        val secondOriginal = "second original text"
        val secondResult = "Second result text."
        val thirdOriginal = "third original text"
        val thirdResult = "Third result text."

        // Seed dummy key so MainActivity opens directly on Home (skipping onboarding)
        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        if (!hadDummyKey) {
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
        }
        container.engineStateRepository.clearHistory()

        try {
            // 1. Record 3 transformations in a row
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalText = firstOriginal,
                resultText = firstResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?improve",
                packageName = "com.whatsapp",
                originalText = secondOriginal,
                resultText = secondResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?polish",
                packageName = "com.whatsapp",
                originalText = thirdOriginal,
                resultText = thirdResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                clickSafely("History navigation row must appear on Home") {
                    device.wait(Until.findObject(By.text("History")), UI_TIMEOUT_MS)
                }

                assertTrue(
                    "History screen must show newest (3rd) transformation first",
                    device.wait(Until.hasObject(By.text(thirdResult)), UI_TIMEOUT_MS)
                )

                // Under Item 11, long entries start collapsed to a ~2.6-line preview ("..."),
                // while Copy original & Copy result ALWAYS copy the full stored text.
                val firstOriginalStart = "First original paragraph exceeding 180"
                val firstResultStart = "First transformed result paragraph also"
                scrollUntilTextContainsVisible(device, firstResultStart)
                assertTrue(
                    "First entry Original preview must be visible while collapsed",
                    device.hasObject(By.textContains(firstOriginalStart))
                )
                assertTrue(
                    "First entry Result preview must be visible while collapsed",
                    device.hasObject(By.textContains(firstResultStart))
                )
                assertFalse(
                    "First entry Original must start collapsed (not showing tail before tap)",
                    device.hasObject(By.text(firstOriginal))
                )
                assertFalse(
                    "First entry Result must start collapsed (not showing tail before tap)",
                    device.hasObject(By.text(firstResult))
                )

                // Copy Original from the FIRST entry while COLLAPSED — must copy FULL text
                clickSafely("Expected Copy original button for first entry") {
                    device.findObjects(By.desc("Copy original")).lastOrNull()
                }
                settleUi()
                assertEquals(
                    "Copy original while collapsed must yield the exact full first original text",
                    firstOriginal,
                    readClipboardText(scenario)
                )

                // Copy Result from the FIRST entry while COLLAPSED — must copy FULL text
                clickSafely("Expected Copy result button for first entry") {
                    device.findObjects(By.desc("Copy result")).lastOrNull()
                }
                settleUi()
                assertEquals(
                    "Copy result while collapsed must yield the exact full first result text",
                    firstResult,
                    readClipboardText(scenario)
                )

                // Scroll the collapsed card further up so it is clear of Android 14's bottom clipboard
                // preview overlay, then tap its Original preview (upper half of card) to expand.
                val w = device.displayWidth
                val h = device.displayHeight
                device.drag(w / 2, (h * 0.65).toInt(), w / 2, (h * 0.30).toInt(), 20)
                settleUi()
                tapCenterSafely(device, "Expected collapsed preview node to tap") {
                    device.wait(Until.findObject(By.textContains(firstOriginalStart)), UI_TIMEOUT_MS)
                        ?: device.wait(Until.findObject(By.textContains(firstResultStart)), UI_TIMEOUT_MS)
                }
                settleUi()
                val originalTail = "completely recoverable after two newer edits."
                scrollUntilTextContainsVisible(device, originalTail, maxSwipes = 4)
                var expanded = device.wait(Until.hasObject(By.textContains(originalTail)), UI_TIMEOUT_MS)
                if (!expanded) {
                    // Retry expand tap once in case the first tap collided with a recomposition or overlay.
                    // scrollUntilTextContainsVisible may have scrolled the collapsed card out of view, so
                    // scroll back up and tap coordinates (visibleCenter) rather than UiObject2.click().
                    if (!device.hasObject(By.textContains(firstOriginalStart)) &&
                        !device.hasObject(By.textContains(firstResultStart))
                    ) {
                        scrollUpUntilTextContainsVisible(device, firstOriginalStart, maxSwipes = 6)
                    }
                    settleUi()
                    tapCenterSafely(device, "Expected collapsed preview node on retry") {
                        device.wait(Until.findObject(By.textContains(firstOriginalStart)), UI_TIMEOUT_MS)
                            ?: device.wait(Until.findObject(By.textContains(firstResultStart)), UI_TIMEOUT_MS)
                    }
                    settleUi()
                    scrollUntilTextContainsVisible(device, originalTail, maxSwipes = 4)
                    expanded = device.wait(Until.hasObject(By.textContains(originalTail)), UI_TIMEOUT_MS)
                }
                assertTrue("Expanded card must reveal the end of the full Original text", expanded)
                assertTrue(
                    "Expanded card must show full Original text",
                    device.wait(Until.hasObject(By.textContains(firstOriginal)), UI_TIMEOUT_MS)
                )
                scrollUntilTextContainsVisible(device, "alpha-1, beta-2, gamma-3.", maxSwipes = 4)
                assertTrue(
                    "Expanded card must show full Result text",
                    device.wait(Until.hasObject(By.textContains(firstResult)), UI_TIMEOUT_MS)
                )
            }

            // 2. Legacy entry test: verify persisted JSON lacking "orig" deserializes cleanly with empty original
            val legacyPrefsName = "test_item9_legacy_history_prefs"
            val legacyPrefs = context.getSharedPreferences(legacyPrefsName, Context.MODE_PRIVATE)
            val legacyResult = "Legacy entry fixed text from pre-change build."
            val legacyJson = """
                [
                  {
                    "ts": ${System.currentTimeMillis() - 60_000L},
                    "trigger": "?fix",
                    "pkg": "com.whatsapp",
                    "res": "$legacyResult",
                    "model": "gemini-3.5-flash-lite",
                    "provider": "GEMINI"
                  }
                ]
            """.trimIndent()
            legacyPrefs.edit().clear().putString("history_entries", legacyJson).commit()
            try {
                val legacyRepo = EngineStateRepository.createWithPrefsForTesting(
                    prefs = legacyPrefs,
                    keyManager = KeyManager.createForTesting(
                        keys = mapOf(KeyManager.Provider.GEMINI to listOf(DUMMY_KEY)),
                        activeProvider = KeyManager.Provider.GEMINI
                    ),
                    quotaTracker = QuotaTracker.createForTesting(),
                    modelPreferences = ModelPreferences.createForTesting(),
                    setupManager = SetupManager.createForTesting()
                )
                val loadedLegacy = legacyRepo.snapshot().historyEntries
                assertEquals(1, loadedLegacy.size)
                assertEquals("", loadedLegacy[0].originalPreview)
                assertEquals(legacyResult, loadedLegacy[0].resultPreview)
            } finally {
                legacyPrefs.edit().clear().commit()
            }

            // Render a legacy entry (empty original, valid result) in HistoryScreen and verify honest UI + Result copy
            container.engineStateRepository.clearHistory()
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalText = "",
                resultText = legacyResult,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )

            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scrollUntilTextVisible(device, "History")
                val historyRow = device.wait(Until.findObject(By.text("History")), UI_TIMEOUT_MS)
                assertNotNull(historyRow)
                historyRow.click()

                assertTrue(
                    "Legacy entry without original must honestly show 'Original not saved'",
                    device.wait(Until.hasObject(By.text("Original not saved")), UI_TIMEOUT_MS)
                )
                assertTrue(
                    "Legacy entry Result text must still be shown",
                    device.hasObject(By.text(legacyResult))
                )
                assertFalse(
                    "Legacy entry without original must NOT render a Copy original button",
                    device.hasObject(By.desc("Copy original"))
                )

                val copyResult = device.wait(Until.findObject(By.desc("Copy result")), UI_TIMEOUT_MS)
                assertNotNull("Legacy entry must still have a Copy result button", copyResult)
                copyResult.click()
                settleUi()
                assertEquals(
                    "Legacy entry Result copy button must still copy exact Result text",
                    legacyResult,
                    readClipboardText(scenario)
                )
            }
        } finally {
            container.engineStateRepository.clearHistory()
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
        }
    }

    @Test
    fun item10_todayLimitCard_liveCountsSwitchModelNavigationAndScreenshot() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val app = context.applicationContext as RephrazApp
        val container = app.container

        val modelId = ModelCatalog.DEFAULT_GEMINI_MODEL
        val expectedDailyLimit = ModelCatalog.KNOWN_DAILY_LIMITS[modelId] ?: 1000
        val hadDummyKey = DUMMY_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
        val priorPinned = container.modelPreferences.getPinnedModel(KeyManager.Provider.GEMINI)

        container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
        if (!hadDummyKey) {
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
        }
        container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, modelId)
        container.quotaTracker.clearAll()
        repeat(4) {
            container.quotaTracker.recordSuccess(modelId)
        }
        container.engineStateRepository.refresh()

        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val titleObj = device.wait(Until.findObject(By.text("Today's Limit")), UI_TIMEOUT_MS)
                assertNotNull("Today's Limit card must render when an API key is configured", titleObj)

                val modelObj = device.wait(Until.findObject(By.text(modelId)), UI_TIMEOUT_MS)
                assertNotNull("Model name '$modelId' must be visible in Today's Limit card", modelObj)

                val countText4 = "4 of $expectedDailyLimit used today"
                val countObj = device.wait(Until.findObject(By.text(countText4)), UI_TIMEOUT_MS)
                assertNotNull("Live count '$countText4' must be visible in Today's Limit card", countObj)

                val switchObj = device.wait(Until.findObject(By.text("Switch Model")), UI_TIMEOUT_MS)
                assertNotNull("Switch Model pill button must be visible in Today's Limit card", switchObj)

                // Verify visual ordering & hierarchy bounds:
                // Model name sits directly above count line and has larger vertical height than count & reset lines
                assertTrue(
                    "Model name (${modelObj.visibleBounds.top}) must appear below 'Today's Limit' title (${titleObj.visibleBounds.top})",
                    modelObj.visibleBounds.top > titleObj.visibleBounds.top
                )
                assertTrue(
                    "Count line (${countObj.visibleBounds.top}) must appear directly beneath model name (${modelObj.visibleBounds.bottom})",
                    countObj.visibleBounds.top >= modelObj.visibleBounds.bottom - 4
                )

                // Capture real emulator screenshots (full Home screen + cropped Today's Limit card)
                val picturesDir = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                assertNotNull("App external pictures directory must be writable", picturesDir)
                picturesDir!!.mkdirs()
                val fullShot = File(picturesDir, "today_limit_home.png")
                assertTrue("Emulator screenshot capture must succeed", device.takeScreenshot(fullShot))

                val cardShot = File(picturesDir, "today_limit_card.png")
                val fullBitmap = BitmapFactory.decodeFile(fullShot.absolutePath)
                if (fullBitmap != null) {
                    val top = (titleObj.visibleBounds.top - 72).coerceAtLeast(0)
                    val bottom = (switchObj.visibleBounds.bottom + 72).coerceAtMost(fullBitmap.height)
                    val cropHeight = (bottom - top).coerceAtLeast(1)
                    val cropped = Bitmap.createBitmap(fullBitmap, 0, top, fullBitmap.width, cropHeight)
                    FileOutputStream(cardShot).use { out ->
                        cropped.compress(Bitmap.CompressFormat.PNG, 100, out)
                    }
                    cropped.recycle()
                    fullBitmap.recycle()
                }

                // Stage copies in /data/local/tmp so adb pull can retrieve them after test runner teardown
                runShellCommand(instrumentation, "mkdir -p /data/local/tmp/rephraz-screenshots")
                runShellCommand(instrumentation, "cp ${fullShot.absolutePath} /data/local/tmp/rephraz-screenshots/today_limit_home.png")
                if (cardShot.exists()) {
                    runShellCommand(instrumentation, "cp ${cardShot.absolutePath} /data/local/tmp/rephraz-screenshots/today_limit_card.png")
                }

                // Regression 1: Live quota count updates directly from QuotaTracker
                scenario.onActivity {
                    container.quotaTracker.recordSuccess(modelId)
                    container.engineStateRepository.refresh()
                }
                instrumentation.waitForIdleSync()
                val countText5 = "5 of $expectedDailyLimit used today"
                var sawUpdatedCount = device.wait(Until.hasObject(By.text(countText5)), 10_000L)
                if (!sawUpdatedCount) {
                    // Exercise real app-return ON_RESUME lifecycle refresh and clear UiAutomator node cache
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                    scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                    instrumentation.waitForIdleSync()
                    sawUpdatedCount = device.wait(Until.hasObject(By.text(countText5)), UI_TIMEOUT_MS)
                }
                val actualCountText = device.findObject(By.textContains("used today"))?.text
                assertTrue(
                    "Today's Limit card must update live to '$countText5' (actual='$actualCountText', tracker=${container.quotaTracker.getModelQuota(modelId).successCount})",
                    sawUpdatedCount
                )

                // Regression 2: Switch Model pill still navigates to Settings / Model picker
                val switchButton = device.wait(Until.findObject(By.text("Switch Model")), UI_TIMEOUT_MS)
                assertNotNull(switchButton)
                switchButton.click()
                assertTrue(
                    "Tapping Switch Model must open Settings with the Model section",
                    device.wait(Until.hasObject(By.text("Refresh models")), UI_TIMEOUT_MS)
                )
            }
        } finally {
            container.quotaTracker.clearAll()
            container.modelPreferences.setPinnedModel(KeyManager.Provider.GEMINI, priorPinned)
            if (!hadDummyKey) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_KEY)
            }
            container.engineStateRepository.refresh()
        }
    }

    private fun clickSafely(message: String, maxAttempts: Int = 3, find: () -> UiObject2?) {
        var lastError: Throwable? = null
        repeat(maxAttempts) {
            try {
                val node = find()
                assertNotNull(message, node)
                node!!.click()
                return
            } catch (e: StaleObjectException) {
                lastError = e
                settleUi()
            }
        }
        throw AssertionError("$message (stale after $maxAttempts attempts)", lastError)
    }

    private fun tapCenterSafely(
        device: UiDevice,
        message: String,
        maxAttempts: Int = 5,
        find: () -> UiObject2?
    ) {
        var lastError: Throwable? = null
        repeat(maxAttempts) {
            try {
                val node = find()
                assertNotNull(message, node)
                val center = node!!.visibleCenter
                device.click(center.x, center.y)
                return
            } catch (e: StaleObjectException) {
                lastError = e
                settleUi()
            }
        }
        throw AssertionError("$message (stale after $maxAttempts attempts)", lastError)
    }

    private fun scrollUntilTextVisible(device: UiDevice, text: String, maxSwipes: Int = 5) {
        if (device.hasObject(By.text(text))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.78).toInt(), w / 2, (h * 0.25).toInt(), 18)
            if (device.wait(Until.hasObject(By.text(text)), 800L)) return
        }
    }

    private fun scrollUntilTextContainsVisible(device: UiDevice, substring: String, maxSwipes: Int = 5) {
        if (device.hasObject(By.textContains(substring))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.78).toInt(), w / 2, (h * 0.25).toInt(), 18)
            if (device.wait(Until.hasObject(By.textContains(substring)), 800L)) return
        }
    }

    private fun scrollUpUntilTextContainsVisible(device: UiDevice, substring: String, maxSwipes: Int = 6) {
        if (device.hasObject(By.textContains(substring))) return
        val w = device.displayWidth
        val h = device.displayHeight
        repeat(maxSwipes) {
            device.swipe(w / 2, (h * 0.30).toInt(), w / 2, (h * 0.75).toInt(), 18)
            if (device.wait(Until.hasObject(By.textContains(substring)), 800L)) return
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

    private fun runShellCommand(instrumentation: android.app.Instrumentation, command: String) {
        val pfd = instrumentation.uiAutomation.executeShellCommand(command)
        android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).use { it.readBytes() }
    }
}
