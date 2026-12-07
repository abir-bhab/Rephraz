// app/src/test/java/com/abirhasanakib/fixpop/service/TextReplaceFlowStressTest.kt
package com.abirhasanakib.fixpop.service

import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.AiResult
import com.abirhasanakib.fixpop.data.network.TextTransformClient
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class TextReplaceFlowStressTest {

    private class FakeTextFieldPort(
        override val packageName: String = "com.whatsapp",
        initialText: String = ""
    ) : TextFieldPort {
        var text: String = initialText
        var selectionStart: Int = initialText.length
        var selectionEnd: Int = initialText.length
        var clipboard: String? = null
        var sameTarget: Boolean = true
        var failDirectSetText: Boolean = false
        val toasts = mutableListOf<String>()
        val observedTexts = mutableListOf<String>()
        var setTextCalls = 0
        var fallbackPasteCalls = 0

        fun type(newContent: String) {
            text = newContent
            selectionStart = newContent.length
            selectionEnd = newContent.length
            observedTexts.add(newContent)
        }

        override fun readCurrentTextIfSameTarget(): CharSequence? =
            if (sameTarget) text else null

        override fun setTextAndMoveCursorToEnd(newText: String): Boolean {
            setTextCalls++
            if (failDirectSetText) return false
            text = newText
            selectionStart = newText.length
            selectionEnd = newText.length
            observedTexts.add(newText)
            return true
        }

        override fun replaceViaClipboardFallback(newText: String): Boolean {
            fallbackPasteCalls++
            val previousClip = clipboard
            clipboard = newText
            text = newText
            selectionStart = newText.length
            selectionEnd = newText.length
            observedTexts.add(newText)
            if (previousClip != null) {
                clipboard = previousClip
            }
            return true
        }

        override fun copyToClipboard(label: String, text: String): Boolean {
            clipboard = text
            return true
        }

        override fun showToast(message: String, longDuration: Boolean) {
            toasts.add(message)
        }
    }

    private class ScriptedTransformClient(
        private val handler: suspend (callIndex: Int, text: String, instruction: String) -> AiResult
    ) : TextTransformClient {
        val callCount = AtomicInteger(0)
        val resetReasons = mutableListOf<String>()
        val seenInstructions = mutableListOf<String>()

        override suspend fun transform(text: String, instruction: String): AiResult {
            val idx = callCount.incrementAndGet()
            seenInstructions.add(instruction)
            return handler(idx, text, instruction)
        }

        override fun resetClient(reason: String) {
            resetReasons.add(reason)
        }
    }

    private fun loadFullProductionRegistry(): CommandRegistry {
        val builder = CommandRegistry.Builder()
            .registerLocalTriggers("?undo", "/undo", "?redo", "/redo", "?cut", "/cut")
            .register("?short", AiCommand.SHORTEN.instruction, isAi = true, isBuiltInAi = true)
            .register("?op", AiCommand.OPT.instruction, isAi = true, isBuiltInAi = true)
            .register("?hum", AiCommand.HUMAN.instruction, isAi = true, isBuiltInAi = true)

        for (cmd in AiCommand.entries) {
            builder.register(cmd.trigger, cmd.instruction, isAi = true, isBuiltInAi = true)
        }

        val jsonFile = listOf(
            File("src/main/assets/FixPop_commands.json"),
            File("app/src/main/assets/FixPop_commands.json")
        ).firstOrNull { it.exists() }
        assertNotNull("FixPop_commands.json must exist in assets", jsonFile)

        val arr = JSONArray(jsonFile!!.readText())
        for (i in 0 until arr.length()) {
            val obj = arr.getJSONObject(i)
            val trigger = obj.getString("trigger").trim()
            val prompt = obj.getString("prompt").trim()
            val isAi = obj.optString("type", "AI").equals("AI", ignoreCase = true)
            builder.register(trigger, prompt, isAi = isAi, isBuiltInAi = isAi)
        }
        return builder.build()
    }

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
    }

    @Test
    fun twentyFiveConsecutiveReplacements_allSucceedWithCursorAtEndAndZeroStuckState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val client = ScriptedTransformClient { idx, text, _ ->
            delay(15)
            AiResult.Success("Rewritten #$idx: $text")
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(loadFullProductionRegistry())

        val port = FakeTextFieldPort()
        val triggers = listOf(
            "?fix", "?human", "?slang", "?imp", "?slgn",
            "?formal", "?casual", "?shorten", "?short", "?polish",
            "?opt", "?op", "?hum", "?red", "?friendly",
            "?clarify", "?simple", "?fluent", "?summary", "?tldr",
            "?grammar", "?proofread", "?confident", "?neutral", "?fix"
        )

        triggers.forEachIndexed { i, trigger ->
            nowMs += 500L
            val payload = "draft message number ${i + 1}"
            // Typing trigger WITHOUT trailing space must NEVER fire
            port.type("$payload $trigger")
            assertFalse("Should not fire before space for $trigger", coordinator.onTextCandidates(listOf(port.text), port))
            assertFalse(coordinator.isReplacing)

            // Pressing Space fires cleanly
            port.type("$payload $trigger ")
            assertTrue("Should fire after space for $trigger", coordinator.onTextCandidates(listOf(port.text), port))
            advanceUntilIdle()

            val expected = "Rewritten #${i + 1}: $payload"
            assertEquals("Cycle #${i + 1} ($trigger) text mismatch", expected, port.text)
            assertEquals("Cycle #${i + 1} cursor start must be at end", expected.length, port.selectionStart)
            assertEquals("Cycle #${i + 1} cursor end must be at end", expected.length, port.selectionEnd)
            assertFalse("isReplacing must be released after cycle #${i + 1}", coordinator.isReplacing)
        }

        assertEquals(25, client.callCount.get())
        assertEquals(25, ServiceDiagnostics.healthSnapshot().successCount)
        assertTrue(port.observedTexts.none { it.contains("Output ONLY") || it.contains("Rewrite the text") })
    }

    @Test
    fun timeoutAndErrorRecovery_resetsClientRespectsCooldownAndRecoversImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 10_000L
        val client = ScriptedTransformClient { idx, text, _ ->
            when (idx) {
                1 -> AiResult.Error("Read timed out", code = 0, isTimeout = true)
                2 -> {
                    // Simulate hung coroutine that exceeds service aiTimeoutMs (500ms in this test)
                    delay(5_000L)
                    AiResult.Success("never reached")
                }
                else -> AiResult.Success("Recovered #$idx: $text")
            }
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            aiTimeoutMs = 500L,
            watchdogTimeoutMs = 1_000L,
            failureCooldownMs = 2_500L,
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(loadFullProductionRegistry())

        val port = FakeTextFieldPort()

        // 1. Client returns timeout error -> client reset + cooldown engaged + isReplacing released
        port.type("first try ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertFalse(coordinator.isReplacing)
        assertEquals("first try ?fix ", port.text)
        assertTrue(client.resetReasons.contains("client_timeout"))

        // Immediate retry within 2.5s cooldown is skipped with SKIP_COOLDOWN
        nowMs += 1_000L
        assertFalse(coordinator.onTextCandidates(listOf(port.text), port))
        assertTrue(ServiceDiagnostics.snapshot().any { it.contains("SKIP_COOLDOWN") })

        // After cooldown expires, same text retries -> hits service withTimeout(500ms) -> resets client cleanly
        nowMs += 2_000L
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceTimeBy(600L)
        advanceUntilIdle()
        assertFalse(coordinator.isReplacing)
        assertTrue(client.resetReasons.any { it.startsWith("service_timeout_") })

        // 3. Different text immediately clears cooldown and succeeds!
        nowMs += 100L
        port.type("second try ?imp ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("Recovered #3: second try", port.text)
        assertEquals(port.text.length, port.selectionStart)
        assertFalse(coordinator.isReplacing)
    }

    @Test
    fun watchdogReset_breaksOutOfStuckInFlightJobAndProcessesNewCommand() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 50_000L
        val client = ScriptedTransformClient { idx, text, _ ->
            if (idx == 1) {
                delay(60_000L) // Long hang
                AiResult.Success("stale")
            } else {
                AiResult.Success("Fresh #$idx: $text")
            }
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            aiTimeoutMs = 60_000L,
            watchdogTimeoutMs = 2_000L,
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(loadFullProductionRegistry())

        val port = FakeTextFieldPort()
        port.type("stuck text ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertTrue(coordinator.isReplacing)
        runCurrent()
        assertEquals(1, client.callCount.get())

        // Advance wall clock beyond watchdogTimeoutMs -> next event triggers WATCHDOG_RESET and runs!
        nowMs += 3_000L
        port.type("new text ?human ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()

        assertEquals("Fresh #2: new text", port.text)
        assertFalse(coordinator.isReplacing)
        assertTrue(client.resetReasons.any { it.startsWith("watchdog_") })
        assertTrue(ServiceDiagnostics.snapshot().any { it.contains("WATCHDOG_RESET") })
    }

    @Test
    fun localUndoRedoCutAndStaticSnippets_workInChainsWithCursorAtEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val client = ScriptedTransformClient { idx, text, _ ->
            AiResult.Success("AI$idx($text)")
        }
        val registry = CommandRegistry.Builder()
            .registerLocalTriggers("?undo", "?redo", "?cut")
            .register("?fix", AiCommand.FIX.instruction, isAi = true, isBuiltInAi = true)
            .register("?imp", AiCommand.IMP.instruction, isAi = true, isBuiltInAi = true)
            .register("?sig", "Best regards, Abir", isAi = false, fromDatabase = true)
            .build()

        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(registry)
        val port = FakeTextFieldPort()

        // Step 1: ?fix
        port.type("hello wrld ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("AI1(hello wrld)", port.text)

        // Step 2: ?imp
        nowMs += 500L
        port.type("${port.text} ?imp ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("AI2(AI1(hello wrld))", port.text)

        // Step 3: ?undo -> back to AI1
        nowMs += 500L
        port.type("${port.text} ?undo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("AI1(hello wrld)", port.text)
        assertEquals(port.text.length, port.selectionStart)

        // Step 4: ?undo -> back to original
        nowMs += 500L
        port.type("${port.text} ?undo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("hello wrld", port.text)

        // Step 5: ?redo -> forward to AI1
        nowMs += 500L
        port.type("${port.text} ?redo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("AI1(hello wrld)", port.text)

        // Step 6: ?redo -> forward to AI2
        nowMs += 500L
        port.type("${port.text} ?redo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("AI2(AI1(hello wrld))", port.text)

        // Step 7: ?cut -> copies to clipboard, clears field, and is undoable + redoable!
        nowMs += 500L
        port.type("${port.text} ?cut ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("", port.text)
        assertEquals(0, port.selectionStart)
        assertEquals("AI2(AI1(hello wrld))", port.clipboard)

        // Undo ?cut restores cut text!
        nowMs += 500L
        port.type("?undo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("AI2(AI1(hello wrld))", port.text)

        // Redo ?cut clears again!
        nowMs += 500L
        port.type("${port.text} ?redo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("", port.text)

        // Static snippet expands literally without calling AI
        nowMs += 500L
        val aiCallsBefore = client.callCount.get()
        port.type("Thanks, ?sig ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Thanks, Best regards, Abir", port.text)
        assertEquals(aiCallsBefore, client.callCount.get())
    }

    @Test
    fun preWriteGuardAndClipboardFallback_protectUserTextAndRestoreClipboard() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val port = FakeTextFieldPort().apply {
            clipboard = "existing user clip"
        }
        val client = ScriptedTransformClient { idx, _, _ ->
            if (idx == 1) {
                delay(100L)
                // User switched chat / cleared field mid-request
                port.type("brand new unrelated message")
                AiResult.Success("stale AI output")
            } else {
                AiResult.Success("Fallback output")
            }
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(loadFullProductionRegistry())

        // 1. Pre-write guard prevents clobbering user's new text
        port.type("old draft ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("brand new unrelated message", port.text)
        assertTrue(ServiceDiagnostics.snapshot().any { it.contains("SKIP_CHANGED") })

        // 2. Clipboard fallback when ACTION_SET_TEXT fails replaces cleanly & restores clipboard
        nowMs += 500L
        port.failDirectSetText = true
        port.type("fallback draft ?fix ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("Fallback output", port.text)
        assertEquals(1, port.fallbackPasteCalls)
        assertEquals("existing user clip", port.clipboard)
    }

    @Test
    fun everyCommandInJsonAsset_hasCleanPromptAndExecutesEndToEnd() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val registry = loadFullProductionRegistry()
        val jsonFile = listOf(
            File("src/main/assets/FixPop_commands.json"),
            File("app/src/main/assets/FixPop_commands.json")
        ).first { it.exists() }
        val rootJsonFile = listOf(
            File("../FixPop_commands.json"),
            File("FixPop_commands.json")
        ).firstOrNull { it.exists() }

        // Verify assets JSON and root JSON stay identical
        if (rootJsonFile != null) {
            assertEquals(
                "Root FixPop_commands.json and assets FixPop_commands.json must be identical",
                jsonFile.readText(),
                rootJsonFile.readText()
            )
        }

        val arr = JSONArray(jsonFile.readText())
        assertTrue("Expected at least 53 commands in JSON (including ?slang)", arr.length() >= 53)

        val client = ScriptedTransformClient { _, text, instruction ->
            assertFalse("Prompt must not start with stray quote: $instruction", instruction.startsWith("\""))
            assertFalse("Prompt must not end with stray quote: $instruction", instruction.endsWith("\""))
            assertFalse("Prompt must not end with double dot: $instruction", instruction.endsWith(".."))
            AiResult.Success("OK:$text")
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(registry)
        val port = FakeTextFieldPort()

        val testedTriggers = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val trigger = arr.getJSONObject(i).getString("trigger").trim()
            testedTriggers.add(trigger.lowercase())
            nowMs += 500L

            port.type("sample $i $trigger ")
            assertTrue("Trigger $trigger failed to dispatch", coordinator.onTextCandidates(listOf(port.text), port))
            advanceUntilIdle()
            assertEquals("OK:sample $i", port.text)
            assertFalse("isReplacing stuck after $trigger", coordinator.isReplacing)
        }

        assertTrue("?imp must be in JSON", "?imp" in testedTriggers)
        assertTrue("?slang must be in JSON", "?slang" in testedTriggers)
        assertTrue("?slgn must be in JSON", "?slgn" in testedTriggers)
        assertTrue("?human must be in JSON", "?human" in testedTriggers)
        assertTrue("?fix must be in JSON", "?fix" in testedTriggers)
        assertEquals(arr.length(), client.callCount.get())
    }

    @Test
    fun staleDuplicateEventsAfterLocalReplacements_areIgnoredAndNeverClobberField() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var nowMs = 1_000L
        val client = ScriptedTransformClient { _, _, _ ->
            AiResult.Success("Concise sentence.")
        }
        val coordinator = ReplacementCoordinator(
            scope = this,
            clientProvider = { client },
            clockMs = { nowMs },
            mainDispatcher = dispatcher
        )
        coordinator.updateRegistry(loadFullProductionRegistry())

        val port = FakeTextFieldPort()

        // 1. AI replacement: 40-char sentence -> "Concise sentence."
        port.type("this is a very long sentence with filler ?shorten ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        advanceUntilIdle()
        assertEquals("Concise sentence.", port.text)

        // 2. ?undo restores original 40-char sentence
        nowMs += 500L
        port.type("Concise sentence. ?undo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("this is a very long sentence with filler", port.text)

        // Stale queued SEL/content events carrying "Concise sentence. ?undo " arrive 25ms AND 1000ms later!
        nowMs += 25L
        assertFalse(
            "Stale ?undo within settle window must be ignored",
            coordinator.onTextCandidates(listOf(port.text, "Concise sentence. ?undo "), port)
        )
        assertEquals("this is a very long sentence with filler", port.text)

        nowMs += 1_000L
        assertFalse(
            "Stale ?undo after settle window must be rejected by live-field check",
            coordinator.onTextCandidates(listOf("Concise sentence. ?undo "), port)
        )
        assertEquals("this is a very long sentence with filler", port.text)

        // 3. ?redo restores "Concise sentence.", stale duplicate ?redo must not clobber
        nowMs += 500L
        port.type("this is a very long sentence with filler ?redo ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("Concise sentence.", port.text)

        nowMs += 25L
        assertFalse(
            "Stale ?redo within settle window must be ignored",
            coordinator.onTextCandidates(listOf("this is a very long sentence with filler ?redo "), port)
        )
        assertEquals("Concise sentence.", port.text)

        nowMs += 1_000L
        assertFalse(
            "Stale ?redo after settle window must be rejected by live-field check",
            coordinator.onTextCandidates(listOf("this is a very long sentence with filler ?redo "), port)
        )
        assertEquals("Concise sentence.", port.text)

        // 4. ?cut clears field and copies to clipboard; stale duplicate ?cut must not overwrite clipboard or history
        nowMs += 500L
        port.type("cut this exact text ?cut ")
        assertTrue(coordinator.onTextCandidates(listOf(port.text), port))
        assertEquals("", port.text)
        assertEquals("cut this exact text", port.clipboard)

        nowMs += 25L
        assertFalse(
            "Stale ?cut within settle window must be ignored",
            coordinator.onTextCandidates(listOf("cut this exact text ?cut "), port)
        )
        assertEquals("", port.text)
        assertEquals("cut this exact text", port.clipboard)

        nowMs += 1_000L
        assertFalse(
            "Stale ?cut after settle window must be rejected by live-field check",
            coordinator.onTextCandidates(listOf("cut this exact text ?cut "), port)
        )
        assertEquals("", port.text)
        assertEquals("cut this exact text", port.clipboard)
    }
}
