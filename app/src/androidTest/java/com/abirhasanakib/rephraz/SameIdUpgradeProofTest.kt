// app/src/androidTest/java/com/abirhasanakib/rephraz/SameIdUpgradeProofTest.kt
package com.abirhasanakib.rephraz

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.SpeedMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.io.File

/**
 * Automated Same-ID Upgrade Proof for Rephraz (`com.abirhasanakib.rephraz` / `.debug`).
 *
 * Proves that after a fresh install of Rephraz, persisting:
 *   1. An API key (via [KeyManager] backed by `rephraz_secure_keys` / `rephraz_fallback_keys`),
 *   2. A custom AI command (`SnippetEntity` with `isAi = true` in Room `rephraz.db`),
 *   3. A static text snippet (`SnippetEntity` with `isAi = false` in Room `rephraz.db`),
 *   4. An edited built-in prompt (`?formal` in Room `rephraz.db`),
 *   5. A replacement History entry, and
 *   6. User Settings (`showFixingIndicator` and `speedMode`)
 * all survive installing the SAME APK over the existing install (`adb install -r`).
 *
 * Runs cleanly both:
 * - As part of standard `connectedDebugAndroidTest` (ordered via [MethodSorters.NAME_ASCENDING],
 *   with cleanup in [step2_verifyKeyCustomCommandAndSnippetSurviveUpgrade]), and
 * - As a two-phase CI proof separated by `adb install -r app-debug.apk`:
 *   1. `am instrument -w -e class com.abirhasanakib.rephraz.SameIdUpgradeProofTest#step1_seedKeyCustomCommandAndSnippet ...`
 *   2. `adb install -r app/build/outputs/apk/debug/app-debug.apk`
 *   3. `am instrument -w -e class com.abirhasanakib.rephraz.SameIdUpgradeProofTest#step2_verifyKeyCustomCommandAndSnippetSurviveUpgrade ...`
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class SameIdUpgradeProofTest {

    companion object {
        private const val TAG = "SameIdUpgradeProof"
        private const val EXPECTED_DEBUG_PACKAGE = "com.abirhasanakib.rephraz.debug"
        private const val EXPECTED_DB_NAME = "rephraz.db"
        private const val SECURE_KEY_PREFS_XML = "rephraz_secure_keys.xml"
        private const val FALLBACK_KEY_PREFS_XML = "rephraz_fallback_keys.xml"

        // Dummy test-only key (never a real API key; never logged beyond last-4).
        private const val DUMMY_KEY_LAST4 = "7391"
        private const val DUMMY_TEST_KEY = "rephraz-upgrade-proof-dummy-key-7391"

        private const val CUSTOM_COMMAND_TRIGGER = "?upgcmd"
        private const val CUSTOM_COMMAND_BODY = "Rewrite into one concise executive sentence."
        private const val CUSTOM_COMMAND_LABEL = "Upgrade Proof Command"

        private const val SNIPPET_TRIGGER = "?upgsnip"
        private const val SNIPPET_BODY = "Rephraz same-ID upgrade proof signature"
        private const val SNIPPET_LABEL = "Upgrade Proof Snippet"

        private const val EDITED_BUILTIN_TRIGGER = "?formal"
        private const val EDITED_BUILTIN_BODY = "Rewrite in crisp executive tone (same-ID upgrade proof)."

        private const val HISTORY_ORIGINAL = "upgrade proof original text before rewrite"
        private const val HISTORY_RESULT = "Upgrade proof result text after rewrite."
    }

    @Test
    fun step1_seedKeyCustomCommandAndSnippet() {
        runBlocking {
            val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
            assertEquals(
                "Target package must match Rephraz debug applicationId",
                EXPECTED_DEBUG_PACKAGE,
                targetContext.packageName
            )

            val app = targetContext.applicationContext as RephrazApp
            val container = app.container

            // Ensure built-in commands are seeded before adding user items
            DatabaseSeeder.seedCommandsIfNeeded(targetContext, container.database.snippetDao())

            // Make step1 idempotent if re-run on an already-seeded device without writing empty
            // gemini_keys on a fresh install.
            container.snippetRepository.findByTrigger(CUSTOM_COMMAND_TRIGGER)?.let {
                container.snippetRepository.delete(it)
            }
            container.snippetRepository.findByTrigger(SNIPPET_TRIGGER)?.let {
                container.snippetRepository.delete(it)
            }
            if (DUMMY_TEST_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)) {
                container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_TEST_KEY)
            }

            val sharedPrefsDir = File(targetContext.dataDir, "shared_prefs")
            val secureFileBeforeAdd = runCatching {
                File(sharedPrefsDir, SECURE_KEY_PREFS_XML).readText()
            }.getOrDefault("")

            // 1. Enter dummy API key
            container.keyManager.setActiveProvider(KeyManager.Provider.GEMINI)
            container.keyManager.addKey(KeyManager.Provider.GEMINI, DUMMY_TEST_KEY)

            // 2. Enter custom AI command (isAi = true)
            val cmdRowId = container.snippetRepository.insert(
                SnippetEntity(
                    trigger = CUSTOM_COMMAND_TRIGGER,
                    body = CUSTOM_COMMAND_BODY,
                    label = CUSTOM_COMMAND_LABEL,
                    isAi = true
                )
            )
            assertTrue("Custom AI command insert must return positive row ID", cmdRowId > 0L)

            // 3. Enter static text snippet (isAi = false)
            val snippetRowId = container.snippetRepository.insert(
                SnippetEntity(
                    trigger = SNIPPET_TRIGGER,
                    body = SNIPPET_BODY,
                    label = SNIPPET_LABEL,
                    isAi = false
                )
            )
            assertTrue("Text snippet insert must return positive row ID", snippetRowId > 0L)

            // 4. Edit an existing built-in prompt (?formal)
            val builtInFormal = container.snippetRepository.findByTrigger(EDITED_BUILTIN_TRIGGER)
            assertNotNull("Built-in $EDITED_BUILTIN_TRIGGER must exist before editing", builtInFormal)
            container.snippetRepository.update(builtInFormal!!.copy(body = EDITED_BUILTIN_BODY))

            // 5. Record a History entry
            container.engineStateRepository.recordSuccessfulReplacement(
                trigger = "?fix",
                packageName = "com.whatsapp",
                originalText = HISTORY_ORIGINAL,
                resultText = HISTORY_RESULT,
                modelUsed = ModelCatalog.DEFAULT_GEMINI_MODEL,
                providerUsed = KeyManager.Provider.GEMINI
            )

            // 6. Change user Settings preferences
            container.modelPreferences.setShowFixingIndicatorEnabled(false)
            container.modelPreferences.setSpeedMode(SpeedMode.BALANCED)

            // Wait for asynchronous SharedPreferences.apply() writes to flush to disk
            // before process exit / `adb install -r`.
            awaitKeyPrefsFlushedToDisk(sharedPrefsDir, secureFileBeforeAdd)

            // Confirm all seeded state and the Room DB file are present prior to reinstall
            assertTrue(
                "Room database $EXPECTED_DB_NAME must exist on disk",
                targetContext.getDatabasePath(EXPECTED_DB_NAME).exists()
            )
            assertTrue(
                "Seeded dummy key (…$DUMMY_KEY_LAST4) must be present in KeyManager",
                DUMMY_TEST_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
            )
            assertEquals(
                "Active provider must be GEMINI",
                KeyManager.Provider.GEMINI,
                container.keyManager.getActiveProvider()
            )
            assertNotNull(
                "Custom AI command must be persisted in Room DB",
                container.snippetRepository.findByTrigger(CUSTOM_COMMAND_TRIGGER)
            )
            assertNotNull(
                "Text snippet must be persisted in Room DB",
                container.snippetRepository.findByTrigger(SNIPPET_TRIGGER)
            )
            assertEquals(
                "Edited built-in prompt must be persisted in Room DB",
                EDITED_BUILTIN_BODY,
                container.snippetRepository.findByTrigger(EDITED_BUILTIN_TRIGGER)?.body
            )
            assertTrue(
                "History entry must be recorded before upgrade",
                container.engineStateRepository.snapshot().historyEntries.any {
                    it.originalPreview == HISTORY_ORIGINAL && it.resultPreview == HISTORY_RESULT
                }
            )
            assertFalse(container.modelPreferences.isShowFixingIndicatorEnabled())
            assertEquals(SpeedMode.BALANCED, container.modelPreferences.getSpeedMode())

            Log.i(
                TAG,
                "Step 1 seeded: pkg=${targetContext.packageName}, key=…$DUMMY_KEY_LAST4, " +
                    "cmd=$CUSTOM_COMMAND_TRIGGER, snippet=$SNIPPET_TRIGGER, edited=$EDITED_BUILTIN_TRIGGER, history=1, settings=custom"
            )
        }
    }

    @Test
    fun step2_verifyKeyCustomCommandAndSnippetSurviveUpgrade() {
        runBlocking {
            val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
            assertEquals(
                "Target package must remain Rephraz debug applicationId after upgrade",
                EXPECTED_DEBUG_PACKAGE,
                targetContext.packageName
            )

            val app = targetContext.applicationContext as RephrazApp
            val container = app.container

            try {
                // 1. Verify API key survived (read via fresh KeyManager instance directly from disk prefs)
                val freshKeyManager = KeyManager(targetContext)
                assertEquals(
                    "Active provider must survive same-ID upgrade",
                    KeyManager.Provider.GEMINI,
                    freshKeyManager.getActiveProvider()
                )
                val persistedKeys = freshKeyManager.getKeys(KeyManager.Provider.GEMINI)
                assertTrue(
                    "Dummy API key (…$DUMMY_KEY_LAST4) must survive same-ID upgrade",
                    DUMMY_TEST_KEY in persistedKeys
                )
                assertEquals(
                    "Key last-4 must match seeded dummy key",
                    DUMMY_KEY_LAST4,
                    freshKeyManager.getPrimaryKeyLast4(KeyManager.Provider.GEMINI)
                )
                assertTrue(
                    "AppContainer KeyManager must load persisted key (…$DUMMY_KEY_LAST4)",
                    DUMMY_TEST_KEY in container.keyManager.getKeys(KeyManager.Provider.GEMINI)
                )

                // 2. Verify custom AI command survived
                val persistedCmd = container.snippetRepository.findByTrigger(CUSTOM_COMMAND_TRIGGER)
                assertNotNull(
                    "Custom AI command $CUSTOM_COMMAND_TRIGGER must survive same-ID upgrade",
                    persistedCmd
                )
                assertEquals(CUSTOM_COMMAND_BODY, persistedCmd!!.body)
                assertEquals(CUSTOM_COMMAND_LABEL, persistedCmd.label)
                assertTrue("Custom command must remain an AI command (isAi = true)", persistedCmd.isAi)

                // 3. Verify static text snippet survived
                val persistedSnippet = container.snippetRepository.findByTrigger(SNIPPET_TRIGGER)
                assertNotNull(
                    "Text snippet $SNIPPET_TRIGGER must survive same-ID upgrade",
                    persistedSnippet
                )
                assertEquals(SNIPPET_BODY, persistedSnippet!!.body)
                assertEquals(SNIPPET_LABEL, persistedSnippet.label)
                assertFalse("Text snippet must remain static (isAi = false)", persistedSnippet.isAi)

                // 4. Verify edited built-in prompt survived
                val persistedEdited = container.snippetRepository.findByTrigger(EDITED_BUILTIN_TRIGGER)
                assertNotNull("Edited built-in $EDITED_BUILTIN_TRIGGER must survive upgrade", persistedEdited)
                assertEquals(
                    "Edited built-in prompt body must survive same-ID upgrade",
                    EDITED_BUILTIN_BODY,
                    persistedEdited!!.body
                )

                // 5. Verify History entry survived
                val persistedHistory = container.engineStateRepository.snapshot().historyEntries
                assertTrue(
                    "Recorded History entry must survive same-ID upgrade",
                    persistedHistory.any {
                        it.originalPreview == HISTORY_ORIGINAL && it.resultPreview == HISTORY_RESULT
                    }
                )

                // 6. Verify Settings preferences survived
                assertFalse(
                    "showFixingIndicator=false setting must survive same-ID upgrade",
                    container.modelPreferences.isShowFixingIndicatorEnabled()
                )
                assertEquals(
                    "speedMode=BALANCED setting must survive same-ID upgrade",
                    SpeedMode.BALANCED,
                    container.modelPreferences.getSpeedMode()
                )

                // 7. Verify Room DB & built-in seeded commands remain intact
                assertTrue(
                    "Room database $EXPECTED_DB_NAME must still exist after upgrade",
                    targetContext.getDatabasePath(EXPECTED_DB_NAME).exists()
                )
                val builtInFix = container.snippetRepository.findByTrigger("?fix")
                assertNotNull("Built-in ?fix command must remain intact after upgrade", builtInFix)
                assertTrue("Built-in ?fix command must remain AI", builtInFix!!.isAi)
                val totalRows = container.snippetRepository.count()
                assertTrue(
                    "Expected built-in (32) + custom (2) rows (>= 34) after upgrade, got $totalRows",
                    totalRows >= 34
                )

                Log.i(
                    TAG,
                    "Step 2 PASS: pkg=${targetContext.packageName}, key=…$DUMMY_KEY_LAST4, " +
                        "cmd=$CUSTOM_COMMAND_TRIGGER(isAi=true), snippet=$SNIPPET_TRIGGER(isAi=false), " +
                        "edited=$EDITED_BUILTIN_TRIGGER, history=survived, settings=survived, " +
                        "db=$EXPECTED_DB_NAME($totalRows rows)"
                )
            } finally {
                // Clean up upgrade-proof test artifacts so subsequent instrumentation tests see clean state
                runCatching {
                    container.keyManager.removeKey(KeyManager.Provider.GEMINI, DUMMY_TEST_KEY)
                }
                runCatching {
                    container.snippetRepository.findByTrigger(CUSTOM_COMMAND_TRIGGER)?.let {
                        container.snippetRepository.delete(it)
                    }
                }
                runCatching {
                    container.snippetRepository.findByTrigger(SNIPPET_TRIGGER)?.let {
                        container.snippetRepository.delete(it)
                    }
                }
                runCatching {
                    DatabaseSeeder.restoreDefaultCommands(targetContext, container.database.snippetDao(), "?")
                }
                runCatching {
                    container.engineStateRepository.clearHistory()
                }
                runCatching {
                    container.modelPreferences.setShowFixingIndicatorEnabled(true)
                    container.modelPreferences.setSpeedMode(SpeedMode.FAST)
                }
            }
        }
    }

    private fun awaitKeyPrefsFlushedToDisk(sharedPrefsDir: File, secureContentBeforeAdd: String) {
        val secureFile = File(sharedPrefsDir, SECURE_KEY_PREFS_XML)
        val fallbackFile = File(sharedPrefsDir, FALLBACK_KEY_PREFS_XML)
        val deadline = System.currentTimeMillis() + 5_000L

        while (System.currentTimeMillis() < deadline) {
            if (secureFile.exists() && secureFile.length() > 0L) {
                val content = runCatching { secureFile.readText() }.getOrDefault("")
                // EncryptedSharedPreferences stores 2 Tink keysets + encrypted active_provider + gemini_keys
                val stringEntryCount = Regex("<string\\s").findAll(content).count()
                if (stringEntryCount >= 4 && content != secureContentBeforeAdd) {
                    Thread.sleep(250L)
                    return
                }
            }
            if (fallbackFile.exists() && fallbackFile.length() > 0L) {
                val content = runCatching { fallbackFile.readText() }.getOrDefault("")
                if (content.contains(DUMMY_TEST_KEY)) {
                    Thread.sleep(250L)
                    return
                }
            }
            Thread.sleep(50L)
        }
        Log.w(TAG, "Proceeding after key prefs flush wait (secureExists=${secureFile.exists()}, fallbackExists=${fallbackFile.exists()})")
    }
}
