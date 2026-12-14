// app/src/main/java/com/abirhasanakib/rephraz/service/ReplacementCoordinator.kt
package com.abirhasanakib.rephraz.service

import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.TextTransformClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.engine.UserMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.time.ZoneId

/**
 * Abstraction over an editable Android text field (AccessibilityNodeInfo in production,
 * fake EditText in JVM unit tests).
 */
interface TextFieldPort {
    val packageName: String

    /**
     * Re-fetch/refresh the currently focused field text.
     * Returns null if focus moved away, the node is no longer valid, or the package changed.
     */
    fun readCurrentTextIfSameTarget(): CharSequence?

    /**
     * Atomically replace the field's text and place the cursor at the end (`newText.length`).
     * Returns true iff `ACTION_SET_TEXT` succeeded.
     */
    fun setTextAndMoveCursorToEnd(newText: String): Boolean

    /**
     * Fallback replacement when `ACTION_SET_TEXT` returns false:
     * select all text, place [newText] on clipboard, perform `ACTION_PASTE`,
     * move cursor to end, and restore the user's previous clipboard content.
     */
    fun replaceViaClipboardFallback(newText: String): Boolean

    /**
     * Copy [text] to the system clipboard (used by `?copy`, `?cut`, and failed-write fallback).
     */
    fun copyToClipboard(label: String, text: String): Boolean

    /**
     * Read plain text from the system clipboard (used by `?paste`).
     * Defaults to null so existing test ports require no changes.
     */
    fun readFromClipboard(): String? = null

    /**
     * Show a brief status toast to the user.
     */
    fun showToast(message: String, longDuration: Boolean = false)

    /**
     * Show an inline command error card over the active app (Screen 28).
     * Defaults to [showToast] so existing test ports require no changes.
     */
    fun showError(message: String) {
        showToast(message, longDuration = true)
    }

    /**
     * Surface a computed replacement result visibly to the user when writing directly into the
     * target field failed even after retry (Item 4), so results are never silently dropped.
     */
    fun surfaceFailedWriteResult(resultText: String, copiedToClipboard: Boolean) {
        showToast(UserMessages.WRITE_FAILED, longDuration = true)
    }

    /**
     * Called immediately when an async AI replacement trigger is accepted so platform
     * implementations can display a non-blocking progress indicator beside the field (Item 1).
     */
    fun onAiReplacementStarted() {}

    /**
     * Called as soon as an async AI replacement writes its result, fails, or is cancelled
     * so platform implementations can dismiss any progress indicator immediately (Item 1).
     */
    fun onAiReplacementFinished() {}

    /**
     * Called once a dispatched local or async operation completes (success, error, or cancellation)
     * so platform implementations can release any held resources (e.g. AccessibilityNodeInfo).
     */
    fun onComplete() {}
}

/**
 * Pure-Kotlin state machine governing trigger detection, single-flight locking with
 * watchdog recovery, bounded AI timeouts, client reset on failure, pre-write validation,
 * clipboard fallback, write retry + result surfacing, and local copy/cut/paste/replace/undo/redo/static execution.
 */
