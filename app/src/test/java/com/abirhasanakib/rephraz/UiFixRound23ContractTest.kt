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
    fun item8_item9_bundledCommandsHaveExact32SingleTriggersJsonNamesWinAndZeroHiddenOrFullFormTriggers() {
        // Single canonical JSON only — duplicate root JSON must not exist
        assertFalse(File("../Rephraz_commands.json").exists())
        assertFalse(File("../FixPop_commands.json").exists())
        assertFalse(File("Rephraz_commands.json").exists())
        assertFalse(File("FixPop_commands.json").exists())

        val snippets = DatabaseSeeder.parseSeedCommandsJson(loadAssetsJson(), activePrefix = "?", baseCreatedAtMs = 10_000L)
        assertEquals(32, snippets.size)

        // Exact 12 short triggers with JSON names winning
        val expectedShorts = mapOf(
            "?ans" to "Answer",
            "?short" to "Shorten",
            "?frnd" to "Make Friendly",
            "?en" to "To English",
            "?bn" to "To Bangla",
            "?why" to "Explain",
            "?fact" to "Fact Check",
            "?key" to "Key Points",
            "?idea" to "Brainstorm",
            "?cmt" to "Comment",
            "?play" to "Playful",
            "?opt" to "Optimize"
        )
        for ((shortTrigger, expectedName) in expectedShorts) {
            val row = snippets.find { it.trigger == shortTrigger }
            assertNotNull("Missing short command $shortTrigger", row)
            assertEquals("JSON name must win for $shortTrigger", expectedName, row!!.label)
            assertEquals(expectedName, CommandsViewModel.displayNameForCommand(row, "?"))
        }

        // Verify key JSON names win over legacy displayName overrides (?fix -> Fix, ?grammar -> Fix Grammar, ?simple -> Make Simple)
        assertEquals("Fix", CommandsViewModel.displayNameForCommand(snippets.first { it.trigger == "?fix" }, "?"))
        assertEquals("Fix Grammar", CommandsViewModel.displayNameForCommand(snippets.first { it.trigger == "?grammar" }, "?"))
        assertEquals("Make Simple", CommandsViewModel.displayNameForCommand(snippets.first { it.trigger == "?simple" }, "?"))
        assertEquals("Make Formal", CommandsViewModel.displayNameForCommand(snippets.first { it.trigger == "?formal" }, "?"))
        assertEquals("Improve Writing", CommandsViewModel.displayNameForCommand(snippets.first { it.trigger == "?improve" }, "?"))

        // Build production registry from Room rows — cmds count equals exact visible count (32 AI / 0 static)
        val registry = CommandRegistry.fromDatabaseSnippets(snippets, activePrefix = "?")
        assertEquals(32, registry.aiTriggerCount)
        assertEquals(0, registry.staticTriggerCount)

        // Short triggers fire everywhere (Registry + ProcessTextActivity)
        for (shortTrigger in expectedShorts.keys) {
            val match = registry.matchBestCandidate(listOf("hello world $shortTrigger "))
            assertNotNull("Short trigger $shortTrigger must match", match)
            assertEquals(shortTrigger, match!!.second)
            val pt = ProcessTextActivity.resolveTrailingCommand("hello world $shortTrigger", registry)
            assertNotNull("ProcessTextActivity must resolve $shortTrigger", pt)
            assertEquals(shortTrigger, pt!!.trigger)
        }

        // Full forms of the 12 short commands MUST NOT fire anywhere
        val blockedFullForms = listOf(
            "?answer", "?shorten", "?friendly", "?english", "?bangla", "?explain",
            "?factcheck", "?keypoints", "?brainstorm", "?comment", "?playful", "?optimize"
        )
        for (fullForm in blockedFullForms) {
            assertNull("Full form $fullForm must not resolve in AiCommand", AiCommand.fromTrigger(fullForm))
            assertNull("Full form $fullForm must not match in registry", registry.matchBestCandidate(listOf("hello world $fullForm ")))
            assertNull("Full form $fullForm must not resolve in ProcessTextActivity", ProcessTextActivity.resolveTrailingCommand("hello world $fullForm", registry))
        }

        // ?translate AND ?translate:xx must both keep working
        val translateMatch = registry.matchBestCandidate(listOf("hello world ?translate "))
        assertNotNull("?translate must match", translateMatch)
        assertEquals("?translate", translateMatch!!.second)
        val dynamicMatch = registry.matchBestCandidate(listOf("hello world ?translate:es "))
        assertNotNull("?translate:es must match", dynamicMatch)
        assertEquals("?translate:es", dynamicMatch!!.second)
        assertNotNull(ProcessTextActivity.resolveTrailingCommand("hello world ?translate", registry))
        assertNotNull(ProcessTextActivity.resolveTrailingCommand("hello world ?translate:ja", registry))

        // ALL hidden legacy triggers MUST NOT fire anywhere
        val deletedHidden = listOf("?imp", "?hum", "?op", "?bl", "?slgn", "?ft", "?red", "?titles", "?tweet", "?outline")
        for (hidden in deletedHidden) {
            assertNull("Hidden trigger $hidden must not resolve in AiCommand", AiCommand.fromTrigger(hidden))
            assertNull("Hidden trigger $hidden must not match in registry", registry.matchBestCandidate(listOf("hello $hidden ")))
            assertNull("Hidden trigger $hidden must not resolve in ProcessTextActivity", ProcessTextActivity.resolveTrailingCommand("hello $hidden", registry))
        }
    }

    @Test
    fun item8_deletedBuiltInNeverResurrects_andRekeyPreservesUsageAndPinsWithoutTouchingHistory() = runTest {
        val snippets = DatabaseSeeder.parseSeedCommandsJson(loadAssetsJson(), activePrefix = "?", baseCreatedAtMs = 10_000L)
        // Delete ?ans
        val remaining = snippets.filterNot { it.trigger == "?ans" }
        val registry = CommandRegistry.fromDatabaseSnippets(remaining, activePrefix = "?")
        assertEquals(31, registry.aiTriggerCount)
        assertNull("Deleted ?ans must not fire", registry.matchBestCandidate(listOf("question ?ans ")))
        assertNull("Old full form ?answer must not fire", registry.matchBestCandidate(listOf("question ?answer ")))
        assertNull("ProcessTextActivity must not resurrect deleted ?ans", ProcessTextActivity.resolveTrailingCommand("question ?ans", registry))

        // Firing ?en records ?en in History, usage counts, and model pins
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
        assertEquals(listOf("?en"), clientSeenTriggers)
        assertEquals(listOf("?en"), recordedTriggers)

        // Re-keying usage counts and model pins preserves counts & pins while leaving History untouched
        val prefs = ModelPreferences.createForTesting()
        prefs.setCommandOverride("?english", CommandModelOverride(explicitModelId = "gemini-2.5-flash"))
        val repo = EngineStateRepository.createForTesting(
            keyManager = KeyManager.createForTesting(),
            modelPreferences = prefs
        )
        repo.recordSuccessfulReplacement("?english", "com.whatsapp", "bonjour", "hello")
        repo.recordSuccessfulReplacement("?answer", "com.whatsapp", "2+2", "4")

        val renames = mapOf("?english" to "?en", "?answer" to "?ans")
        repo.rekeyCommandTriggers(renames)
        prefs.rekeyCommandOverrides(renames)

        assertEquals(1, repo.snapshot().commandUsageCounts["?en"])
        assertEquals(1, repo.snapshot().commandUsageCounts["?ans"])
        assertNull(repo.snapshot().commandUsageCounts["?english"])
        assertNull(repo.snapshot().commandUsageCounts["?answer"])
        // History entries MUST remain completely untouched
        assertEquals(listOf("?answer", "?english"), repo.snapshot().historyEntries.map { it.trigger })
        // Model pin re-keyed from ?english -> ?en
        assertEquals("gemini-2.5-flash", prefs.resolvePlan(KeyManager.Provider.GEMINI, "?en").primaryModelId)
        assertNull(prefs.getCommandOverride("?english"))
    }

    @Test
    fun item8_codecExportsTriggerOnly_ignoresAliasOnImport_andRoomSchemaV3HasNoAlias() {
        val exported = CommandsTransferCodec.exportToJson(
            listOf(
                SnippetEntity(trigger = "?ans", body = "Answer clearly.", label = "Answer", isAi = true),
                SnippetEntity(trigger = "?fix", body = "Fix grammar.", label = "Fix", isAi = true)
            )
        )
        val root = JSONObject(exported)
        val cmds = root.getJSONArray("commands")
        assertEquals("?ans", cmds.getJSONObject(0).getString("trigger"))
        assertFalse("Export must never write alias field", cmds.getJSONObject(0).has("alias"))
        assertFalse("Export must never write alias field", cmds.getJSONObject(1).has("alias"))

        // Old v2 export file containing an "alias" field MUST import cleanly using trigger only
        val oldExportWithAlias = """
            {
              "app": "Rephraz",
              "version": 2,
              "commands": [
                {"trigger": "?custom", "alias": "?cst", "body": "Do custom thing", "label": "Custom", "isAi": true}
              ]
            }
        """.trimIndent()
        val parsedOld = CommandsTransferCodec.parseImportJson(oldExportWithAlias, activePrefix = "!") as CommandsTransferCodec.ParseResult.Valid
        assertEquals(1, parsedOld.commands.size)
        assertEquals("!custom", parsedOld.commands[0].trigger)
        assertEquals("Do custom thing", parsedOld.commands[0].body)

        // Room schema v3 exists with NO alias column and NO index_snippets_alias; v1->v3 & v2->v3 registered
        val schemaV3 = listOf(
            File("schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/3.json"),
            File("app/schemas/com.abirhasanakib.rephraz.data.local.AppDatabase/3.json")
        ).first { it.exists() }.readText()
        assertFalse("Room v3 schema must NOT contain alias column", schemaV3.contains("\"columnName\": \"alias\""))
        assertFalse("Room v3 schema must NOT contain index_snippets_alias", schemaV3.contains("index_snippets_alias"))
        assertEquals(3, AppDatabase.MIGRATIONS.size)
        assertEquals(1, AppDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, AppDatabase.MIGRATION_1_2.endVersion)
        assertEquals(2, AppDatabase.MIGRATION_2_3.startVersion)
        assertEquals(3, AppDatabase.MIGRATION_2_3.endVersion)
        assertEquals(1, AppDatabase.MIGRATION_1_3.startVersion)
        assertEquals(3, AppDatabase.MIGRATION_1_3.endVersion)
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
