// app/src/main/java/com/abirhasanakib/rephraz/service/TriggerEngine.kt
package com.abirhasanakib.rephraz.service

import com.abirhasanakib.rephraz.data.network.AiCommand

/**
 * Pure-Kotlin trigger normalization, trailing-space & word-boundary matching,
 * static snippet expansion, immutable command registry, bounded undo/redo history,
 * and structured diagnostics used by [TextReplaceService].
 *
 * Kept free of Android framework dependencies so core text-replacement logic
 * can be verified directly with JVM unit tests.
 */
object TriggerEngine {

    const val DEFAULT_PREFIX = "?"

    private val DELIMITER_CHARS = charArrayOf(' ', '\n', '\t')
    private val DYNAMIC_TRANSLATE_LANG_REGEX = Regex("^[A-Za-z][A-Za-z0-9_-]{0,31}$")

    private fun normalizePrefix(activePrefix: String): String =
        activePrefix.trim().lowercase().ifEmpty { DEFAULT_PREFIX }

    /**
     * Strip invisible IME composing artifacts (zero-width spaces, BOM, joiners)
     * and normalize non-breaking spaces (\u00A0) into standard ASCII spaces
     * WITHOUT trimming trailing whitespace.
     */
    fun stripInvisibleChars(raw: CharSequence): String =
        raw.toString()
            .replace("\u200B", "")
            .replace("\uFEFF", "")
            .replace("\u200C", "")
            .replace("\u200D", "")
            .replace("\u00A0", " ")

    /**
     * Returns true iff [raw] ends with an explicit trigger delimiter whitespace
     * (' ', '\u00A0', '\n', or '\t') after stripping invisible IME artifacts.
     *
     * Requiring a trailing delimiter guarantees commands never fire mid-word
     * (preventing prefix collisions like ?red vs ?redo, ?hum vs ?human,
     * ?op vs ?opt, ?short vs ?shorten) and matches the UX of typing a command
     * followed by Space.
     */
    fun hasTrailingDelimiter(raw: CharSequence): Boolean {
        val cleaned = stripInvisibleChars(raw)
        if (cleaned.isEmpty()) return false
        return cleaned.last() in DELIMITER_CHARS
    }

    /**
     * Strip IME composing artifacts (zero-width spaces, non-breaking spaces)
     * and trailing whitespace.
     */
    fun normalizeInput(raw: CharSequence): String =
        stripInvisibleChars(raw).trimEnd()

    /**
     * Normalize text for undo/redo comparison (strips invisible IME artifacts and trims both ends).
     */
    fun normalizeForCompare(text: String): String =
        stripInvisibleChars(text).trim()

    /**
     * Strip a leading trigger prefix ([activePrefix] or any leading symbol prefix such as `?`, `!`, `/`, `~`, `::`)
     * from [rawTrigger] and return the bare lowercase trigger body (e.g. `"fix"`, `"undo"`, `"translate:es"`).
     */
    fun stripPrefix(rawTrigger: String, activePrefix: String = DEFAULT_PREFIX): String {
        val clean = rawTrigger.trim().lowercase()
        if (clean.isEmpty()) return ""
        val prefix = normalizePrefix(activePrefix)
        val withoutActive = if (clean.startsWith(prefix)) {
            clean.substring(prefix.length)
        } else {
            clean
        }
        return withoutActive.dropWhile { !it.isLetterOrDigit() }
    }

    /**
     * Return the canonical prefixed trigger form for registration under [activePrefix].
     * Bare words without a prefix are never returned, so ordinary words like
     * "seen", "left", "covered", or "prefix" never fire rewrites while typing.
     * Matches strictly [activePrefix] (Item 10).
     */
    fun prefixedForms(rawTrigger: String, activePrefix: String = DEFAULT_PREFIX): List<String> {
        val noPrefix = stripPrefix(rawTrigger, activePrefix)
        if (noPrefix.isEmpty()) return emptyList()
        val prefix = normalizePrefix(activePrefix)
        return listOf("$prefix$noPrefix")
    }

