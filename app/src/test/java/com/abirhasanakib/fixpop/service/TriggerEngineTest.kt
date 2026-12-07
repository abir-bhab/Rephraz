// app/src/test/java/com/abirhasanakib/fixpop/service/TriggerEngineTest.kt
package com.abirhasanakib.fixpop.service

import com.abirhasanakib.fixpop.data.network.AiCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TriggerEngineTest {

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
    }

    @Test
    fun normalizeInput_stripsZeroWidthAndNonBreakingSpacesAndTrailingWhitespace() {
        val raw = "Hello\u200B world\u00A0?fix\u200B   \t"
        assertEquals("Hello world ?fix", TriggerEngine.normalizeInput(raw))
    }

    @Test
    fun hasTrailingDelimiter_handlesSpaceNbspNewlineTabAndInvisibleChars() {
        assertFalse(TriggerEngine.hasTrailingDelimiter("hello ?fix"))
        assertFalse(TriggerEngine.hasTrailingDelimiter("hello ?fix\u200B"))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix "))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix\u00A0"))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix\u200B "))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix \u200B"))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix\n"))
        assertTrue(TriggerEngine.hasTrailingDelimiter("hello ?fix\t"))
    }

    @Test
    fun prefixedForms_neverRegistersBareWords() {
        assertEquals(listOf("?fix"), TriggerEngine.prefixedForms("?fix"))
        assertEquals(listOf("?fix"), TriggerEngine.prefixedForms("fix"))
        assertEquals(listOf("?sig", "/sig"), TriggerEngine.prefixedForms("/sig"))
        assertTrue(TriggerEngine.prefixedForms("   ").isEmpty())
        assertTrue(TriggerEngine.prefixedForms("?").isEmpty())
    }

    @Test
    fun matchTriggerWithDelimiter_requiresTrailingSpaceAndEliminatesPrefixCollisions() {
        val triggers = TriggerEngine.sortTriggers(
            listOf(
                "?short", "?shorten",
                "?hum", "?human",
                "?op", "?opt",
                "?red", "?redo",
                "?fix", "?imp", "?cut", "?undo", "?slang", "?slgn"
            )
        )

        // Never fires before Space is pressed — prevents prefix collisions mid-typing!
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?red", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?hum", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?op", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?short", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?fix", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("hello ?imp", triggers))

        // Fires accurately once Space / NBSP / newline is pressed
        assertEquals("hello ?redo" to "?redo", TriggerEngine.matchTriggerWithDelimiter("hello ?redo ", triggers))
        assertEquals("hello ?red" to "?red", TriggerEngine.matchTriggerWithDelimiter("hello ?red ", triggers))
        assertEquals("hello ?human" to "?human", TriggerEngine.matchTriggerWithDelimiter("hello ?human ", triggers))
        assertEquals("hello ?hum" to "?hum", TriggerEngine.matchTriggerWithDelimiter("hello ?hum ", triggers))
        assertEquals("hello ?opt" to "?opt", TriggerEngine.matchTriggerWithDelimiter("hello ?opt ", triggers))
        assertEquals("hello ?op" to "?op", TriggerEngine.matchTriggerWithDelimiter("hello ?op ", triggers))
        assertEquals("hello ?shorten" to "?shorten", TriggerEngine.matchTriggerWithDelimiter("hello ?shorten ", triggers))
        assertEquals("hello ?short" to "?short", TriggerEngine.matchTriggerWithDelimiter("hello ?short ", triggers))
        assertEquals("hello ?imp" to "?imp", TriggerEngine.matchTriggerWithDelimiter("hello ?imp ", triggers))
        assertEquals("hello ?cut" to "?cut", TriggerEngine.matchTriggerWithDelimiter("hello ?cut\u00A0", triggers))
        assertEquals("hello ?SLANG" to "?slang", TriggerEngine.matchTriggerWithDelimiter("hello ?SLANG\u200B ", triggers))
    }

    @Test
    fun matchSuffixTrigger_enforcesWordBoundaryAndIgnoresOrdinaryWordsAndUrls() {
        val rawTriggers = listOf("?en", "?ft", "?red", "?fix", "?ans", "?bn")
        val triggers = TriggerEngine.sortTriggers(rawTriggers.flatMap { TriggerEngine.prefixedForms(it) })

        assertNull(TriggerEngine.matchSuffixTrigger("I have seen", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Turn left", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Everything is covered", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Add a prefix", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Check the plans", triggers))
        // Word boundary prevents firing on URLs or glued tokens
        assertNull(TriggerEngine.matchSuffixTrigger("https://example.com?en", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("https://example.com?en ", triggers))
        assertNull(TriggerEngine.matchTriggerWithDelimiter("foo?fix ", triggers))

        // Standalone trigger at start-of-string IS allowed (e.g., "?undo ", "?sig ")
        assertEquals("?fix", TriggerEngine.matchSuffixTrigger("?fix", triggers))
        assertEquals("?fix" to "?fix", TriggerEngine.matchTriggerWithDelimiter("?fix ", triggers))
    }

    @Test
    fun extractPayload_stripsMatchedTriggerCaseInsensitively() {
        assertEquals("hello world", TriggerEngine.extractPayload("hello world ?FIX", "?fix"))
        assertEquals("", TriggerEngine.extractPayload("?fix", "?fix"))
    }

    @Test
    fun expandStaticSnippet_preservesPrefixAndSupportsStandaloneTrigger() {
        val (orig1, exp1) = TriggerEngine.expandStaticSnippet(
            cleanString = "Thanks, ?sig",
            matchedTrigger = "?sig",
            literalBody = "Best regards,\nAbir"
        )
        assertEquals("Thanks,", orig1)
        assertEquals("Thanks, Best regards,\nAbir", exp1)

        val (orig2, exp2) = TriggerEngine.expandStaticSnippet(
            cleanString = "/email",
            matchedTrigger = "/email",
            literalBody = "abir@example.com"
        )
        assertEquals("", orig2)
        assertEquals("abir@example.com", exp2)
    }

    @Test
    fun localTriggers_recognizeUndoRedoCutWithPrefixesAndCase() {
        assertTrue(TriggerEngine.isUndoTrigger("?undo"))
        assertTrue(TriggerEngine.isUndoTrigger("?UNDO"))
        assertTrue(TriggerEngine.isUndoTrigger("/undo"))
        assertTrue(TriggerEngine.isRedoTrigger("?redo"))
        assertTrue(TriggerEngine.isRedoTrigger("/REDO"))
        assertTrue(TriggerEngine.isCutTrigger("?cut"))
        assertTrue(TriggerEngine.isCutTrigger("/Cut"))
        assertTrue(TriggerEngine.isLocalTrigger("?undo"))
        assertTrue(TriggerEngine.isLocalTrigger("?redo"))
        assertTrue(TriggerEngine.isLocalTrigger("?cut"))
        assertFalse(TriggerEngine.isLocalTrigger("?fix"))
    }

    @Test
    fun undoHistory_supportsChainedUndoAndRedoAndClearsRedoOnNewEdit() {
        val history = UndoHistory(maxEntries = 4)
        history.record(original = "raw text", result = "fixed text")
        history.record(original = "fixed text", result = "formal text")

        assertEquals(2, history.undoDepth())
        assertEquals(0, history.redoDepth())

        // Unrelated text does not consume history
        assertNull(history.popMatching("something else"))
        assertNull(history.popRedoMatching("something else"))

        // Undo #1: formal -> fixed (with Gboard invisible chars)
        assertEquals("fixed text", history.popMatching("formal\u200B text\u00A0"))
        assertEquals(1, history.undoDepth())
        assertEquals(1, history.redoDepth())

        // Undo #2: fixed -> raw
        assertEquals("raw text", history.popMatching("fixed text"))
        assertEquals(0, history.undoDepth())
        assertEquals(2, history.redoDepth())

        // Redo #1: raw -> fixed
        assertEquals("fixed text", history.popRedoMatching("raw text"))
        assertEquals(1, history.undoDepth())
        assertEquals(1, history.redoDepth())

        // Redo #2: fixed -> formal
        assertEquals("formal text", history.popRedoMatching("fixed text"))
        assertEquals(2, history.undoDepth())
        assertEquals(0, history.redoDepth())

        // Undo once, then new transformation clears redo stack
        assertEquals("fixed text", history.popMatching("formal text"))
        assertEquals(1, history.redoDepth())
        history.record(original = "fixed text", result = "casual text")
        assertEquals(0, history.redoDepth())
        assertNull(history.popRedoMatching("fixed text"))
    }

    @Test
    fun undoHistory_evictsOldestBeyondCapacity() {
        val history = UndoHistory(maxEntries = 2)
        history.record("orig1", "res1")
        history.record("orig2", "res2")
        history.record("orig3", "res3")

        assertNull(history.popMatching("res1"))
        assertEquals("orig3", history.popMatching("res3"))
        assertEquals("orig2", history.popMatching("res2"))
    }

    @Test
    fun commandRegistry_protectsBuiltInAiCommandsAgainstCorruptedStaticDbDowngrade() {
        val registry = CommandRegistry.Builder()
            .register("?imp", "Improve this text.", isAi = true, isBuiltInAi = true)
            .register("?fix", "\"Fix grammar.\"", isAi = true, isBuiltInAi = true)
            // Simulate corrupted legacy Room DB row where is_ai = 0
            .register("?imp", "Improve this text.", isAi = false, fromDatabase = true)
            // Legitimate user static snippet
            .register("?sig", "Best regards, Abir", isAi = false, fromDatabase = true)
            .build()

        // ?imp MUST remain AI (never static!) so its prompt is never pasted into the field
        assertNull(registry.getStaticSnippet("?imp"))
        assertEquals("Improve this text.", registry.getInstruction("?imp"))
        // Stray quotes sanitized
        assertEquals("Fix grammar.", registry.getInstruction("?fix"))
        // Legitimate static snippet works
        assertEquals("Best regards, Abir", registry.getStaticSnippet("?sig"))
    }

    @Test
    fun aiCommand_fromTriggerResolvesStandardAndSlangCommands() {
        assertEquals(AiCommand.FIX, AiCommand.fromTrigger("?fix"))
        assertEquals(AiCommand.IMP, AiCommand.fromTrigger("?imp"))
        assertEquals(AiCommand.FORMAL, AiCommand.fromTrigger("?formal"))
        assertEquals(AiCommand.SLGN, AiCommand.fromTrigger("?slgn"))
        assertEquals(AiCommand.SLANG, AiCommand.fromTrigger("?slang"))
        assertNull(AiCommand.fromTrigger("?nonexistent_trigger_xyz"))
    }

    @Test
    fun matchBestCandidate_fallsBackToSecondCandidateWhenFirstIsHintOrNoDelimiter() {
        val triggers = TriggerEngine.sortTriggers(listOf("?fix", "?imp"))
        val result = TriggerEngine.matchBestCandidate(
            rawCandidates = listOf("Message", "hello wrld ?fix \u200B"),
            sortedTriggers = triggers
        )
        assertEquals("hello wrld ?fix" to "?fix", result)
    }

    @Test
    fun serviceDiagnostics_retainsMilestonesSeparatelyFromKeystrokeTracesAndFormatsTimestamps() {
        ServiceDiagnostics.resetAll()
        val longError = "API_ERR ?fix 15012ms (code=0): Network error (SocketTimeoutException)"
        ServiceDiagnostics.log("CONNECTED", "SDK=34")
        ServiceDiagnostics.log(longError)

        // Flood 50 noisy keystroke traces — milestones must NOT be evicted!
        repeat(50) { i ->
            ServiceDiagnostics.logTrace("TXT pkg=com.whatsapp len=$i tail=\"typing $i\"")
        }

        val milestones = ServiceDiagnostics.snapshot()
        assertEquals(2, milestones.size)
        assertTrue(milestones[0].endsWith(longError))
        assertTrue(milestones[1].contains("CONNECTED SDK=34"))
        // Millisecond timestamp format [HH:mm:ss.SSS]
        assertTrue(milestones[0].matches(Regex("^\\[\\d{2}:\\d{2}:\\d{2}\\.\\d{3}] .*")))

        val traces = ServiceDiagnostics.traceSnapshot()
        assertEquals(12, traces.size)

        val report = ServiceDiagnostics.exportReport()
        assertNotNull(report)
        assertTrue(report.contains("=== FixPop Live Diagnostics ==="))
        assertTrue(report.contains(longError))

        ServiceDiagnostics.clear()
        assertTrue(ServiceDiagnostics.snapshot().isEmpty())
        assertTrue(ServiceDiagnostics.traceSnapshot().isEmpty())
    }
}
