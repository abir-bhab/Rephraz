// app/src/test/java/com/swiftslate/service/TriggerEngineTest.kt
package com.swiftslate.service

import com.swiftslate.data.network.AiCommand
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerEngineTest {

    @Test
    fun normalizeInput_stripsZeroWidthAndNonBreakingSpacesAndTrailingWhitespace() {
        val raw = "Hello\u200B world\u00A0?fix\u200B   \t"
        assertEquals("Hello world ?fix", TriggerEngine.normalizeInput(raw))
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
    fun matchSuffixTrigger_matchesLongestFirstAndCaseInsensitively() {
        val triggers = TriggerEngine.sortTriggers(
            listOf("?short", "?shorten", "?hum", "?human", "?fix", "?en", "?ft", "?red")
        )

        assertEquals("?shorten", TriggerEngine.matchSuffixTrigger("make this shorter ?shorten", triggers))
        assertEquals("?short", TriggerEngine.matchSuffixTrigger("make this shorter ?short", triggers))
        assertEquals("?human", TriggerEngine.matchSuffixTrigger("hello ?HUMAN", triggers))
        assertEquals("?fix", TriggerEngine.matchSuffixTrigger("bad grammer ?Fix", triggers))
    }

    @Test
    fun matchSuffixTrigger_doesNotFireOnOrdinaryWords() {
        val rawTriggers = listOf("?en", "?ft", "?red", "?fix", "?ans", "?bn")
        val triggers = TriggerEngine.sortTriggers(rawTriggers.flatMap { TriggerEngine.prefixedForms(it) })

        assertNull(TriggerEngine.matchSuffixTrigger("I have seen", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Turn left", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Everything is covered", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Add a prefix", triggers))
        assertNull(TriggerEngine.matchSuffixTrigger("Check the plans", triggers))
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
    fun isUndoTrigger_handlesPrefixesAndCase() {
        assertTrue(TriggerEngine.isUndoTrigger("?undo"))
        assertTrue(TriggerEngine.isUndoTrigger("?UNDO"))
        assertTrue(TriggerEngine.isUndoTrigger("/undo"))
        assertFalse(TriggerEngine.isUndoTrigger("?fix"))
    }

    @Test
    fun undoHistory_restoresChainedRewritesAndIgnoresUnrelatedText() {
        val history = UndoHistory(maxEntries = 3)
        history.record(original = "raw text", result = "fixed text")
        history.record(original = "fixed text", result = "formal text")

        // Unrelated text does not match or consume history
        assertNull(history.popMatching("something else"))

        // First undo restores "fixed text" (even with Gboard invisible chars)
        assertEquals("fixed text", history.popMatching("formal\u200B text\u00A0"))

        // Second undo restores "raw text"
        assertEquals("raw text", history.popMatching("fixed text"))

        // Stack is now empty
        assertNull(history.popMatching("raw text"))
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
    fun aiCommand_fromTriggerResolvesStandardCommands() {
        assertEquals(AiCommand.FIX, AiCommand.fromTrigger("?fix"))
        assertEquals(AiCommand.FORMAL, AiCommand.fromTrigger("?formal"))
        assertNull(AiCommand.fromTrigger("?nonexistent_trigger_xyz"))
    }

    @Test
    fun matchBestCandidate_fallsBackToSecondCandidateWhenFirstIsStaleOrHint() {
        val triggers = TriggerEngine.sortTriggers(listOf("?fix", "?imp"))
        val result = TriggerEngine.matchBestCandidate(
            rawCandidates = listOf("Message", "hello wrld ?fix \u200B"),
            sortedTriggers = triggers
        )
        assertEquals("hello wrld ?fix" to "?fix", result)
    }

    @Test
    fun serviceDiagnostics_recordsFullUntruncatedMessagesNewestFirst() {
        ServiceDiagnostics.clear()
        val longError = "API_ERR ?fix 30012ms (code=0): Network error (SocketTimeoutException): Read timed out waiting for generativelanguage.googleapis.com"
        ServiceDiagnostics.log("FIRST")
        ServiceDiagnostics.log(longError)

        val snap = ServiceDiagnostics.snapshot()
        assertEquals(2, snap.size)
        assertTrue(snap[0].endsWith(longError))
        assertTrue(snap[1].endsWith("FIRST"))

        ServiceDiagnostics.clear()
        assertTrue(ServiceDiagnostics.snapshot().isEmpty())
    }
}