    /**
     * Sort distinct triggers by length descending so longer triggers (e.g. ?shorten)
     * always evaluate before shorter prefixes (e.g. ?short).
     */
    fun sortTriggers(triggers: Iterable<String>): List<String> =
        triggers.distinct().sortedByDescending { it.length }

    /**
     * Parsed specification for a local inline replace command: `<prefix>replace old>new`.
     */
    data class ReplaceSpec(
        val matchedTrigger: String,
        val oldText: String,
        val newText: String
    )

    /**
     * Match a dynamic `<activePrefix>translate:<lang>` trigger at the end of [cleanString]
     * regardless of whether the character immediately before `<activePrefix>` is whitespace,
     * a letter, a digit, or punctuation.
     *
     * Returns the canonical trigger string (e.g. `"?translate:es"`, `"!translate:fr"`) or null.
     */
    fun matchDynamicTranslationTrigger(
        cleanString: String,
        activePrefix: String = DEFAULT_PREFIX
    ): String? {
        if (cleanString.isEmpty()) return null
        val prefix = normalizePrefix(activePrefix)
        val lastSpaceIdx = cleanString.indexOfLast { it.isWhitespace() }
        val lastToken = if (lastSpaceIdx < 0) cleanString else cleanString.substring(lastSpaceIdx + 1)
        val lowerToken = lastToken.lowercase()
        val dynamicHeader = "${prefix}translate:"
        val headerIdx = lowerToken.lastIndexOf(dynamicHeader)
        if (headerIdx < 0) return null
        val langPart = lowerToken.substring(headerIdx + dynamicHeader.length)
        if (!DYNAMIC_TRANSLATE_LANG_REGEX.matches(langPart)) return null
        val bareTrigger = "translate:$langPart"
        return AiCommand.resolveDynamicTranslationCommand(bareTrigger, prefix)?.trigger
    }

    /**
     * Match a local `<activePrefix>replace old>new` command at the end of [cleanString].
     *
     * Requires a non-empty `old` segment before `>` and no newline inside the `old>new` payload.
     * `new` may be empty (deletes every occurrence of `old`).
     */
    fun matchDynamicReplaceTrigger(
        cleanString: String,
        activePrefix: String = DEFAULT_PREFIX
    ): ReplaceSpec? {
        if (cleanString.isEmpty()) return null
        val prefix = normalizePrefix(activePrefix)
        val marker = "${prefix}replace "
        val lower = cleanString.lowercase()
        val idx = lower.lastIndexOf(marker)
        if (idx < 0) return null
        val argPart = cleanString.substring(idx + marker.length)
        if (argPart.isEmpty() || '\n' in argPart || '\r' in argPart) return null
        val sepIdx = argPart.indexOf('>')
        if (sepIdx <= 0) return null
        val oldText = argPart.substring(0, sepIdx)
        val newText = argPart.substring(sepIdx + 1)
        if (oldText.isEmpty()) return null
        return ReplaceSpec(
            matchedTrigger = cleanString.substring(idx),
            oldText = oldText,
            newText = newText
        )
    }

    /**
     * Parse a previously matched `<activePrefix>replace old>new` trigger into its [ReplaceSpec].
     */
    fun parseReplaceTrigger(
        matchedTrigger: String,
        activePrefix: String = DEFAULT_PREFIX
    ): ReplaceSpec? = matchDynamicReplaceTrigger(matchedTrigger, activePrefix)

    /**
     * Find the longest registered trigger in [sortedTriggers], a dynamic
     * `<activePrefix>translate:<lang>` trigger, or a dynamic `<activePrefix>replace old>new`
     * trigger that matches the exact end of [cleanString] (case-insensitive), regardless of
     * whether the character before the trigger symbol is whitespace, a letter, a digit, or punctuation.
     *
     * Note: [cleanString] is already trimmed of trailing whitespace. For live typing events,
     * prefer [matchTriggerWithDelimiter] or [matchBestCandidate] which require an explicit
     * trailing whitespace activation boundary so mid-typing tokens like `?fixation` or
     * `?important` never misfire.
     */
    fun matchSuffixTrigger(
        cleanString: String,
        sortedTriggers: List<String>,
        activePrefix: String = DEFAULT_PREFIX
    ): String? {
        if (cleanString.isEmpty()) return null
        val staticMatch = sortedTriggers.firstOrNull { trigger ->
            cleanString.endsWith(trigger, ignoreCase = true)
        }
        val dynamicTranslate = matchDynamicTranslationTrigger(cleanString, activePrefix)
        val dynamicReplace = matchDynamicReplaceTrigger(cleanString, activePrefix)?.matchedTrigger
        var best: String? = staticMatch
        for (candidate in listOf(dynamicTranslate, dynamicReplace)) {
            if (candidate != null && (best == null || candidate.length > best.length)) {
                best = candidate
            }
        }
        return best
    }

