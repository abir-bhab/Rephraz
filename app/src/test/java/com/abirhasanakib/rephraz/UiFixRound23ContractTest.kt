// app/src/test/java/com/abirhasanakib/rephraz/UiFixRound23ContractTest.kt
package com.abirhasanakib.rephraz

import com.abirhasanakib.rephraz.data.local.AppDatabase
import com.abirhasanakib.rephraz.data.local.CommandsTransferCodec
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.TextTransformClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.CommandModelOverride
import com.abirhasanakib.rephraz.engine.EngineStateRepository
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.ReplacementCoordinator
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextFieldPort
import com.abirhasanakib.rephraz.service.TriggerEngine
import com.abirhasanakib.rephraz.ui.ProcessTextActivity
import com.abirhasanakib.rephraz.ui.screen.extractAutoPasteApiKey
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class UiFixRound23ContractTest {

    private class LocalPort(initialText: String = "", initialClipboard: String? = null) : TextFieldPort {
        override val packageName: String = "com.example.notes"
        var text: String = initialText
        var clipboard: String? = initialClipboard
        val toasts = mutableListOf<String>()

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

        override fun readFromClipboard(): String? = clipboard

        override fun showToast(message: String, longDuration: Boolean) {
            toasts.add(message)
        }
    }

    private fun loadAssetsJson(): String {
        val file = listOf(
            File("src/main/assets/Rephraz_commands.json"),
            File("app/src/main/assets/Rephraz_commands.json")
        ).first { it.exists() }
        return file.readText()
    }

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
    }

    @Test
    fun item8_item9_bundledCommandsHaveExact32Commands12VisibleAliasesAndZeroHiddenTriggers() {
        // Single canonical JSON only — duplicate root JSON must not exist
        assertFalse(File("../Rephraz_commands.json").exists())
        assertFalse(File("../FixPop_commands.json").exists())
        assertFalse(File("Rephraz_commands.json").exists())
        assertFalse(File("FixPop_commands.json").exists())

        val snippets = DatabaseSeeder.parseSeedCommandsJson(loadAssetsJson(), activePrefix = "?", baseCreatedAtMs = 10_000L)
        assertEquals(32, snippets.size)

        val expectedAliases = mapOf(
            "?answer" to ("?ans" to "Answer"),
            "?comment" to ("?cmt" to "Comment"),
            "?optimize" to ("?opt" to "Optimize"),
            "?friendly" to ("?frnd" to "Friendly"),
            "?english" to ("?en" to "English"),
            "?bangla" to ("?bn" to "Bangla"),
            "?shorten" to ("?short" to "Shorten"),
            "?brainstorm" to ("?idea" to "Brainstorm"),
            "?explain" to ("?why" to "Explain"),
            "?factcheck" to ("?fact" to "Fact Check"),
            "?keypoints" to ("?key" to "Key Points"),
            "?playful" to ("?play" to "Playful")
        )

        val actualAliased = snippets.filter { it.alias != null }
        assertEquals("Exactly 12 commands must have a short alias", 12, actualAliased.size)
        for ((canonical, pair) in expectedAliases) {
            val (expectedAlias, expectedLabel) = pair
            val row = snippets.find { it.trigger == canonical }
            assertNotNull("Missing canonical command $canonical", row)
            assertEquals("Alias mismatch for $canonical", expectedAlias, row!!.alias)
            assertEquals("Display trigger chip must show short alias for $canonical", expectedAlias, row.displayTrigger)
            assertEquals("Full name mismatch for $canonical", expectedLabel, row.label)
        }

        // Commands without short form keep full trigger chip and NULL alias (never blank string)
        val nonAliased = snippets.filter { it.alias == null }
        assertEquals(20, nonAliased.size)
        nonAliased.forEach { row ->
            assertNull(row.alias)
            assertEquals(row.trigger, row.displayTrigger)
        }

        // Build production registry from Room rows — cmds count equals exact visible count (32 AI / 0 static)
        val registry = CommandRegistry.fromDatabaseSnippets(snippets, activePrefix = "?")
        assertEquals(32, registry.aiTriggerCount)
        assertEquals(0, registry.staticTriggerCount)

        // Both short alias AND full trigger fire and resolve to canonical trigger
        for ((canonical, pair) in expectedAliases) {
            val alias = pair.first
            val shortMatch = registry.matchBestCandidate(listOf("hello world $alias "))
            val fullMatch = registry.matchBestCandidate(listOf("hello world $canonical "))
            assertNotNull("Short alias $alias must match", shortMatch)
            assertNotNull("Full trigger $canonical must match", fullMatch)
            assertEquals(alias, shortMatch!!.second)
            assertEquals(canonical, fullMatch!!.second)
            assertEquals(canonical, registry.canonicalTrigger(shortMatch.second))
            assertEquals(canonical, registry.canonicalTrigger(fullMatch.second))
            assertEquals(registry.getInstruction(canonical), registry.getInstruction(alias))

            // ProcessTextActivity wired to same registry resolves alias -> canonical trigger
            val ptShort = ProcessTextActivity.resolveTrailingCommand("hello world $alias", registry)
            assertNotNull("ProcessTextActivity must resolve alias $alias", ptShort)
            assertEquals(canonical, ptShort!!.trigger)
            assertEquals(alias, ptShort.matchedTrigger)
        }

        // Item 9: ALL hidden legacy triggers MUST NOT fire anywhere
        val deletedHidden = listOf("?imp", "?hum", "?op", "?bl", "?slgn", "?ft", "?red", "?titles", "?tweet", "?outline")
        for (hidden in deletedHidden) {
            assertNull("Hidden trigger $hidden must not resolve in AiCommand", AiCommand.fromTrigger(hidden))
            assertNull("Hidden trigger $hidden must not match in registry", registry.matchBestCandidate(listOf("hello $hidden ")))
            assertNull("Hidden trigger $hidden must not resolve in ProcessTextActivity", ProcessTextActivity.resolveTrailingCommand("hello $hidden", registry))
        }
    }

    @Test
    fun item8_deletedBuiltInNeverResurrectsAndCanonicalTriggerUsedForHistoryCountsAndPins() = runTest {
        val snippets = DatabaseSeeder.parseSeedCommandsJson(loadAssetsJson(), activePrefix = "?", baseCreatedAtMs = 10_000L)
        // Delete ?answer (alias ?ans)
        val remaining = snippets.filterNot { it.trigger == "?answer" }
        val registry = CommandRegistry.fromDatabaseSnippets(remaining, activePrefix = "?")
        assertEquals(31, registry.aiTriggerCount)
        assertNull("Deleted ?answer must not fire", registry.matchBestCandidate(listOf("question ?answer ")))
        assertNull("Deleted ?answer's alias ?ans must not fire", registry.matchBestCandidate(listOf("question ?ans ")))
        assertNull("ProcessTextActivity must not resurrect deleted ?ans", ProcessTextActivity.resolveTrailingCommand("question ?ans", registry))

        // Firing visible alias ?en records canonical ?english in History, usage counts, and model pins
        val recordedTriggers = mutableListOf<String>()
        val clientSeenTriggers = mutableListOf<String?>()
        val fakeClient = object : TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult =
                AiResult.Success("English: $text")
            override suspend fun transform(text: String, instruction: String, trigger: String?): AiResult {
                clientSeenTriggers.add(trigger)
                return AiResult.Success("English: $text")
            }
            override fun resetClient(reason: String) {}
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { fakeClient },
            mainDispatcher = dispatcher,
            onReplacementSuccess = { trigger, _, _, _, _, _ -> recordedTriggers.add(trigger) }
        )
        coordinator.updateRegistry(registry)

        val port = LocalPort("bonjour tout le monde ?en ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("English: bonjour tout le monde", port.text)
        assertEquals(listOf("?english"), clientSeenTriggers)
        assertEquals(listOf("?english"), recordedTriggers)

        // ModelPreferences pin keyed by canonical trigger works even across prefix changes
        val prefs = ModelPreferences.createForTesting()
        prefs.setCommandOverride("?english", CommandModelOverride(explicitModelId = "gemini-2.5-flash"))
        assertEquals("gemini-2.5-flash", prefs.resolvePlan(KeyManager.Provider.GEMINI, "!english").primaryModelId)
    }

    @Test
    fun item8_blankAliasSanitizedToNull_andCodecV2RoundTripsAliasesWhileReadingV1() {
        assertNull(SnippetEntity.sanitizeAlias(null))
        assertNull(SnippetEntity.sanitizeAlias(""))
        assertNull(SnippetEntity.sanitizeAlias("   "))
        assertEquals("?ans", SnippetEntity.sanitizeAlias("  ?ans  "))

        val v2Export = CommandsTransferCodec.exportToJson(
            listOf(
                SnippetEntity(trigger = "?answer", alias = "?ans", body = "Answer clearly.", label = "Answer", isAi = true),
                SnippetEntity(trigger = "?fix", alias = "   ", body = "Fix grammar.", label = "Fix Grammar", isAi = true)
            )
        )
        val root = JSONObject(v2Export)
        assertEquals(2, root.getInt("version"))
        val cmds = root.getJSONArray("commands")
        assertEquals("?ans", cmds.getJSONObject(0).getString("alias"))
        assertFalse("Blank alias must not be serialized into JSON", cmds.getJSONObject(1).has("alias"))

        // Prefix adaptation migrates both trigger and alias on import
        val parsedBang = CommandsTransferCodec.parseImportJson(v2Export, activePrefix = "!") as CommandsTransferCodec.ParseResult.Valid
        assertEquals("!answer", parsedBang.commands[0].trigger)
        assertEquals("!ans", parsedBang.commands[0].alias)
        assertEquals("!fix", parsedBang.commands[1].trigger)
        assertNull(parsedBang.commands[1].alias)

        // Still reads v1 files cleanly
        val v1Json = """
            {
              "app": "Rephraz",
              "version": 1,
              "commands": [
                {"trigger": "?custom", "body": "Do custom thing", "label": "Custom", "isAi": true}
              ]
            }
        """.trimIndent()
        val parsedV1 = CommandsTransferCodec.parseImportJson(v1Json) as CommandsTransferCodec.ParseResult.Valid
        assertEquals(1, parsedV1.commands.size)
        assertNull(parsedV1.commands[0].alias)

        // Room schema v2 matches MIGRATION_1_2 exact index name
        val schemaV2 = listOf(
            File("schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/2.json"),
            File("app/schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/2.json")
        ).first { it.exists() }.readText()
        assertTrue(schemaV2.contains("\"name\": \"index_snippets_alias\""))
        assertEquals(1, AppDatabase.MIGRATIONS.size)
        assertEquals(1, AppDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, AppDatabase.MIGRATION_1_2.endVersion)
    }

    @Test
    fun item10_allSevenBuiltInsListed_andCopyPasteReplaceExecuteLocallyAndAreUndoable() = runTest {
        val builtIns = CommandsViewModel.builtInCommandsFor("?")
        assertEquals(
            listOf("?copy", "?cut", "?paste", "?replace", "?undo", "?redo", "?translate:xx"),
            builtIns.map { it.trigger }
        )

        var aiCalls = 0
        val neverCalledAi = object : TextTransformClient {
            override suspend fun transform(text: String, instruction: String): AiResult {
                aiCalls++
                return AiResult.Success("SHOULD_NOT_CALL")
            }
            override fun resetClient(reason: String) {}
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { neverCalledAi },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(CommandRegistry.fromDatabaseSnippets(emptyList(), "?"))

        // 1. ?copy copies preceding text to clipboard and leaves text unchanged (trigger stripped)
        val port = LocalPort("Important paragraph ?copy ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Important paragraph", port.text)
        assertEquals("Important paragraph", port.clipboard)
        assertEquals(0, aiCalls)

        // 2. ?paste inserts clipboard text at trigger position, and is undoable + redoable
        nowMs += 600L
        port.text = "Prefix: ?paste "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Prefix: Important paragraph", port.text)

        nowMs += 600L
        port.text = "${port.text} ?undo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Prefix:", port.text)

        nowMs += 600L
        port.text = "${port.text} ?redo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Prefix: Important paragraph", port.text)

        // 3. ?replace old>new replaces EVERY occurrence of old with new, instant, no AI, undoable + redoable
        nowMs += 600L
        port.text = "foo bar foo baz foo ?replace foo>qux "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("qux bar qux baz qux", port.text)

        nowMs += 600L
        port.text = "${port.text} ?undo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("foo bar foo baz foo", port.text)

        nowMs += 600L
        port.text = "${port.text} ?redo "
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("qux bar qux baz qux", port.text)

        assertEquals("Built-ins ?copy/?paste/?replace/?undo/?redo must NEVER hit AI", 0, aiCalls)
    }

    @Test
    fun item8_engineStatePrefixMigrationRewritesUsageCountsAndHistory() {
        val prefs = ModelPreferences.createForTesting(triggerPrefix = "?")
        val repo = EngineStateRepository.createForTesting(
            keyManager = KeyManager.createForTesting(),
            modelPreferences = prefs
        )
        repo.recordSuccessfulReplacement("?english", "com.whatsapp", "bonjour", "hello")
        assertEquals(1, repo.snapshot().commandUsageCounts["?english"])

        prefs.setTriggerPrefix("!")
        repo.migrateTriggerPrefix("?", "!")
        assertEquals(1, repo.snapshot().commandUsageCounts["!english"])
        assertEquals("!english", repo.snapshot().historyEntries.first().trigger)
    }

    @Test
    fun item12_apiKeyAutoPasteHeuristic_acceptsKeysAndRejectsOrdinaryClipboardText() {
        assertEquals("AIzaSyD1234567890abcdef", extractAutoPasteApiKey("  AIzaSyD1234567890abcdef  "))
        assertEquals("gsk_1234567890abcdef1234", extractAutoPasteApiKey("gsk_1234567890abcdef1234"))
        assertEquals("sk-proj-1234567890abcdef", extractAutoPasteApiKey("sk-proj-1234567890abcdef"))

        assertNull(extractAutoPasteApiKey(null))
        assertNull(extractAutoPasteApiKey(""))
        assertNull(extractAutoPasteApiKey("   "))
        assertNull(extractAutoPasteApiKey("hello world from clipboard"))
        assertNull(extractAutoPasteApiKey("https://aistudio.google.com/apikey"))
        assertNull(extractAutoPasteApiKey("line1\nline2"))
        assertNull(extractAutoPasteApiKey("short"))
        assertNull(extractAutoPasteApiKey("supercalifragilisticexpialidocious"))
    }
}