class ReplacementCoordinator(
    private val scope: CoroutineScope,
    private val clientProvider: () -> TextTransformClient?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val aiTimeoutMs: Long = DEFAULT_AI_TIMEOUT_MS,
    private val watchdogTimeoutMs: Long = DEFAULT_WATCHDOG_MS,
    private val failureCooldownMs: Long = DEFAULT_FAILURE_COOLDOWN_MS,
    private val postSettleDelayMs: Long = DEFAULT_POST_SETTLE_MS,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val zoneIdProvider: () -> ZoneId = { ZoneId.systemDefault() },
    private val onReplacementSuccess: ((
        trigger: String,
        packageName: String,
        original: String,
        result: String,
        modelUsed: String?,
        providerUsed: KeyManager.Provider?
    ) -> Unit)? = null,
    private val writeRetryDelayMs: Long = DEFAULT_WRITE_RETRY_DELAY_MS
) {

    companion object {
        const val DEFAULT_AI_TIMEOUT_MS = 18_000L
        const val DEFAULT_WATCHDOG_MS = 22_000L
        const val DEFAULT_FAILURE_COOLDOWN_MS = 1_200L
        const val DEFAULT_POST_SETTLE_MS = 450L
        const val DEFAULT_WRITE_RETRY_DELAY_MS = 120L
        private const val BUSY_TOAST_SAME_SOURCE_THRESHOLD_MS = 1_000L
        private const val MAX_DIAGNOSTIC_ERROR_CHARS = 300

        private val API_KEY_TOKEN_REGEX = Regex("""\b(?:AIza[A-Za-z0-9_-]{12,}|gsk_[A-Za-z0-9_-]{12,}|sk-[A-Za-z0-9_-]{12,})\b""")
        private val QUERY_KEY_REGEX = Regex("""([?&]key=)[^&\s"']+""", RegexOption.IGNORE_CASE)

        internal fun sanitizeDiagnosticDetail(raw: String, maxChars: Int = MAX_DIAGNOSTIC_ERROR_CHARS): String {
            val singleLine = raw.replace(Regex("""[\r\n\t]+"""), " ").trim()
            val redactedTokens = API_KEY_TOKEN_REGEX.replace(singleLine) { match ->
                val value = match.value
                "…${value.takeLast(4)}"
            }
            val redactedQuery = QUERY_KEY_REGEX.replace(redactedTokens) { match ->
                "${match.groupValues[1]}***"
            }
            return redactedQuery.take(maxChars)
        }
    }

    @Volatile
    var commandRegistry: CommandRegistry = CommandRegistry.EMPTY
        private set

    val undoHistory: UndoHistory = UndoHistory(maxEntries = 10)

    @Volatile
    var isReplacing: Boolean = false
        private set

    @Volatile
    var replacingSinceMs: Long = 0L
        private set

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activePort: TextFieldPort? = null

    private val requestIdGen = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var activeRequestId: Long = 0L

    @Volatile
    private var replacingLoggedForRequestId: Long = -1L

    @Volatile
    private var replacingToastedForRequestId: Long = -1L

    @Volatile
    private var activeSourceNormalized: String? = null

    @Volatile
    private var cooldownText: String? = null

    @Volatile
    private var cooldownUntilMs: Long = 0L

    @Volatile
    private var cooldownLoggedForText: String? = null

    @Volatile
    private var lastEmptyPayloadToastKey: String? = null

    @Volatile
    private var lastEmptyPayloadToastAtMs: Long = 0L

    @Volatile
    private var settleUntilMs: Long = 0L

    @Volatile
    private var lastAppliedNormalized: String? = null

    @Volatile
    private var lastConsumedSourceNormalized: String? = null

    fun updateRegistry(registry: CommandRegistry) {
        commandRegistry = registry
        ServiceDiagnostics.updateHealth {
            it.copy(
                aiCommandCount = registry.aiTriggerCount,
                staticSnippetCount = registry.staticTriggerCount
            )
        }
    }

    /**
     * Cancel any in-flight AI replacement cleanly when the user taps the progress spinner (Item 1).
     * Leaves the original text in the field untouched and does not set a failure cooldown.
     *
     * @return true if an active replacement was cancelled, false if idle.
     */
    fun cancelActiveReplacement(): Boolean {
        if (!isReplacing) return false
        val jobToCancel = activeJob
        val portToFinish = activePort
        activeRequestId = requestIdGen.incrementAndGet()
        replacingLoggedForRequestId = -1L
        replacingToastedForRequestId = -1L
        activeSourceNormalized = null
        activeJob = null
        activePort = null
        isReplacing = false
        replacingSinceMs = 0L
        runCatching { portToFinish?.onAiReplacementFinished() }
        jobToCancel?.cancel()
        ServiceDiagnostics.log("CANCELLED", "user tapped indicator")
        syncHealth()
        return true
    }

    /**
     * Cancel any in-flight work and clear transient locks/cooldowns.
     * Called on service connect, unbind, interrupt, and destroy.
     */
    fun resetTransientState(reason: String, clearHistory: Boolean = false) {
        val jobToCancel = activeJob
        val portToFinish = activePort
        activeRequestId = requestIdGen.incrementAndGet()
        replacingLoggedForRequestId = -1L
        replacingToastedForRequestId = -1L
        activeSourceNormalized = null
        activeJob = null
        activePort = null
        isReplacing = false
        replacingSinceMs = 0L
        cooldownText = null
        cooldownUntilMs = 0L
        cooldownLoggedForText = null
        lastEmptyPayloadToastKey = null
        lastEmptyPayloadToastAtMs = 0L
        settleUntilMs = 0L
        lastAppliedNormalized = null
        lastConsumedSourceNormalized = null
        runCatching { portToFinish?.onAiReplacementFinished() }
        jobToCancel?.cancel()
        if (clearHistory) {
            undoHistory.clear()
        }
        syncHealth()
    }

    /**
     * Evaluate [rawCandidates] from an accessibility event against the current [commandRegistry].
     *
     * @return true if a trigger matched and was dispatched (locally or asynchronously), false otherwise.
     */
    fun onTextCandidates(
        rawCandidates: List<CharSequence?>,
        port: TextFieldPort
    ): Boolean {
        val now = clockMs()
        val registry = commandRegistry
        if (registry.sortedTriggers.isEmpty()) return false
        val activePrefix = registry.activePrefix

        // Self-healing watchdog: recover automatically if an async job ever stalls past watchdogTimeoutMs.
        if (isReplacing) {
            val elapsed = if (replacingSinceMs > 0L) (now - replacingSinceMs) else 0L
            if (replacingSinceMs > 0L && elapsed > watchdogTimeoutMs) {
                val stuckJob = activeJob
                val stuckPort = activePort
                activeRequestId = requestIdGen.incrementAndGet()
                replacingLoggedForRequestId = -1L
                replacingToastedForRequestId = -1L
                activeSourceNormalized = null
                activeJob = null
                activePort = null
                isReplacing = false
                replacingSinceMs = 0L
                runCatching { stuckPort?.onAiReplacementFinished() }
                stuckJob?.cancel()
                runCatching { clientProvider()?.resetClient("watchdog_${elapsed}ms") }
                ServiceDiagnostics.log("WATCHDOG_RESET", "stuck=${elapsed}ms")
                syncHealth()
            } else {
                // P8: Count every suppressed attempt in header; log at most ONE milestone per command episode.
                val attempted = registry.matchBestCandidate(rawCandidates)
                if (attempted != null) {
                    val reqId = activeRequestId
                    val shouldLogMilestone = replacingLoggedForRequestId != reqId
                    if (shouldLogMilestone) {
                        replacingLoggedForRequestId = reqId
                    }
                    ServiceDiagnostics.recordSkipReplacing(
                        detail = "trigger=${attempted.second} age=${elapsed}ms",
                        logMilestone = shouldLogMilestone
                    )
                    // Item 17: Surface a calm notice once per busy episode when a new trigger arrives
                    // or the user retries after a noticeable wait (ignoring immediate OS echoes of the same text).
                    val attemptedNorm = TriggerEngine.normalizeForCompare(attempted.first)
                    val isDifferentInput = activeSourceNormalized == null ||
                        !attemptedNorm.equals(activeSourceNormalized, ignoreCase = true)
                    if (replacingToastedForRequestId != reqId &&
                        (isDifferentInput || elapsed >= BUSY_TOAST_SAME_SOURCE_THRESHOLD_MS)
                    ) {
                        replacingToastedForRequestId = reqId
                        port.showToast(UserMessages.STILL_PROCESSING)
                    }
                }
                return false
            }
        }

        val match = registry.matchBestCandidate(rawCandidates)
        if (match == null) {
            // Item 3: If the user edited or backspaced away from a failed trigger text, clear
            // cooldown immediately so a deliberately re-typed trigger runs without delay.
            val failed = cooldownText
            if (failed != null) {
                val userEditedField = rawCandidates.any { raw ->
                    if (raw.isNullOrEmpty()) {
                        false
                    } else {
                        val clean = TriggerEngine.normalizeInput(raw)
                        clean.isNotEmpty() && (clean != failed || !TriggerEngine.hasTrailingDelimiter(raw))
                    }
                }
                if (userEditedField) {
                    clearCooldown()
                }
            }
            return false
        }
        val (cleanString, matchedTrigger) = match
        val canonicalTrigger = registry.canonicalTrigger(matchedTrigger)

        // Post-settle echo filter: ignore echoes of our own ACTION_SET_TEXT AND stale queued
        // events (e.g. TYPE_VIEW_TEXT_SELECTION_CHANGED) still carrying the just-consumed trigger.
        if (now < settleUntilMs) {
            val normClean = TriggerEngine.normalizeForCompare(cleanString)
            val settledText = lastAppliedNormalized
            val consumedSource = lastConsumedSourceNormalized
            if ((settledText != null && normClean == settledText) ||
                (consumedSource != null && normClean.equals(consumedSource, ignoreCase = true))
            ) {
                return false
            }
        }

        // Time-bounded failure cooldown (replaces permanent lastFailedText poison pill).
        // P8 / Items 3 & 17: Count every suppressed attempt in header; log & toast ONCE per cooldown episode.
        val failed = cooldownText
        if (failed != null) {
            if (cleanString == failed && now < cooldownUntilMs) {
                val shouldLogMilestone = cooldownLoggedForText != failed
                if (shouldLogMilestone) {
                    cooldownLoggedForText = failed
                    port.showToast(UserMessages.COOLDOWN_WAIT)
                }
                val remainMs = (cooldownUntilMs - now).coerceAtLeast(0L)
                ServiceDiagnostics.recordSkipCooldown(
                    detail = "$canonicalTrigger remain=${remainMs}ms",
                    logMilestone = shouldLogMilestone
                )
                return false
            }
            // Either text changed or cooldown elapsed — clear and allow retry.
            clearCooldown()
        }

        val textToProcess = TriggerEngine.extractPayload(cleanString, matchedTrigger)

        val isLocalOrStatic = TriggerEngine.isLocalTrigger(matchedTrigger, activePrefix) ||
            registry.getStaticSnippet(matchedTrigger) != null
        if (isLocalOrStatic && !isTriggerStillInLiveField(port, cleanString)) {
            ServiceDiagnostics.log("SKIP_STALE", "$canonicalTrigger live field changed")
            return false
        }

        ServiceDiagnostics.updateHealth {
            it.copy(
                lastTrigger = canonicalTrigger,
                lastPackage = port.packageName,
                lastDropReason = null
            )
        }
        ServiceDiagnostics.log(
            "MATCH",
            "$canonicalTrigger pkg=${port.packageName} payloadLen=${textToProcess.length}"
        )

        // 1. Local <prefix>undo (never touches network or API key, P5)
        if (TriggerEngine.isUndoTrigger(matchedTrigger, activePrefix)) {
            executeLocalAction(now, port) {
                performUndo(port, cleanString, textToProcess, canonicalTrigger)
            }
            return true
        }

        // 2. Local <prefix>redo (never touches network or API key, P5)
        if (TriggerEngine.isRedoTrigger(matchedTrigger, activePrefix)) {
            executeLocalAction(now, port) {
                performRedo(port, cleanString, textToProcess, canonicalTrigger)
            }
            return true
        }

        // 3. Local <prefix>copy (copies preceding text to clipboard, leaves text unchanged)
        if (TriggerEngine.isCopyTrigger(matchedTrigger, activePrefix)) {
            executeLocalAction(now, port) {
                performCopy(port, cleanString, textToProcess, canonicalTrigger)
            }
            return true
        }

        // 4. Local <prefix>cut (copies preceding text to clipboard and clears field)
        if (TriggerEngine.isCutTrigger(matchedTrigger, activePrefix)) {
            executeLocalAction(now, port) {
                performCut(port, cleanString, textToProcess, canonicalTrigger)
            }
            return true
        }

        // 5. Local <prefix>paste (inserts clipboard text at trigger position, undoable)
        if (TriggerEngine.isPasteTrigger(matchedTrigger, activePrefix)) {
            executeLocalAction(now, port) {
                performPaste(port, cleanString, matchedTrigger, canonicalTrigger)
            }
            return true
        }

        // 6. Local <prefix>replace old>new (replaces every occurrence of old with new, undoable)
        val replaceSpec = TriggerEngine.parseReplaceTrigger(matchedTrigger, activePrefix)
        if (replaceSpec != null) {
            executeLocalAction(now, port) {
                performReplace(port, cleanString, textToProcess, replaceSpec, canonicalTrigger)
            }
            return true
        }

        // 7. Offline non-AI static snippet expansion (never touches network or API key, P5)
        val literalBody = registry.getStaticSnippet(matchedTrigger)
        if (literalBody != null) {
            executeLocalAction(now, port) {
                performStaticReplacement(port, cleanString, matchedTrigger, canonicalTrigger, literalBody)
            }
            return true
        }

        // 8. AI command requires non-empty payload text before the trigger (Item 17: never silent)
        if (textToProcess.isEmpty()) {
            ServiceDiagnostics.log("SKIP_EMPTY", canonicalTrigger)
            val emptyKey = "${port.packageName}|$cleanString"
            if (emptyKey != lastEmptyPayloadToastKey || (now - lastEmptyPayloadToastAtMs) >= failureCooldownMs) {
                lastEmptyPayloadToastKey = emptyKey
                lastEmptyPayloadToastAtMs = now
                port.showToast(UserMessages.emptyTriggerPayload(matchedTrigger))
            }
            return false
        }

        // Lock and launch bounded async AI replacement immediately (zero artificial delay, P8)
        lastEmptyPayloadToastKey = null
        val requestId = requestIdGen.incrementAndGet()
        activeRequestId = requestId
        replacingLoggedForRequestId = -1L
        replacingToastedForRequestId = -1L
        activeSourceNormalized = TriggerEngine.normalizeForCompare(cleanString)
        activePort = port
        isReplacing = true
        replacingSinceMs = now
        runCatching { port.onAiReplacementStarted() }
        syncHealth()

        val instruction = registry.getInstruction(matchedTrigger)
        activeJob = launchAiReplacement(
            requestId = requestId,
            port = port,
            sourceText = cleanString,
            textToProcess = textToProcess,
            trigger = canonicalTrigger,
            instruction = instruction,
            startMs = now
        )
        return true
    }

    private inline fun executeLocalAction(nowMs: Long, port: TextFieldPort, action: () -> Unit) {
        val requestId = requestIdGen.incrementAndGet()
        activeRequestId = requestId
        replacingLoggedForRequestId = -1L
        replacingToastedForRequestId = -1L
        activeSourceNormalized = null
        isReplacing = true
        replacingSinceMs = nowMs
        syncHealth()
        try {
            action()
        } finally {
            isReplacing = false
            replacingSinceMs = 0L
            port.onComplete()
            syncHealth()
        }
    }

    private fun performUndo(port: TextFieldPort, cleanSource: String, currentText: String, trigger: String) {
        val original = undoHistory.popMatching(currentText)
        if (original != null) {
            var applied = applyReplacement(port, original, consumedSource = cleanSource)
            if (!applied && isTriggerStillInLiveField(port, cleanSource)) {
                ServiceDiagnostics.log("WRITE_RETRY", "$trigger local undo retry")
                applied = applyReplacement(port, original, consumedSource = cleanSource)
            }
            if (applied) {
                ServiceDiagnostics.log("UNDO", "ok len=${original.length}")
                onReplacementSuccess?.invoke(trigger, port.packageName, currentText, original, null, null)
                port.showToast("Rephraz: Undone")
            } else {
                // Put it back on undo stack if setText failed, and surface the restored text
                undoHistory.popRedoMatching(original)
                val copied = runCatching { port.copyToClipboard("Rephraz Result", original) }.getOrDefault(false)
                ServiceDiagnostics.log("UNDO", "set_text_failed copied=$copied")
                port.surfaceFailedWriteResult(original, copied)
            }
        } else {
            if (isTriggerStillInLiveField(port, cleanSource)) {
                applyReplacement(port, currentText, consumedSource = cleanSource)
            }
            ServiceDiagnostics.log("UNDO", "miss (no matching entry)")
            port.showToast("Rephraz: Nothing to undo")
        }
    }

    private fun performRedo(port: TextFieldPort, cleanSource: String, currentText: String, trigger: String) {
        val redone = undoHistory.popRedoMatching(currentText)
        if (redone != null) {
            var applied = applyReplacement(port, redone, consumedSource = cleanSource)
            if (!applied && isTriggerStillInLiveField(port, cleanSource)) {
                ServiceDiagnostics.log("WRITE_RETRY", "$trigger local redo retry")
                applied = applyReplacement(port, redone, consumedSource = cleanSource)
            }
            if (applied) {
                ServiceDiagnostics.log("REDO", "ok len=${redone.length}")
                onReplacementSuccess?.invoke(trigger, port.packageName, currentText, redone, null, null)
                port.showToast("Rephraz: Redone")
            } else {
                // Restore entry back to redo stack if setText failed, and surface the redone text
                undoHistory.popMatching(redone)
                val copied = runCatching { port.copyToClipboard("Rephraz Result", redone) }.getOrDefault(false)
                ServiceDiagnostics.log("REDO", "set_text_failed copied=$copied")
                port.surfaceFailedWriteResult(redone, copied)
            }
        } else {
            if (isTriggerStillInLiveField(port, cleanSource)) {
                applyReplacement(port, currentText, consumedSource = cleanSource)
            }
            ServiceDiagnostics.log("REDO", "miss (no matching entry)")
            port.showToast("Rephraz: Nothing to redo")
        }
    }

    private fun performCopy(port: TextFieldPort, cleanSource: String, payloadText: String, trigger: String) {
        if (payloadText.isEmpty()) {
            applyReplacement(port, "", consumedSource = cleanSource)
            ServiceDiagnostics.log("COPY", "empty")
            port.showToast("Rephraz: Nothing to copy")
            return
        }
        val copied = port.copyToClipboard("Rephraz Copy", payloadText)
        var restored = applyReplacement(port, payloadText, consumedSource = cleanSource)
        if (!restored && isTriggerStillInLiveField(port, cleanSource)) {
            ServiceDiagnostics.log("WRITE_RETRY", "$trigger local copy retry")
            restored = applyReplacement(port, payloadText, consumedSource = cleanSource)
        }
        if (copied) {
            ServiceDiagnostics.log("COPY", "ok len=${payloadText.length} stripped=$restored")
            onReplacementSuccess?.invoke(trigger, port.packageName, payloadText, payloadText, null, null)
            port.showToast("Rephraz: Copied to clipboard")
        } else {
            ServiceDiagnostics.log("COPY", "clip_failed stripped=$restored")
            port.showToast("Rephraz: Couldn't copy to clipboard")
        }
    }

    private fun performCut(port: TextFieldPort, cleanSource: String, payloadText: String, trigger: String) {
        if (payloadText.isEmpty()) {
            applyReplacement(port, "", consumedSource = cleanSource)
            ServiceDiagnostics.log("CUT", "empty")
            port.showToast("Rephraz: Nothing to cut")
            return
        }
        val copied = port.copyToClipboard("Rephraz Cut", payloadText)
        val cleared = applyReplacement(port, "", consumedSource = cleanSource)
        if (cleared) {
            undoHistory.record(original = payloadText, result = "")
            ServiceDiagnostics.log("CUT", "ok len=${payloadText.length} clip=$copied")
            onReplacementSuccess?.invoke(trigger, port.packageName, payloadText, "", null, null)
            port.showToast(if (copied) "Rephraz: Cut to clipboard" else "Rephraz: Cleared text")
        } else {
            ServiceDiagnostics.log("CUT", "clear_failed clip=$copied")
            port.showToast(
                if (copied) "Rephraz: Copied to clipboard" else UserMessages.WRITE_FAILED,
                longDuration = !copied
            )
        }
    }

    private fun performPaste(
        port: TextFieldPort,
        cleanSource: String,
        matchedTrigger: String,
        canonicalTrigger: String
    ) {
        val clipboardText = runCatching { port.readFromClipboard() }.getOrNull()
        if (clipboardText.isNullOrEmpty()) {
            val withoutTrigger = TriggerEngine.extractPayload(cleanSource, matchedTrigger)
            if (isTriggerStillInLiveField(port, cleanSource)) {
                applyReplacement(port, withoutTrigger, consumedSource = cleanSource)
            }
            ServiceDiagnostics.log("PASTE", "empty")
            port.showToast("Rephraz: Clipboard is empty")
            return
        }
        val (original, expanded) = TriggerEngine.expandStaticSnippet(
            cleanString = cleanSource,
            matchedTrigger = matchedTrigger,
            literalBody = clipboardText
        )
        var applied = applyReplacement(port, expanded, consumedSource = cleanSource)
        if (!applied && isTriggerStillInLiveField(port, cleanSource)) {
            ServiceDiagnostics.log("WRITE_RETRY", "$canonicalTrigger local paste retry")
            applied = applyReplacement(port, expanded, consumedSource = cleanSource)
        }
        if (applied) {
            clearCooldown()
            undoHistory.record(original = original, result = expanded)
            ServiceDiagnostics.log("PASTE", "ok len=${expanded.length}")
            onReplacementSuccess?.invoke(canonicalTrigger, port.packageName, original, expanded, null, null)
            port.showToast("Rephraz: Pasted")
        } else {
            setCooldown(cleanSource)
            val copied = runCatching { port.copyToClipboard("Rephraz Result", expanded) }.getOrDefault(false)
            ServiceDiagnostics.log("PASTE", "set_text_failed copied=$copied")
            port.surfaceFailedWriteResult(expanded, copied)
        }
    }

    private fun performReplace(
        port: TextFieldPort,
        cleanSource: String,
        payloadText: String,
        spec: TriggerEngine.ReplaceSpec,
        canonicalTrigger: String
    ) {
        if (payloadText.isEmpty()) {
            applyReplacement(port, "", consumedSource = cleanSource)
            ServiceDiagnostics.log("REPLACE", "empty_payload")
            port.showToast("Rephraz: Nothing to replace")
            return
        }
        val replaced = payloadText.replace(spec.oldText, spec.newText)
        if (replaced == payloadText) {
            applyReplacement(port, payloadText, consumedSource = cleanSource)
            ServiceDiagnostics.log("REPLACE", "no_match oldLen=${spec.oldText.length}")
            port.showToast("Rephraz: \"${spec.oldText}\" not found")
            return
        }
        var applied = applyReplacement(port, replaced, consumedSource = cleanSource)
        if (!applied && isTriggerStillInLiveField(port, cleanSource)) {
            ServiceDiagnostics.log("WRITE_RETRY", "$canonicalTrigger local replace retry")
            applied = applyReplacement(port, replaced, consumedSource = cleanSource)
        }
        if (applied) {
            clearCooldown()
            undoHistory.record(original = payloadText, result = replaced)
            ServiceDiagnostics.log("REPLACE", "ok len=${replaced.length}")
            onReplacementSuccess?.invoke(canonicalTrigger, port.packageName, payloadText, replaced, null, null)
            port.showToast("Rephraz: Replaced")
        } else {
            setCooldown(cleanSource)
            val copied = runCatching { port.copyToClipboard("Rephraz Result", replaced) }.getOrDefault(false)
            ServiceDiagnostics.log("REPLACE", "set_text_failed copied=$copied")
            port.surfaceFailedWriteResult(replaced, copied)
        }
    }

    private fun performStaticReplacement(
        port: TextFieldPort,
        cleanString: String,
        matchedTrigger: String,
        canonicalTrigger: String,
        literalBody: String
    ) {
        val (original, expanded) = TriggerEngine.expandStaticSnippet(
            cleanString = cleanString,
            matchedTrigger = matchedTrigger,
            literalBody = literalBody
        )
        var applied = applyReplacement(port, expanded, consumedSource = cleanString)
        if (!applied && isTriggerStillInLiveField(port, cleanString)) {
            ServiceDiagnostics.log("WRITE_RETRY", "$canonicalTrigger static retry")
            applied = applyReplacement(port, expanded, consumedSource = cleanString)
        }
        if (applied) {
            clearCooldown()
            undoHistory.record(original = original, result = expanded)
            ServiceDiagnostics.log("STATIC", "$canonicalTrigger ok len=${expanded.length}")
            onReplacementSuccess?.invoke(canonicalTrigger, port.packageName, original, expanded, null, null)
        } else {
            setCooldown(cleanString)
            val copied = runCatching { port.copyToClipboard("Rephraz Result", expanded) }.getOrDefault(false)
            ServiceDiagnostics.log("STATIC", "$canonicalTrigger set_text_failed copied=$copied")
            port.surfaceFailedWriteResult(expanded, copied)
        }
    }

    private fun launchAiReplacement(
        requestId: Long,
        port: TextFieldPort,
        sourceText: String,
        textToProcess: String,
        trigger: String,
        instruction: String,
        startMs: Long
    ): Job = scope.launch {
        try {
            val client = clientProvider()
            if (client == null) {
                setCooldown(sourceText)
                ServiceDiagnostics.log("API_ERR", "$trigger AI client unavailable")
                port.showError(UserMessages.NO_API_KEY)
                return@launch
            }

            val result = withTimeout(aiTimeoutMs) {
                client.transform(textToProcess, instruction, trigger)
            }
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)

            when (result) {
                is AiResult.Success -> {
                    val newText = result.text.trim()
                    if (newText.isEmpty()) {
                        setCooldown(sourceText)
                        ServiceDiagnostics.log("API_ERR", "$trigger ${elapsedMs}ms: empty AI response")
                        port.showError(UserMessages.EMPTY_RESPONSE)
                        return@launch
                    }

                    // Item 17: If the model returned text identical to the original payload, strip the
                    // trigger cleanly from the field and tell the user nothing needed to change.
                    if (TriggerEngine.normalizeForCompare(newText) == TriggerEngine.normalizeForCompare(textToProcess)) {
                        var fieldChanged = false
                        var stripped = withContext(mainDispatcher) {
                            if (!isFieldStillCompatible(port, sourceText, textToProcess)) {
                                fieldChanged = true
                                ServiceDiagnostics.log("SKIP_CHANGED", "$trigger field modified/switched during ${elapsedMs}ms")
                                return@withContext false
                            }
                            applyReplacement(port, textToProcess, consumedSource = sourceText)
                        }
                        if (!stripped && !fieldChanged) {
                            delay(writeRetryDelayMs)
                            stripped = withContext(mainDispatcher) {
                                if (!isFieldStillCompatible(port, sourceText, textToProcess)) {
                                    fieldChanged = true
                                    return@withContext false
                                }
                                applyReplacement(port, textToProcess, consumedSource = sourceText)
                            }
                        }
                        if (fieldChanged) {
                            setCooldown(sourceText)
                            port.showToast(UserMessages.FIELD_CHANGED, longDuration = false)
                        } else {
                            clearCooldown()
                            ServiceDiagnostics.log("API_NO_CHANGE", "$trigger ${elapsedMs}ms identical stripped=$stripped")
                            port.showToast(UserMessages.ALREADY_LOOKS_GOOD, longDuration = false)
                        }
                        return@launch
                    }

                    var fieldChanged = false
                    var applied = withContext(mainDispatcher) {
                        if (!isFieldStillCompatible(port, sourceText, textToProcess)) {
                            fieldChanged = true
                            ServiceDiagnostics.log("SKIP_CHANGED", "$trigger field modified/switched during ${elapsedMs}ms")
                            return@withContext false
                        }
                        applyReplacement(port, newText, consumedSource = sourceText)
                    }

                    // Item 4: If writing into the field failed and the field did not change,
                    // retry ONCE after a short delay before surfacing the result to the user.
                    if (!applied && !fieldChanged) {
                        ServiceDiagnostics.log("WRITE_RETRY", "$trigger retrying once after ${writeRetryDelayMs}ms")
                        delay(writeRetryDelayMs)
                        applied = withContext(mainDispatcher) {
                            if (!isFieldStillCompatible(port, sourceText, textToProcess)) {
                                fieldChanged = true
                                ServiceDiagnostics.log("SKIP_CHANGED", "$trigger field modified/switched before write retry")
                                return@withContext false
                            }
                            applyReplacement(port, newText, consumedSource = sourceText)
                        }
                    }

                    if (applied) {
                        runCatching { port.onAiReplacementFinished() }
                        clearCooldown()
                        undoHistory.record(original = textToProcess, result = newText)
                        val modelSuffix = result.modelUsed?.let { " model=$it" } ?: ""
                        ServiceDiagnostics.log("API_OK", "$trigger ${elapsedMs}ms len=${newText.length}$modelSuffix")
                        onReplacementSuccess?.invoke(
                            trigger,
                            port.packageName,
                            textToProcess,
                            newText,
                            result.modelUsed,
                            result.providerUsed
                        )
                        // P7: Surface automatic daily-limit model switch to user immediately
                        val switchNotice = UserMessages.forAiResult(result, zoneIdProvider())
                        if (switchNotice != null) {
                            port.showToast(switchNotice, longDuration = true)
                        }
                    } else if (fieldChanged) {
                        setCooldown(sourceText)
                        port.showToast(UserMessages.FIELD_CHANGED, longDuration = false)
                    } else {
                        // Item 4: Write still failed after retry — copy to clipboard and visibly surface result.
                        setCooldown(sourceText)
                        val copied = withContext(mainDispatcher) {
                            runCatching { port.copyToClipboard("Rephraz Result", newText) }.getOrDefault(false)
                        }
                        ServiceDiagnostics.log("WRITE_SURFACE", "$trigger retry_failed copied=$copied len=${newText.length}")
                        withContext(mainDispatcher) {
                            port.surfaceFailedWriteResult(newText, copied)
                        }
                    }
                }

                is AiResult.Error -> {
                    setCooldown(sourceText)
                    if (result.isTimeout || result.code == 0) {
                        runCatching {
                            client.resetClient(if (result.isTimeout) "client_timeout" else "network_err")
                        }
                    }
                    if (result.isTimeout) {
                        ServiceDiagnostics.log(
                            "API_TIMEOUT",
                            "$trigger ${elapsedMs}ms: ${sanitizeDiagnosticDetail(result.message)}"
                        )
                    } else {
                        val modelPart = result.modelId?.let { " model=$it" } ?: ""
                        ServiceDiagnostics.log(
                            "API_ERR",
                            "$trigger ${elapsedMs}ms (code=${result.code}$modelPart): ${sanitizeDiagnosticDetail(result.message)}"
                        )
                    }
                    port.showError(UserMessages.forError(result, zoneIdProvider()))
                }

                is AiResult.NoKeysConfigured -> {
                    setCooldown(sourceText)
                    ServiceDiagnostics.log("API_NO_KEYS", trigger)
                    port.showError(UserMessages.NO_API_KEY)
                }
            }
        } catch (e: TimeoutCancellationException) {
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            setCooldown(sourceText)
            runCatching { clientProvider()?.resetClient("service_timeout_${aiTimeoutMs}ms") }
            ServiceDiagnostics.log("API_TIMEOUT", "$trigger ${elapsedMs}ms (service limit ${aiTimeoutMs}ms)")
            port.showError(UserMessages.REQUEST_TIMED_OUT)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            setCooldown(sourceText)
            runCatching { clientProvider()?.resetClient("exec_err_${e.javaClass.simpleName}") }
            ServiceDiagnostics.log("EXEC_ERR", "$trigger ${elapsedMs}ms: ${e.javaClass.simpleName}: ${e.message}")
            port.showError(UserMessages.UNEXPECTED)
        } finally {
            runCatching { port.onAiReplacementFinished() }
            if (activeRequestId == requestId) {
                activeJob = null
                activePort = null
                isReplacing = false
                replacingSinceMs = 0L
                activeSourceNormalized = null
            }
            port.onComplete()
            syncHealth()
        }
    }

    /**
     * Verify that the live focused field still contains [expectedCleanSource] before executing a
     * synchronous local command or writing on an undo/redo miss, preventing stale queued events
     * from clobbering already-completed replacements.
     */
    private fun isTriggerStillInLiveField(port: TextFieldPort, expectedCleanSource: String): Boolean {
        val currentRaw = port.readCurrentTextIfSameTarget() ?: return false
        val currentClean = TriggerEngine.normalizeInput(currentRaw)
        if (currentClean.isEmpty()) return false
        return TriggerEngine.normalizeForCompare(currentClean)
            .equals(TriggerEngine.normalizeForCompare(expectedCleanSource), ignoreCase = true)
    }

    /**
     * Pre-write guard: verify that after an async API call, the target field still belongs to the
     * same app and has not been cleared or replaced with unrelated text by the user.
     */
    private fun isFieldStillCompatible(
        port: TextFieldPort,
        sourceText: String,
        textToProcess: String
    ): Boolean {
        val currentRaw = port.readCurrentTextIfSameTarget() ?: return false
        val currentClean = TriggerEngine.normalizeInput(currentRaw)
        if (currentClean.isEmpty()) return false

        val normCurrent = TriggerEngine.normalizeForCompare(currentClean)
        val normSource = TriggerEngine.normalizeForCompare(sourceText)
        if (normCurrent.equals(normSource, ignoreCase = true)) return true

        val normPayload = TriggerEngine.normalizeForCompare(textToProcess)
        return normPayload.isNotEmpty() && normCurrent.startsWith(normPayload, ignoreCase = true)
    }

    private fun applyReplacement(
        port: TextFieldPort,
        newText: String,
        consumedSource: String? = null
    ): Boolean {
        val directOk = port.setTextAndMoveCursorToEnd(newText)
        if (directOk) {
            markPostSettle(newText, consumedSource)
            ServiceDiagnostics.log("SET_TEXT", "ok len=${newText.length}")
            return true
        }
        val pastedOk = port.replaceViaClipboardFallback(newText)
        if (pastedOk) {
            markPostSettle(newText, consumedSource)
        }
        ServiceDiagnostics.log("SET_TEXT", "fail -> PASTE=$pastedOk len=${newText.length}")
        return pastedOk
    }

    private fun markPostSettle(newText: String, consumedSource: String? = null) {
        lastAppliedNormalized = TriggerEngine.normalizeForCompare(newText)
        lastConsumedSourceNormalized = consumedSource?.let { TriggerEngine.normalizeForCompare(it) }
        settleUntilMs = clockMs() + postSettleDelayMs
    }

    private fun setCooldown(sourceText: String) {
        cooldownText = sourceText
        cooldownUntilMs = clockMs() + failureCooldownMs
        cooldownLoggedForText = null
    }

    private fun clearCooldown() {
        cooldownText = null
        cooldownUntilMs = 0L
        cooldownLoggedForText = null
    }

    private fun syncHealth() {
        ServiceDiagnostics.updateHealth {
            it.copy(
                isReplacing = isReplacing,
                replacingSinceMs = replacingSinceMs,
                undoDepth = undoHistory.undoDepth(),
                redoDepth = undoHistory.redoDepth()
            )
        }
    }
}