    /**
     * Match a registered trigger ONLY when [raw] ends with an explicit trailing delimiter
     * (' ', '\u00A0', '\n', '\t') and the text immediately preceding trailing whitespace
     * ends with an exact registered trigger (or dynamic `<activePrefix>translate:<lang>` /
     * `<activePrefix>replace old>new`), with or without a separating space before the trigger symbol.
     *
     * @return Pair of (cleanStringWithoutTrailingWhitespace, matchedTrigger) or null.
     */
    fun matchTriggerWithDelimiter(
        raw: CharSequence,
        sortedTriggers: List<String>,
        activePrefix: String = DEFAULT_PREFIX
    ): Pair<String, String>? {
        if (!hasTrailingDelimiter(raw)) return null
        val clean = normalizeInput(raw)
        if (clean.isEmpty()) return null
        val matched = matchSuffixTrigger(clean, sortedTriggers, activePrefix) ?: return null
        return clean to matched
    }

    /**
     * Evaluate multiple raw text candidates (e.g. from event.text and focusedNode.text)
     * and return the first (cleanString, matchedTrigger) pair that matches a registered
     * trigger followed by an explicit trailing delimiter.
     */
    fun matchBestCandidate(
        rawCandidates: List<CharSequence?>,
        sortedTriggers: List<String>,
        activePrefix: String = DEFAULT_PREFIX
    ): Pair<String, String>? {
        for (raw in rawCandidates) {
            if (raw.isNullOrEmpty()) continue
            val matched = matchTriggerWithDelimiter(raw, sortedTriggers, activePrefix)
            if (matched != null) {
                return matched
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
     * before [matchedTrigger] and ensuring spaced (`Thanks, ?sig`) and no-space
     * (`Thanks,?sig`) invocations produce identical expanded output.
     *
     * @return Pair of (originalTextBeforeTrigger, expandedText)
     */
    fun expandStaticSnippet(
        cleanString: String,
        matchedTrigger: String,
        literalBody: String
    ): Pair<String, String> {
        val prefix = cleanString.substring(0, cleanString.length - matchedTrigger.length)
        val expanded = when {
            prefix.isEmpty() -> literalBody
            prefix.last().isWhitespace() -> prefix + literalBody
            else -> "$prefix $literalBody"
        }
        return prefix.trimEnd() to expanded
    }

    private fun matchesLocalCommand(trigger: String, commandName: String, activePrefix: String): Boolean {
        val clean = trigger.trim().lowercase()
        val prefix = normalizePrefix(activePrefix)
        return clean == "$prefix$commandName"
    }

    /**
     * Returns true if [trigger] is the local undo command (`<activePrefix>undo`).
     */
    fun isUndoTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "undo", activePrefix)

    /**
     * Returns true if [trigger] is the local redo command (`<activePrefix>redo`).
     */
    fun isRedoTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "redo", activePrefix)

    /**
     * Returns true if [trigger] is the local copy command (`<activePrefix>copy`).
     */
    fun isCopyTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "copy", activePrefix)

