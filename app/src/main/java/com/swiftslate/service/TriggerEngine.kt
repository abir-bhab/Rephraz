// app/src/main/java/com/swiftslate/service/TriggerEngine.kt
package com.swiftslate.service

/**
 * Pure-Kotlin trigger normalization, suffix matching, static snippet expansion,
 * and bounded undo history used by [TextReplaceService].
 *
 * Kept free of Android framework dependencies so core text-replacement logic
 * can be verified directly with JVM unit tests.
 */
object TriggerEngine {

    /**
     * Strip IME composing artifacts (zero-width spaces, non-breaking spaces)
     * and trailing whitespace prior to suffix trigger matching.
     */
    fun normalizeInput(raw: CharSequence): String =
        raw.toString()
            .replace("\u200B", "")
            .replace("\u00A0", " ")
            .trimEnd()

    /**
     * Normalize text for undo comparison (strips invisible IME artifacts and trims both ends).
     */
    fun normalizeForCompare(text: String): String =
        text.replace("\u200B", "")
            .replace("\u00A0", " ")
            .trim()

    /**
     * Return the canonical prefixed trigger forms for registration.
     * Bare words without a prefix are never returned, so ordinary words like
     * "seen", "left", "covered", or "prefix" never fire rewrites while typing.
     */
    fun prefixedForms(rawTrigger: String): List<String> {
        val clean = rawTrigger.trim().lowercase()
        if (clean.isEmpty()) return emptyList()
        val noPrefix = clean.trimStart('?', '/')
        if (noPrefix.isEmpty()) return emptyList()
        val withQuestion = "?$noPrefix"
        return if (clean != noPrefix && clean != withQuestion) {
            listOf(withQuestion, clean)
        } else {
            listOf(withQuestion)
        }
    }

    /**
     * Sort distinct triggers by length descending so longer triggers (e.g. ?shorten)
     * always match before shorter prefixes (e.g. ?short).
     */
    fun sortTriggers(triggers: Iterable<String>): List<String> =
        triggers.distinct().sortedByDescending { it.length }

    /**
     * Find the first trigger in [sortedTriggers] that matches the end of [cleanString]
     * (case-insensitive).
     */
    fun matchSuffixTrigger(cleanString: String, sortedTriggers: List<String>): String? {
        if (cleanString.isEmpty()) return null
        return sortedTriggers.firstOrNull { trigger ->
            cleanString.endsWith(trigger, ignoreCase = true)
        }
    }

    /**
     * Evaluate multiple normalized text candidates (e.g. from event.text and focusedNode.text)
     * and return the first (cleanString, matchedTrigger) pair that matches a registered trigger.
     */
    fun matchBestCandidate(
        rawCandidates: List<CharSequence?>,
        sortedTriggers: List<String>
    ): Pair<String, String>? {
        for (raw in rawCandidates) {
            if (raw.isNullOrEmpty()) continue
            val clean = normalizeInput(raw)
            if (clean.isEmpty()) continue
            val matched = matchSuffixTrigger(clean, sortedTriggers)
            if (matched != null) {
                return clean to matched
            }
        }
        return null
    }

    /**
     * Strip [matchedTrigger] from the end of [cleanString] and trim the remaining payload.
     */
    fun extractPayload(cleanString: String, matchedTrigger: String): String =
        if (cleanString.endsWith(matchedTrigger, ignoreCase = true)) {
            cleanString.substring(0, cleanString.length - matchedTrigger.length).trim()
        } else {
            cleanString.removeSuffix(matchedTrigger).trim()
        }

    /**
     * Expand a non-AI static snippet literally in-place, preserving any text typed
     * before [matchedTrigger].
     *
     * @return Pair of (originalTextBeforeTrigger, expandedText)
     */
    fun expandStaticSnippet(
        cleanString: String,
        matchedTrigger: String,
        literalBody: String
    ): Pair<String, String> {
        val prefix = cleanString.substring(0, cleanString.length - matchedTrigger.length)
        return prefix.trimEnd() to (prefix + literalBody)
    }

    /**
     * Returns true if [trigger] is the local undo command (?undo / /undo).
     */
    fun isUndoTrigger(trigger: String): Boolean =
        trigger.trim().trimStart('?', '/').equals("undo", ignoreCase = true)
}

/**
 * Thread-safe bounded stack of recent (original -> replaced) text transformations.
 * Supports multi-step undo when the field still matches the recorded result.
 */
class UndoHistory(private val maxEntries: Int = 10) {

    private data class Entry(val original: String, val result: String)

    private val stack: java.util.ArrayDeque<Entry> = java.util.ArrayDeque()

    fun record(original: String, result: String) {
        synchronized(stack) {
            stack.addLast(Entry(original = original, result = result))
            while (stack.size > maxEntries) {
                stack.removeFirst()
            }
        }
    }

    /**
     * Find and remove the most recent entry whose [Entry.result] matches [currentText]
     * (after IME normalization), returning the original text to restore, or null if none.
     */
    fun popMatching(currentText: String): String? {
        val current = TriggerEngine.normalizeForCompare(currentText)
        return synchronized(stack) {
            val iter = stack.descendingIterator()
            var found: Entry? = null
            while (iter.hasNext()) {
                val candidate = iter.next()
                if (TriggerEngine.normalizeForCompare(candidate.result) == current) {
                    found = candidate
                    iter.remove()
                    break
                }
            }
            found?.original
        }
    }
}

/**
 * Lightweight, thread-safe ring buffer of recent accessibility/trigger events
 * for on-device debugging (especially when OEM ROMs suppress background Toasts).
 * Kept in memory only; never persisted or transmitted.
 */
object ServiceDiagnostics {
    private const val MAX_ENTRIES = 40
    private val entries: java.util.ArrayDeque<String> = java.util.ArrayDeque()
    private val timeFormat = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)

    fun log(message: String) {
        val timestamp = synchronized(timeFormat) {
            timeFormat.format(java.util.Date())
        }
        synchronized(entries) {
            entries.addLast("[$timestamp] $message")
            while (entries.size > MAX_ENTRIES) {
                entries.removeFirst()
            }
        }
    }

    fun snapshot(): List<String> = synchronized(entries) {
        entries.toList().asReversed()
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
        }
    }
}
