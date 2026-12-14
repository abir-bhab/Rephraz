// app/src/test/java/com/abirhasanakib/rephraz/Items7And9And10ContractTest.kt
package com.abirhasanakib.rephraz

import android.content.SharedPreferences
import androidx.compose.ui.text.font.FontWeight
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.TextTransformClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.EngineStateRepository
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.ReplacementCoordinator
import com.abirhasanakib.rephraz.service.TextFieldPort
import com.abirhasanakib.rephraz.ui.screen.TodayLimitCardStyles
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId

/**
 * Contract verification tests for:
 * - Item 7: Bundled 32-command asset exact order, fresh-install seeding, upgrade migration safety,
 *   and Restore Defaults restoring the new 32-command set.
 * - Item 9: Full verbatim storage and recovery of History originals alongside results, legacy
 *   entries without saved originals, and unchanged retention/ordering/undo-redo behavior.
 * - Item 10: Today's Limit card typography hierarchy (model name largest & bold, count line one
 *   step smaller, modest card title, smallest grey reset line, Switch Model label smaller than count).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Items7And9And10ContractTest {

    private class InMemorySharedPreferences(
        initial: Map<String, Any?> = emptyMap()
    ) : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>(initial)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
        override fun getString(key: String?, defValue: String?): String? =
            (data[key] as? String) ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? MutableSet<String>) ?: defValues
        override fun getInt(key: String?, defValue: Int): Int =
            (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long =
            (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float =
            (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            private val removals = HashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) pending[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) -> if (v == null) data.remove(k) else data[k] = v }
            }
        }
    }

    private class InMemorySnippetDao(initial: List<SnippetEntity> = emptyList()) : SnippetDao {
        private var nextId = (initial.maxOfOrNull { it.id } ?: 0L) + 1L
        private val items = initial.toMutableList()
        private val flow = MutableStateFlow(items.sortedByDescending { it.createdAt })

        private fun publish() {
            // Mirror Room @Query("SELECT * FROM snippets ORDER BY created_at DESC")
            flow.value = items.sortedByDescending { it.createdAt }
        }

        override fun observeAll(): Flow<List<SnippetEntity>> = flow
        override suspend fun getAll(): List<SnippetEntity> = items.toList()
        override suspend fun findByTrigger(trigger: String): SnippetEntity? =
            items.find { it.trigger == trigger }
        override suspend fun findByTriggerOrAlias(trigger: String): SnippetEntity? =
            items.find { it.trigger == trigger || it.alias == trigger }
        override suspend fun findMatchingTrigger(t1: String, t2: String, t3: String, t4: String): SnippetEntity? =
            items.find {
                it.trigger.equals(t1, true) || it.trigger.equals(t2, true) ||
                    it.trigger.equals(t3, true) || it.trigger.equals(t4, true) ||
                    it.alias.orEmpty().equals(t1, true) || it.alias.orEmpty().equals(t2, true) ||
                    it.alias.orEmpty().equals(t3, true) || it.alias.orEmpty().equals(t4, true)
            }
        override suspend fun triggerExists(trigger: String): Boolean =
            items.any {
                it.trigger.equals(trigger, ignoreCase = true) ||
                    it.alias.orEmpty().equals(trigger, ignoreCase = true)
            }
        override suspend fun count(): Int = items.size
        override suspend fun insert(snippet: SnippetEntity): Long {
            val id = if (snippet.id == 0L) nextId++ else snippet.id
            items.add(snippet.copy(id = id))
            publish()
            return id
        }
        override suspend fun insertAll(snippets: List<SnippetEntity>) {
            for (s in snippets) {
                if (items.none { it.trigger.equals(s.trigger, ignoreCase = true) }) {
                    val id = if (s.id == 0L) nextId++ else s.id
                    items.add(s.copy(id = id))
                }
            }
            publish()
        }
        override suspend fun update(snippet: SnippetEntity) {
            val idx = items.indexOfFirst { it.id == snippet.id }
            if (idx >= 0) {
                items[idx] = snippet
                publish()
            }
        }
        override suspend fun delete(snippet: SnippetEntity) {
            items.removeAll { it.id == snippet.id }
            publish()
        }
        override suspend fun deleteById(id: Long) {
            items.removeAll { it.id == id }
            publish()
        }
        override fun search(query: String): Flow<List<SnippetEntity>> = flow
    }

    private fun loadAssetsCommandsJson(): String {
        val assetsFile = listOf(
            File("src/main/assets/Rephraz_commands.json"),
            File("app/src/main/assets/Rephraz_commands.json")
        ).first { it.exists() }
        // Item 8: duplicate root commands JSON must be deleted (single canonical asset file)
        assertFalse(File("../Rephraz_commands.json").exists())
        assertFalse(File("../FixPop_commands.json").exists())
        assertFalse(File("Rephraz_commands.json").exists())
        assertFalse(File("FixPop_commands.json").exists())
        return assetsFile.readText()
    }

    // ── ITEM 7 TESTS ──

    @Test
    fun item7_freshInstall_seedsExactly32CommandsInExactFileOrder() = runTest {
        val rawJson = loadAssetsCommandsJson()
        val arr = JSONArray(rawJson)
        assertEquals(32, arr.length())

        val expectedTriggers = (0 until arr.length()).map { arr.getJSONObject(it).getString("trigger") }
        val expectedPrompts = (0 until arr.length()).map { arr.getJSONObject(it).getString("prompt") }

        val removedCommands = listOf("?tldr", "?clarify", "?polish", "?proofread", "?emoji")
        for (removed in removedCommands) {
            assertFalse("Removed command $removed must not be in bundled JSON", expectedTriggers.contains(removed))
            assertNull("Removed command $removed must not resolve in AiCommand", com.abirhasanakib.rephraz.data.network.AiCommand.fromTrigger(removed))
            assertFalse("Removed command $removed must not be an AiCommand", com.abirhasanakib.rephraz.data.network.AiCommand.isAiCommand(removed))
            assertNull(
                "Removed command $removed must not resolve in ProcessTextActivity",
                com.abirhasanakib.rephraz.ui.ProcessTextActivity.resolveTrailingCommand("sample text $removed", "?")
            )
        }

        val dao = InMemorySnippetDao()
        val prefs = InMemorySharedPreferences()

        DatabaseSeeder.seedCommandsIfNeededFromJson(
            prefs = prefs,
            jsonString = rawJson,
            snippetDao = dao,
            baseCreatedAtMs = 1_750_000_000_000L
        )

        assertEquals(32, dao.count())
        assertEquals(DatabaseSeeder.CURRENT_SEED_VERSION, prefs.getInt(DatabaseSeeder.KEY_SEED_VERSION, 0))

        // Insertion order (getAll) matches file order
        val all = dao.getAll()
        assertEquals(expectedTriggers, all.map { it.trigger })
        assertEquals(expectedPrompts, all.map { it.body })
        assertTrue(all.all { it.isAi })

        // Display order (ORDER BY created_at DESC, used by CommandsScreen) matches file order
        val displayOrdered = all.sortedByDescending { it.createdAt }
        assertEquals(expectedTriggers, displayOrdered.map { it.trigger })
        assertEquals("?fix", displayOrdered.first().trigger)
        assertEquals("?improve", displayOrdered[1].trigger)
        assertEquals("?debug", displayOrdered.last().trigger)
    }

    @Test
    fun item7_upgradeOverExistingInstall_leavesOldTriggersAndCustomCommandsUntouched() = runTest {
        val rawJson = loadAssetsCommandsJson()
        val existingRows = listOf(
            SnippetEntity(id = 1L, trigger = "?fix", body = "User custom fix prompt", label = "Fix", isAi = true, createdAt = 100L),
            SnippetEntity(id = 2L, trigger = "?imp", body = "Legacy improve prompt", label = "Imp", isAi = true, createdAt = 99L),
            SnippetEntity(id = 3L, trigger = "?bn", body = "Legacy Bangla prompt", label = "Bn", isAi = true, createdAt = 98L),
            SnippetEntity(id = 4L, trigger = "?slgn", body = "Legacy slang short prompt", label = "Slgn", isAi = true, createdAt = 97L),
            SnippetEntity(id = 5L, trigger = "?mycustom", body = "Turn into haiku", label = "Mycustom", isAi = true, createdAt = 96L),
            SnippetEntity(id = 6L, trigger = "?sig", body = "Best regards, Akib", label = "Work", isAi = false, createdAt = 95L)
        )
        val dao = InMemorySnippetDao(existingRows)
        val prefs = InMemorySharedPreferences(
            mapOf(DatabaseSeeder.KEY_SEED_VERSION to DatabaseSeeder.CURRENT_SEED_VERSION)
        )

        DatabaseSeeder.seedCommandsIfNeededFromJson(
            prefs = prefs,
            jsonString = rawJson,
            snippetDao = dao
        )

        // Existing install must remain 100% untouched — zero overwrites, renames, additions, or deletions
        assertEquals(existingRows, dao.getAll())
        assertNotNull("Legacy ?imp trigger must be preserved on upgrade", dao.findByTrigger("?imp"))
        assertNull("New ?improve must NOT be force-added on upgrade", dao.findByTrigger("?improve"))
        assertEquals("User custom fix prompt", dao.findByTrigger("?fix")?.body)
        assertEquals("Turn into haiku", dao.findByTrigger("?mycustom")?.body)
        assertEquals("Best regards, Akib", dao.findByTrigger("?sig")?.body)

        // Even an older pre-v2 install (seed_version = 1) must keep ?imp and custom commands untouched
        val legacyDao = InMemorySnippetDao(
            existingRows + SnippetEntity(id = 7L, trigger = "?slang", body = "Existing slang", label = "Slang", isAi = true, createdAt = 94L)
        )
        val legacyPrefs = InMemorySharedPreferences(mapOf(DatabaseSeeder.KEY_SEED_VERSION to 1))
        DatabaseSeeder.seedCommandsIfNeededFromJson(
            prefs = legacyPrefs,
            jsonString = rawJson,
            snippetDao = legacyDao
        )
        assertNotNull("Legacy ?imp must survive v1->v2 upgrade untouched", legacyDao.findByTrigger("?imp"))
        assertNull("?improve must NOT be force-renamed/added on v1->v2 upgrade", legacyDao.findByTrigger("?improve"))
        assertEquals("User custom fix prompt", legacyDao.findByTrigger("?fix")?.body)
        assertEquals("Turn into haiku", legacyDao.findByTrigger("?mycustom")?.body)
    }

    @Test
    fun item7_restoreDefaults_restoresNew32CommandSetWithoutTouchingCustomCommands() = runTest {
        val rawJson = loadAssetsCommandsJson()
        val arr = JSONArray(rawJson)
        val expectedTriggers = (0 until arr.length()).map { arr.getJSONObject(it).getString("trigger") }

        // Case 1: Empty DB -> Restore Defaults inserts all 32 in exact file order
        val emptyDao = InMemorySnippetDao()
        val restoredAll = DatabaseSeeder.restoreDefaultCommandsFromJson(
            jsonString = rawJson,
            snippetDao = emptyDao,
            baseCreatedAtMs = 1_750_000_000_000L
        )
        assertEquals(32, restoredAll)
        assertEquals(32, emptyDao.count())
        assertEquals(expectedTriggers, emptyDao.getAll().sortedByDescending { it.createdAt }.map { it.trigger })

        // Case 2: User kept a custom ?fix edit and custom commands, deleted all other built-ins
        val partialDao = InMemorySnippetDao(
            listOf(
                SnippetEntity(id = 1L, trigger = "?fix", body = "My custom fix prompt", label = "Fix", isAi = true),
                SnippetEntity(id = 2L, trigger = "?mycmd", body = "Custom AI command", label = "Mycmd", isAi = true),
                SnippetEntity(id = 3L, trigger = "?sig", body = "Best, Akib", label = "Personal", isAi = false)
            )
        )
        val restoredMissing = DatabaseSeeder.restoreDefaultCommandsFromJson(rawJson, partialDao)
        assertEquals(31, restoredMissing)
        assertEquals(34, partialDao.count())
        assertTrue(expectedTriggers.all { partialDao.findByTrigger(it) != null })
        assertEquals("My custom fix prompt", partialDao.findByTrigger("?fix")?.body)
        assertEquals("Custom AI command", partialDao.findByTrigger("?mycmd")?.body)
        assertEquals("Best, Akib", partialDao.findByTrigger("?sig")?.body)
    }

    // ── ITEM 9 TESTS ──

    private class FakePort(override val packageName: String = "com.whatsapp") : TextFieldPort {
        var text: String = ""
        override fun readCurrentTextIfSameTarget(): CharSequence = text
        override fun setTextAndMoveCursorToEnd(newText: String): Boolean {
            text = newText
            return true
        }
        override fun replaceViaClipboardFallback(newText: String): Boolean {
            text = newText
            return true
        }
        override fun copyToClipboard(label: String, text: String): Boolean = true
        override fun showToast(message: String, longDuration: Boolean) {}
    }

    @Test
    fun item9_threeTransformationsInARow_preservesFullOriginalAndResultVerbatimForFirstEntry() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val prefs = InMemorySharedPreferences()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("history-test-key-4321")),
            activeProvider = Provider.GEMINI
        )
        var nowMs = 1_750_000_000_000L
        val repo = EngineStateRepository.createWithPrefsForTesting(
            prefs = prefs,
            keyManager = keyManager,
            clockMs = { nowMs },
            zoneId = ZoneId.of("UTC")
        )

        // Include a >220-char first original so any 180-char truncation would fail this test
        val firstOriginal = "First draft paragraph that intentionally exceeds one hundred and eighty characters " +
            "so we prove Rephraz stores the complete verbatim original text without trimming or appending anything " +
            "— including punctuation, numbers 12345, and line breaks:\nSecond line kept intact."
        val firstResult = "First polished paragraph that also intentionally exceeds one hundred and eighty characters " +
            "to guarantee the Result copy action yields the full, exact replacement text with nothing added " +
            "and nothing trimmed:\nSecond line polished."
        val secondOriginal = "second rough note about friday"
        val secondResult = "Second polished note about Friday."
        val thirdOriginal = "third draft text"
        val thirdResult = "Third final text."

        val outputs = ArrayDeque(listOf(firstResult, secondResult, thirdResult))
        val client = object : TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult =
                AiResult.Success(outputs.removeFirst(), modelUsed = "gemini-3.5-flash-lite", providerUsed = Provider.GEMINI)
            override fun resetClient(reason: String) {}
        }

        val registry = CommandRegistry.Builder()
            .registerLocalTriggers("undo", "redo", "cut")
            .register("?fix", "Fix grammar.", isAi = true, isBuiltInAi = true)
            .register("?improve", "Improve writing.", isAi = true, isBuiltInAi = true)
            .register("?polish", "Polish writing.", isAi = true, isBuiltInAi = true)
            .build()

        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher,
            onReplacementSuccess = { trig, pkg, orig, res, model, prov ->
                repo.recordSuccessfulReplacement(trig, pkg, orig, res, model, prov)
            }
        )
        coordinator.updateRegistry(registry)
        val port = FakePort("com.whatsapp")

        // 1st transformation
        port.text = "$firstOriginal ?fix "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals(firstResult, port.text)

        // 2nd transformation
        nowMs += 1_000L
        port.text = "$secondOriginal ?improve "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals(secondResult, port.text)

        // 3rd transformation
        nowMs += 1_000L
        port.text = "$thirdOriginal ?polish "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals(thirdResult, port.text)

        // Verify undo/redo regression: undo still reverts the latest (3rd) replacement cleanly
        nowMs += 1_000L
        port.text = "$thirdResult ?undo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals(thirdOriginal, port.text)

        nowMs += 1_000L
        port.text = "$thirdOriginal ?redo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals(thirdResult, port.text)

        // Reopen repository from persisted SharedPreferences to prove durable round-trip
        val reopened = EngineStateRepository.createWithPrefsForTesting(
            prefs = prefs,
            keyManager = keyManager,
            clockMs = { nowMs },
            zoneId = ZoneId.of("UTC")
        )
        val entries = reopened.snapshot().historyEntries
        // 3 AI replacements + undo + redo = 5 entries, newest first; first AI replacement is at the end
        assertEquals(5, entries.size)
        val firstEntry = entries.last()
        assertEquals("?fix", firstEntry.trigger)
        assertTrue("First original must be > 180 chars to prove no truncation", firstEntry.originalPreview.length > 180)
        assertTrue("First result must be > 180 chars to prove no truncation", firstEntry.resultPreview.length > 180)
        assertEquals(firstOriginal, firstEntry.originalPreview)
        assertEquals(firstResult, firstEntry.resultPreview)
    }

    @Test
    fun item9_legacyEntryWithoutOriginal_preservesResultAndNeverSubstitutesResultForOriginal() {
        val legacyJson = """
            [
              {
                "ts": 1750000001000,
                "trigger": "?fix",
                "pkg": "com.whatsapp",
                "res": "Fixed text without saved original",
                "model": "gemini-3.5-flash-lite",
                "provider": "GEMINI"
              },
              {
                "ts": 1750000002000,
                "trigger": "?polish",
                "pkg": "com.whatsapp",
                "orig": null,
                "res": "Polished text with null original"
              },
              {
                "ts": 1750000003000,
                "trigger": "?improve",
                "pkg": "com.whatsapp",
                "orig": "",
                "res": "Improved text with empty original"
              }
            ]
        """.trimIndent()

        val entries = EngineStateRepository.deserializeHistoryEntries(legacyJson)
        assertEquals(3, entries.size)

        assertEquals("", entries[0].originalPreview)
        assertEquals("Fixed text without saved original", entries[0].resultPreview)

        assertEquals("", entries[1].originalPreview)
        assertEquals("Polished text with null original", entries[1].resultPreview)

        assertEquals("", entries[2].originalPreview)
        assertEquals("Improved text with empty original", entries[2].resultPreview)
    }

    // ── ITEM 10 TESTS ──

    @Test
    fun item10_todayLimitCardStyles_enforceLockedHierarchy() {
        val modelStyle = TodayLimitCardStyles.ModelName
        val countStyle = TodayLimitCardStyles.CountLine
        val titleStyle = TodayLimitCardStyles.Title
        val resetStyle = TodayLimitCardStyles.ResetLine
        val switchModelButtonStyle = RephrazTextStyles.LabelLg

        assertTrue(
            "Model name must be bold (got ${modelStyle.fontWeight})",
            (modelStyle.fontWeight ?: FontWeight.Normal) >= FontWeight.Bold
        )
        assertTrue(
            "Model name (${modelStyle.fontSize}) must be strictly larger than count line (${countStyle.fontSize})",
            modelStyle.fontSize.value > countStyle.fontSize.value
        )
        assertTrue(
            "Count line (${countStyle.fontSize}) must be strictly larger than 'Today's Limit' title (${titleStyle.fontSize})",
            countStyle.fontSize.value > titleStyle.fontSize.value
        )
        assertTrue(
            "Count line (${countStyle.fontSize}) must be strictly larger than Switch Model button label (${switchModelButtonStyle.fontSize})",
            countStyle.fontSize.value > switchModelButtonStyle.fontSize.value
        )
        assertTrue(
            "'Today's Limit' title (${titleStyle.fontSize}) must be strictly larger than 'Limit resets' line (${resetStyle.fontSize})",
            titleStyle.fontSize.value > resetStyle.fontSize.value
        )
        assertTrue(
            "'Limit resets' line (${resetStyle.fontSize}) must be strictly smaller than Switch Model button label (${switchModelButtonStyle.fontSize})",
            resetStyle.fontSize.value < switchModelButtonStyle.fontSize.value
        )
    }
}