    /**
     * Returns true if [trigger] is the local cut command (`<activePrefix>cut`).
     */
    fun isCutTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "cut", activePrefix)

    /**
     * Returns true if [trigger] is the local paste command (`<activePrefix>paste`).
     */
    fun isPasteTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "paste", activePrefix)

    /**
     * Returns true if [trigger] is the local replace command (`<activePrefix>replace` or `<activePrefix>replace old>new`).
     */
    fun isReplaceTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        matchesLocalCommand(trigger, "replace", activePrefix) ||
            parseReplaceTrigger(trigger, activePrefix) != null

    /**
     * Returns true if [trigger] is handled locally without an AI API call under [activePrefix].
     */
    fun isLocalTrigger(trigger: String, activePrefix: String = DEFAULT_PREFIX): Boolean =
        isUndoTrigger(trigger, activePrefix) ||
            isRedoTrigger(trigger, activePrefix) ||
            isCopyTrigger(trigger, activePrefix) ||
            isCutTrigger(trigger, activePrefix) ||
            isPasteTrigger(trigger, activePrefix) ||
            isReplaceTrigger(trigger, activePrefix)

    /**
     * Strip stray wrapping quotes or double periods from AI prompts.
     */
    fun sanitizePrompt(rawPrompt: String): String {
        var cleaned = rawPrompt.trim()
        if (cleaned.startsWith("\"")) {
            cleaned = cleaned.substring(1)
        }
        if (cleaned.endsWith("\"")) {
            cleaned = cleaned.substring(0, cleaned.length - 1)
        }
        if (cleaned.endsWith("..")) {
            cleaned = cleaned.substring(0, cleaned.length - 1)
        }
        return cleaned.trim()
    }
}

/**
 * Immutable, thread-safe command registry snapshot.
 * Built completely off-path via [Builder] and swapped atomically via a single @Volatile reference
 * so readers never see a partially cleared or mutating map.
 */
class CommandRegistry private constructor(
    private val aiInstructions: Map<String, String>,
    private val staticSnippets: Map<String, String>,
    private val aliasToCanonical: Map<String, String>,
    val sortedTriggers: List<String>,
    val aiTriggerCount: Int,
    val staticTriggerCount: Int,
    val activePrefix: String = TriggerEngine.DEFAULT_PREFIX
) {
    companion object {
        const val DEFAULT_FALLBACK_INSTRUCTION =
            "Improve and rewrite the provided text clearly and concisely. Output ONLY the final text without quotes, markdown, or explanations."

        val EMPTY = CommandRegistry(
            aiInstructions = emptyMap(),
            staticSnippets = emptyMap(),
            aliasToCanonical = emptyMap(),
            sortedTriggers = emptyList(),
            aiTriggerCount = 0,
            staticTriggerCount = 0,
            activePrefix = TriggerEngine.DEFAULT_PREFIX
        )

        /**
         * Build the single-source-of-truth registry from Room DB [snippets] + local built-ins.
         * No hidden fallback layers: deleted commands are never resurrected, and diagnostics
         * counts reflect ONLY the visible Room commands and snippets.
         */
        fun fromDatabaseSnippets(
            snippets: List<com.abirhasanakib.rephraz.data.local.entity.SnippetEntity>,
            activePrefix: String = TriggerEngine.DEFAULT_PREFIX
        ): CommandRegistry {
            val builder = Builder(activePrefix)
            builder.registerLocalTriggers("copy", "cut", "paste", "undo", "redo")
            for (snippet in snippets) {
                builder.register(
                    rawTrigger = snippet.trigger,
                    bodyOrInstruction = snippet.body,
                    isAi = snippet.isAi,
                    fromDatabase = true,
                    rawAlias = snippet.alias
                )
            }
            return builder.build()
        }
    }

    fun matchBestCandidate(rawCandidates: List<CharSequence?>): Pair<String, String>? =
        TriggerEngine.matchBestCandidate(rawCandidates, sortedTriggers, activePrefix)

    /**
     * Resolve a matched trigger (including any visible short alias such as `?ans` or dynamic
     * `?replace old>new`) to its canonical primary trigger for History, usage counts, and pins.
     */
    fun canonicalTrigger(matchedTrigger: String): String {
        val clean = matchedTrigger.trim().lowercase()
        if (clean.isEmpty()) return matchedTrigger
        if (TriggerEngine.isReplaceTrigger(clean, activePrefix)) {
            return "${activePrefix}replace"
        }
        val noPrefix = TriggerEngine.stripPrefix(clean, activePrefix)
        val withActive = "$activePrefix$noPrefix"
        return aliasToCanonical[clean]
            ?: aliasToCanonical[withActive]
            ?: aliasToCanonical[noPrefix]
            ?: clean
    }

    fun getInstruction(trigger: String): String {
        val clean = trigger.trim().lowercase()
        val noPrefix = TriggerEngine.stripPrefix(clean, activePrefix)
        val withActive = "$activePrefix$noPrefix"
        aiInstructions[clean]?.let { return it }
        aiInstructions[withActive]?.let { return it }
        aiInstructions[noPrefix]?.let { return it }
        if (noPrefix.startsWith("translate:")) {
            AiCommand.resolveDynamicTranslationCommand(noPrefix, activePrefix)?.let { dynamicCmd ->
                return TriggerEngine.sanitizePrompt(dynamicCmd.instruction)
            }
        }
        return DEFAULT_FALLBACK_INSTRUCTION
    }

    fun getStaticSnippet(trigger: String): String? {
        val clean = trigger.trim().lowercase()
        val noPrefix = TriggerEngine.stripPrefix(clean, activePrefix)
        val withActive = "$activePrefix$noPrefix"
        return staticSnippets[clean]
            ?: staticSnippets[withActive]
            ?: staticSnippets[noPrefix]
    }

    fun containsTrigger(trigger: String): Boolean {
        val clean = trigger.trim().lowercase()
        if (sortedTriggers.any { it.equals(clean, ignoreCase = true) }) return true
        if (TriggerEngine.matchDynamicTranslationTrigger(clean, activePrefix) != null) return true
        return TriggerEngine.parseReplaceTrigger(clean, activePrefix) != null
    }

    class Builder(activePrefix: String = TriggerEngine.DEFAULT_PREFIX) {
        private val prefix: String = activePrefix.trim().lowercase().ifEmpty { TriggerEngine.DEFAULT_PREFIX }
        private val aiMap = LinkedHashMap<String, String>()
        private val staticMap = LinkedHashMap<String, String>()
        private val aliasMap = LinkedHashMap<String, String>()
        private val triggerSet = LinkedHashSet<String>()
        private val builtInAiNormalized = HashSet<String>()
        private val aiCanonicalTriggers = HashSet<String>()
        private val staticCanonicalTriggers = HashSet<String>()

        /**
         * Register a command or snippet into this builder under [prefix], along with an optional
         * visible short [rawAlias]. Aliases fire the exact same instruction/body and resolve back
         * to the canonical [rawTrigger] without inflating [aiTriggerCount] or [staticTriggerCount].
         */
        fun register(
            rawTrigger: String,
            bodyOrInstruction: String,
            isAi: Boolean = true,
            isBuiltInAi: Boolean = false,
            fromDatabase: Boolean = false,
            rawAlias: String? = null
        ): Builder {
            val clean = rawTrigger.trim()
            if (clean.isEmpty()) return this
            val noPrefix = TriggerEngine.stripPrefix(clean, prefix)
            if (noPrefix.isEmpty()) return this
            val withActive = "$prefix$noPrefix"

            if (isBuiltInAi && isAi) {
                builtInAiNormalized.add(noPrefix)
            }

            // Never allow a local built-in command to be overwritten as a static snippet or AI command
            if (TriggerEngine.isLocalTrigger(withActive, prefix)) {
                triggerSet.addAll(TriggerEngine.prefixedForms(clean, prefix))
                return this
            }

            // Guard against legacy corrupted DB rows where a built-in AI prompt was stored with is_ai = 0
            val effectiveIsAi = if (fromDatabase && !isAi && noPrefix in builtInAiNormalized) {
                ServiceDiagnostics.log("DB_GUARD", "Blocked static downgrade of built-in AI trigger $withActive")
                true
            } else {
                isAi
            }

            val value = if (effectiveIsAi) {
                TriggerEngine.sanitizePrompt(bodyOrInstruction)
            } else {
                bodyOrInstruction
            }

            val targetMap = if (effectiveIsAi) aiMap else staticMap
            val otherMap = if (effectiveIsAi) staticMap else aiMap

            targetMap[withActive] = value
            targetMap[noPrefix] = value

            otherMap.remove(withActive)
            otherMap.remove(noPrefix)

            if (effectiveIsAi) {
                aiCanonicalTriggers.add(withActive)
                staticCanonicalTriggers.remove(withActive)
            } else {
                staticCanonicalTriggers.add(withActive)
                aiCanonicalTriggers.remove(withActive)
            }

            triggerSet.addAll(TriggerEngine.prefixedForms(clean, prefix))

            val cleanAlias = rawAlias?.trim()?.takeIf { it.isNotEmpty() }
            if (cleanAlias != null) {
                val aliasNoPrefix = TriggerEngine.stripPrefix(cleanAlias, prefix)
                val aliasWithActive = "$prefix$aliasNoPrefix"
                if (aliasNoPrefix.isNotEmpty() &&
                    aliasNoPrefix != noPrefix &&
                    !TriggerEngine.isLocalTrigger(aliasWithActive, prefix)
                ) {
                    targetMap[aliasWithActive] = value
                    targetMap[aliasNoPrefix] = value
                    otherMap.remove(aliasWithActive)
                    otherMap.remove(aliasNoPrefix)
                    aliasMap[aliasWithActive] = withActive
                    aliasMap[aliasNoPrefix] = withActive
                    triggerSet.addAll(TriggerEngine.prefixedForms(cleanAlias, prefix))
                }
            }
            return this
        }

        fun registerLocalTriggers(vararg triggers: String): Builder {
            for (trigger in triggers) {
                triggerSet.addAll(TriggerEngine.prefixedForms(trigger, prefix))
            }
            return this
        }

        fun build(): CommandRegistry = CommandRegistry(
            aiInstructions = aiMap.toMap(),
            staticSnippets = staticMap.toMap(),
            aliasToCanonical = aliasMap.toMap(),
            sortedTriggers = TriggerEngine.sortTriggers(triggerSet),
            aiTriggerCount = aiCanonicalTriggers.size,
            staticTriggerCount = staticCanonicalTriggers.size,
            activePrefix = prefix
        )
    }
}

/**
 * Thread-safe bounded undo/redo stack of recent (original -> replaced) text transformations.
 * Supports multi-step undo (?undo) and redo (?redo) when the field matches the recorded state.
 * Recording any new transformation clears the redo stack.
 */
class UndoHistory(private val maxEntries: Int = 10) {

    private data class Entry(val original: String, val result: String)

    private val undoStack: java.util.ArrayDeque<Entry> = java.util.ArrayDeque()
    private val redoStack: java.util.ArrayDeque<Entry> = java.util.ArrayDeque()

    fun record(original: String, result: String) {
        synchronized(this) {
            undoStack.addLast(Entry(original = original, result = result))
            while (undoStack.size > maxEntries) {
                undoStack.removeFirst()
            }
            redoStack.clear()
        }
    }

    /**
     * Find and remove the most recent undo entry whose [Entry.result] matches [currentText]
     * (after IME normalization), move it to the redo stack, and return the original text.
     */
    fun popMatching(currentText: String): String? {
        val current = TriggerEngine.normalizeForCompare(currentText)
        return synchronized(this) {
            val iter = undoStack.descendingIterator()
            var found: Entry? = null
            while (iter.hasNext()) {
                val candidate = iter.next()
                if (TriggerEngine.normalizeForCompare(candidate.result) == current) {
                    found = candidate
                    iter.remove()
                    break
                }
            }
            if (found != null) {
                redoStack.addLast(found)
                while (redoStack.size > maxEntries) {
                    redoStack.removeFirst()
                }
            }
            found?.original
        }
    }

    /**
     * Find and remove the most recent redo entry whose [Entry.original] matches [currentText]
     * (after IME normalization), move it back onto the undo stack, and return the result text.
     */
    fun popRedoMatching(currentText: String): String? {
        val current = TriggerEngine.normalizeForCompare(currentText)
        return synchronized(this) {
            val iter = redoStack.descendingIterator()
            var found: Entry? = null
            while (iter.hasNext()) {
                val candidate = iter.next()
                if (TriggerEngine.normalizeForCompare(candidate.original) == current) {
                    found = candidate
                    iter.remove()
                    break
                }
            }
            if (found != null) {
                undoStack.addLast(found)
                while (undoStack.size > maxEntries) {
                    undoStack.removeFirst()
                }
            }
            found?.result
        }
    }

    fun undoDepth(): Int = synchronized(this) { undoStack.size }

    fun redoDepth(): Int = synchronized(this) { redoStack.size }

    fun clear() {
        synchronized(this) {
            undoStack.clear()
            redoStack.clear()
        }
    }
}

/**
 * Structured, thread-safe diagnostics buffer for one-screenshot on-device troubleshooting.
 *
 * Keeps high-signal milestone/error logs separate from noisy keystroke traces so
 * rapid typing never evicts API errors, timeouts, watchdog resets, or lifecycle transitions.
 * Kept in memory only; never persisted or transmitted.
 */
object ServiceDiagnostics {

    data class HealthSnapshot(
        val serviceState: String = "NOT_STARTED",
        val isReplacing: Boolean = false,
        val replacingSinceMs: Long = 0L,
        val aiCommandCount: Int = 0,
        val staticSnippetCount: Int = 0,
        val successCount: Int = 0,
        val errorCount: Int = 0,
        val timeoutCount: Int = 0,
        val watchdogResetCount: Int = 0,
        val netResetCount: Int = 0,
        val skipReplacingCount: Int = 0,
        val skipCooldownCount: Int = 0,
        val undoDepth: Int = 0,
        val redoDepth: Int = 0,
        val lastTrigger: String? = null,
        val lastPackage: String? = null,
        val lastDropReason: String? = null,
        val providerSummary: String = "GEMINI no key"
    ) {
        fun formatOneLine(nowMs: Long = System.currentTimeMillis()): String {
            val repStr = if (isReplacing && replacingSinceMs > 0L) {
                val ageMs = (nowMs - replacingSinceMs).coerceAtLeast(0L)
                "YES(${ageMs}ms)"
            } else {
                "no"
            }
            val dropStr = lastDropReason?.let { " | drop=$it" } ?: ""
            return "state=$serviceState | replacing=$repStr | cmds=$aiCommandCount AI/$staticSnippetCount static\n" +
                "ok=$successCount err=$errorCount timeout=$timeoutCount wd=$watchdogResetCount netRst=$netResetCount skipRep=$skipReplacingCount skipCd=$skipCooldownCount | undo=$undoDepth redo=$redoDepth | $providerSummary$dropStr"
        }
    }

    private const val MAX_MILESTONES = 120
    private const val MAX_TRACES = 12
    private val milestones: java.util.ArrayDeque<String> = java.util.ArrayDeque()
    private val traces: java.util.ArrayDeque<String> = java.util.ArrayDeque()
    private val timeFormat = java.text.SimpleDateFormat("HH:mm:ss.SSS", java.util.Locale.US)

    @Volatile
    private var health: HealthSnapshot = HealthSnapshot()

    /**
     * Increment the SKIP_REPLACING header counter and optionally append a milestone line
     * (at most once per command episode to eliminate diagnostics spam, P8).
     */
    fun recordSkipReplacing(detail: String, logMilestone: Boolean) {
        updateHealth {
            it.copy(
                skipReplacingCount = it.skipReplacingCount + 1,
                lastDropReason = "SKIP_REPLACING:$detail".take(48)
            )
        }
        if (logMilestone) {
            log("SKIP_REPLACING $detail")
        }
    }

    /**
     * Increment the SKIP_COOLDOWN header counter and optionally append a milestone line
     * (at most once per cooldown episode to eliminate diagnostics spam, P8).
     */
    fun recordSkipCooldown(detail: String, logMilestone: Boolean) {
        updateHealth {
            it.copy(
                skipCooldownCount = it.skipCooldownCount + 1,
                lastDropReason = "SKIP_COOLDOWN:$detail".take(48)
            )
        }
        if (logMilestone) {
            log("SKIP_COOLDOWN $detail")
        }
    }

    fun log(tag: String, detail: String) {
        val message = if (detail.isBlank()) tag else "$tag $detail"
        when (tag) {
            "NET_RESET" -> updateHealth { it.copy(netResetCount = it.netResetCount + 1) }
            "WATCHDOG_RESET" -> updateHealth { it.copy(watchdogResetCount = it.watchdogResetCount + 1) }
            "API_TIMEOUT" -> updateHealth {
                it.copy(timeoutCount = it.timeoutCount + 1, errorCount = it.errorCount + 1)
            }
            "API_OK" -> updateHealth { it.copy(successCount = it.successCount + 1, lastDropReason = null) }
            "API_ERR", "EXEC_ERR" -> updateHealth { it.copy(errorCount = it.errorCount + 1) }
            "CONNECTED", "UNBOUND", "INTERRUPTED", "DESTROYED", "OS_KILLED_DETECTED" ->
                updateHealth { it.copy(serviceState = tag) }
            "SKIP_COOLDOWN" -> updateHealth {
                it.copy(
                    skipCooldownCount = it.skipCooldownCount + 1,
                    lastDropReason = "$tag:$detail".take(48)
                )
            }
            "SKIP_REPLACING" -> updateHealth {
                it.copy(
                    skipReplacingCount = it.skipReplacingCount + 1,
                    lastDropReason = "$tag:$detail".take(48)
                )
            }
            "SKIP_BLACKLIST", "SKIP_EMPTY", "SKIP_CHANGED" ->
                updateHealth { it.copy(lastDropReason = "$tag:$detail".take(48)) }
        }
        log(message)
    }

    fun log(message: String) {
        val timestamp = formatNow()
        synchronized(milestones) {
            milestones.addLast("[$timestamp] $message")
            while (milestones.size > MAX_MILESTONES) {
                milestones.removeFirst()
            }
        }
    }

    /**
     * Record a high-frequency input trace (TXT/SEL) in a dedicated rolling buffer so it
     * never evicts milestone/error entries from [snapshot].
     */
    fun logTrace(message: String) {
        val timestamp = formatNow()
        synchronized(traces) {
            traces.addLast("[$timestamp] $message")
            while (traces.size > MAX_TRACES) {
                traces.removeFirst()
            }
        }
    }

    fun updateHealth(transform: (HealthSnapshot) -> HealthSnapshot) {
        synchronized(this) {
            health = transform(health)
        }
    }

    fun healthSnapshot(): HealthSnapshot = health

    /**
     * Return milestone & error entries newest-first.
     */
    fun snapshot(): List<String> = synchronized(milestones) {
        milestones.toList().asReversed()
    }

    /**
     * Return recent keystroke traces newest-first.
     */
    fun traceSnapshot(): List<String> = synchronized(traces) {
        traces.toList().asReversed()
    }

    /**
     * Full single-copy diagnostic report combining health header, milestones, and recent traces.
     */
    fun exportReport(): String {
        val header = healthSnapshot().formatOneLine()
        val milestoneLines = snapshot()
        val traceLines = traceSnapshot()
        return buildString {
            appendLine("=== Rephraz Live Diagnostics ===")
            appendLine(header)
            appendLine("--- Milestones (${milestoneLines.size}) ---")
            if (milestoneLines.isEmpty()) {
                appendLine("(none)")
            } else {
                milestoneLines.forEach { appendLine(it) }
            }
            if (traceLines.isNotEmpty()) {
                appendLine("--- Recent Input Traces (${traceLines.size}) ---")
                traceLines.forEach { appendLine(it) }
            }
        }.trimEnd()
    }

    fun clear() {
        synchronized(milestones) { milestones.clear() }
        synchronized(traces) { traces.clear() }
        synchronized(this) {
            health = health.copy(
                successCount = 0,
                errorCount = 0,
                timeoutCount = 0,
                watchdogResetCount = 0,
                netResetCount = 0,
                skipReplacingCount = 0,
                skipCooldownCount = 0,
                lastDropReason = null
            )
        }
    }

    fun resetAll() {
        synchronized(milestones) { milestones.clear() }
        synchronized(traces) { traces.clear() }
        synchronized(this) { health = HealthSnapshot() }
    }

    private fun formatNow(): String = synchronized(timeFormat) {
        timeFormat.format(java.util.Date())
    }
}
