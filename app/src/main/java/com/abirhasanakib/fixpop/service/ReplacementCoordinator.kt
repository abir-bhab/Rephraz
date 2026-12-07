// app/src/main/java/com/abirhasanakib/fixpop/service/ReplacementCoordinator.kt
package com.abirhasanakib.fixpop.service

import com.abirhasanakib.fixpop.data.network.AiResult
import com.abirhasanakib.fixpop.data.network.TextTransformClient
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.engine.UserMessages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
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
     * Copy [text] to the system clipboard (used by `?cut`).
     */
    fun copyToClipboard(label: String, text: String): Boolean

    /**
     * Show a brief status toast to the user.
     */
    fun showToast(message: String, longDuration: Boolean = false)

    /**
     * Called once a dispatched local or async operation completes (success, error, or cancellation)
     * so platform implementations can release any held resources (e.g. AccessibilityNodeInfo).
     */
    fun onComplete() {}
}

/**
 * Pure-Kotlin state machine governing trigger detection, single-flight locking with
 * watchdog recovery, bounded AI timeouts, client reset on failure, pre-write validation,
 * clipboard fallback, and local `?undo` / `?redo` / `?cut` / static snippet execution.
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
    ) -> Unit)? = null
) {

    companion object {
        const val DEFAULT_AI_TIMEOUT_MS = 25_000L
        const val DEFAULT_WATCHDOG_MS = 28_000L
        const val DEFAULT_FAILURE_COOLDOWN_MS = 2_500L
        const val DEFAULT_POST_SETTLE_MS = 450L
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

    private val requestIdGen = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var activeRequestId: Long = 0L

    @Volatile
    private var replacingLoggedForRequestId: Long = -1L

    @Volatile
    private var cooldownText: String? = null

    @Volatile
    private var cooldownUntilMs: Long = 0L

    @Volatile
    private var cooldownLoggedForText: String? = null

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
     * Cancel any in-flight work and clear transient locks/cooldowns.
     * Called on service connect, unbind, interrupt, and destroy.
     */
    fun resetTransientState(reason: String, clearHistory: Boolean = false) {
        val jobToCancel = activeJob
        activeRequestId = requestIdGen.incrementAndGet()
        replacingLoggedForRequestId = -1L
        activeJob = null
        isReplacing = false
        replacingSinceMs = 0L
        cooldownText = null
        cooldownUntilMs = 0L
        cooldownLoggedForText = null
        settleUntilMs = 0L
        lastAppliedNormalized = null
        lastConsumedSourceNormalized = null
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

        // Self-healing watchdog: recover automatically if an async job ever stalls past watchdogTimeoutMs.
        if (isReplacing) {
            val elapsed = if (replacingSinceMs > 0L) (now - replacingSinceMs) else 0L
            if (replacingSinceMs > 0L && elapsed > watchdogTimeoutMs) {
                val stuckJob = activeJob
                activeRequestId = requestIdGen.incrementAndGet()
                replacingLoggedForRequestId = -1L
                activeJob = null
                isReplacing = false
                replacingSinceMs = 0L
                stuckJob?.cancel()
                runCatching { clientProvider()?.resetClient("watchdog_${elapsed}ms") }
                ServiceDiagnostics.log("WATCHDOG_RESET", "stuck=${elapsed}ms")
                syncHealth()
            } else {
                // P8: Count every suppressed attempt in header; log at most ONE milestone per command episode.
                val attempted = TriggerEngine.matchBestCandidate(rawCandidates, registry.sortedTriggers)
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
                }
                return false
            }
        }

        val match = TriggerEngine.matchBestCandidate(rawCandidates, registry.sortedTriggers) ?: return false
        val (cleanString, matchedTrigger) = match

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
        // P8: Count every suppressed attempt in header; log at most ONE milestone per cooldown episode.
        val failed = cooldownText
        if (failed != null) {
            if (cleanString == failed && now < cooldownUntilMs) {
                val shouldLogMilestone = cooldownLoggedForText != failed
                if (shouldLogMilestone) {
                    cooldownLoggedForText = failed
                }
                val remainMs = (cooldownUntilMs - now).coerceAtLeast(0L)
                ServiceDiagnostics.recordSkipCooldown(
                    detail = "$matchedTrigger remain=${remainMs}ms",
                    logMilestone = shouldLogMilestone
                )
                return false
            }
            // Either text changed or cooldown elapsed — clear and allow retry.
            cooldownText = null
            cooldownUntilMs = 0L
            cooldownLoggedForText = null
        }

        val textToProcess = TriggerEngine.extractPayload(cleanString, matchedTrigger)

        val isLocalOrStatic = TriggerEngine.isLocalTrigger(matchedTrigger) ||
            registry.getStaticSnippet(matchedTrigger) != null
        if (isLocalOrStatic && !isTriggerStillInLiveField(port, cleanString)) {
            ServiceDiagnostics.log("SKIP_STALE", "$matchedTrigger live field changed")
            return false
        }

        ServiceDiagnostics.updateHealth {
            it.copy(
                lastTrigger = matchedTrigger,
                lastPackage = port.packageName,
                lastDropReason = null
            )
        }
        ServiceDiagnostics.log(
            "MATCH",
            "$matchedTrigger pkg=${port.packageName} payloadLen=${textToProcess.length}"
        )

        // 1. Local ?undo (never touches network or API key, P5)
        if (TriggerEngine.isUndoTrigger(matchedTrigger)) {
            executeLocalAction(now, port) {
                performUndo(port, cleanString, textToProcess, matchedTrigger)
            }
            return true
        }

        // 2. Local ?redo (never touches network or API key, P5)
        if (TriggerEngine.isRedoTrigger(matchedTrigger)) {
            executeLocalAction(now, port) {
                performRedo(port, cleanString, textToProcess, matchedTrigger)
            }
            return true
        }

        // 3. Local ?cut (never touches network or API key, P5)
        if (TriggerEngine.isCutTrigger(matchedTrigger)) {
            executeLocalAction(now, port) {
                performCut(port, cleanString, textToProcess, matchedTrigger)
            }
            return true
        }

        // 4. Offline non-AI static snippet expansion (never touches network or API key, P5)
        val literalBody = registry.getStaticSnippet(matchedTrigger)
        if (literalBody != null) {
            executeLocalAction(now, port) {
                performStaticReplacement(port, cleanString, matchedTrigger, literalBody)
            }
            return true
        }

        // 5. AI command requires non-empty payload text before the trigger
        if (textToProcess.isEmpty()) {
            ServiceDiagnostics.log("SKIP_EMPTY", matchedTrigger)
            return false
        }

        // Lock and launch bounded async AI replacement immediately (zero artificial delay, P8)
        val requestId = requestIdGen.incrementAndGet()
        activeRequestId = requestId
        replacingLoggedForRequestId = -1L
        isReplacing = true
        replacingSinceMs = now
        syncHealth()

        val instruction = registry.getInstruction(matchedTrigger)
        activeJob = launchAiReplacement(
            requestId = requestId,
            port = port,
            sourceText = cleanString,
            textToProcess = textToProcess,
            trigger = matchedTrigger,
            instruction = instruction,
            startMs = now
        )
        return true
    }

    private inline fun executeLocalAction(nowMs: Long, port: TextFieldPort, action: () -> Unit) {
        val requestId = requestIdGen.incrementAndGet()
        activeRequestId = requestId
        replacingLoggedForRequestId = -1L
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
            val applied = applyReplacement(port, original, consumedSource = cleanSource)
            if (applied) {
                ServiceDiagnostics.log("UNDO", "ok len=${original.length}")
                onReplacementSuccess?.invoke(trigger, port.packageName, currentText, original, null, null)
                port.showToast("FixPop: Undone")
            } else {
                // Put it back on undo stack if setText failed
                undoHistory.popRedoMatching(original)
                ServiceDiagnostics.log("UNDO", "set_text_failed")
                port.showToast(UserMessages.WRITE_FAILED, longDuration = true)
            }
        } else {
            if (isTriggerStillInLiveField(port, cleanSource)) {
                applyReplacement(port, currentText, consumedSource = cleanSource)
            }
            ServiceDiagnostics.log("UNDO", "miss (no matching entry)")
            port.showToast("FixPop: Nothing to undo")
        }
    }

    private fun performRedo(port: TextFieldPort, cleanSource: String, currentText: String, trigger: String) {
        val redone = undoHistory.popRedoMatching(currentText)
        if (redone != null) {
            val applied = applyReplacement(port, redone, consumedSource = cleanSource)
            if (applied) {
                ServiceDiagnostics.log("REDO", "ok len=${redone.length}")
                onReplacementSuccess?.invoke(trigger, port.packageName, currentText, redone, null, null)
                port.showToast("FixPop: Redone")
            } else {
                // Restore entry back to redo stack if setText failed
                undoHistory.popMatching(redone)
                ServiceDiagnostics.log("REDO", "set_text_failed")
                port.showToast(UserMessages.WRITE_FAILED, longDuration = true)
            }
        } else {
            if (isTriggerStillInLiveField(port, cleanSource)) {
                applyReplacement(port, currentText, consumedSource = cleanSource)
            }
            ServiceDiagnostics.log("REDO", "miss (no matching entry)")
            port.showToast("FixPop: Nothing to redo")
        }
    }

    private fun performCut(port: TextFieldPort, cleanSource: String, payloadText: String, trigger: String) {
        if (payloadText.isEmpty()) {
            applyReplacement(port, "", consumedSource = cleanSource)
            ServiceDiagnostics.log("CUT", "empty")
            port.showToast("FixPop: Nothing to cut")
            return
        }
        val copied = port.copyToClipboard("FixPop Cut", payloadText)
        val cleared = applyReplacement(port, "", consumedSource = cleanSource)
        if (cleared) {
            undoHistory.record(original = payloadText, result = "")
            ServiceDiagnostics.log("CUT", "ok len=${payloadText.length} clip=$copied")
            onReplacementSuccess?.invoke(trigger, port.packageName, payloadText, "", null, null)
            port.showToast("FixPop: Cut to clipboard")
        } else {
            ServiceDiagnostics.log("CUT", "clear_failed clip=$copied")
            port.showToast("FixPop: Copied to clipboard")
        }
    }

    private fun performStaticReplacement(
        port: TextFieldPort,
        cleanString: String,
        matchedTrigger: String,
        literalBody: String
    ) {
        val (original, expanded) = TriggerEngine.expandStaticSnippet(
            cleanString = cleanString,
            matchedTrigger = matchedTrigger,
            literalBody = literalBody
        )
        val applied = applyReplacement(port, expanded, consumedSource = cleanString)
        if (applied) {
            undoHistory.record(original = original, result = expanded)
            ServiceDiagnostics.log("STATIC", "$matchedTrigger ok len=${expanded.length}")
            onReplacementSuccess?.invoke(matchedTrigger, port.packageName, original, expanded, null, null)
        } else {
            setCooldown(cleanString)
            ServiceDiagnostics.log("STATIC", "$matchedTrigger set_text_failed")
            port.showToast(UserMessages.WRITE_FAILED, longDuration = true)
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
                ?: throw IllegalStateException("AI client unavailable")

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
                        port.showToast(UserMessages.EMPTY_RESPONSE, longDuration = true)
                        return@launch
                    }

                    var fieldChanged = false
                    val applied = withContext(mainDispatcher) {
                        if (!isFieldStillCompatible(port, sourceText, textToProcess)) {
                            fieldChanged = true
                            ServiceDiagnostics.log("SKIP_CHANGED", "$trigger field modified/switched during ${elapsedMs}ms")
                            return@withContext false
                        }
                        applyReplacement(port, newText, consumedSource = sourceText)
                    }

                    if (applied) {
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
                    } else {
                        // Prevent immediate re-fire loop if replacement failed or field changed
                        setCooldown(sourceText)
                        port.showToast(
                            if (fieldChanged) UserMessages.FIELD_CHANGED else UserMessages.WRITE_FAILED,
                            longDuration = !fieldChanged
                        )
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
                    port.showToast(UserMessages.forError(result, zoneIdProvider()), longDuration = true)
                }

                is AiResult.NoKeysConfigured -> {
                    setCooldown(sourceText)
                    ServiceDiagnostics.log("API_NO_KEYS", trigger)
                    port.showToast(UserMessages.NO_API_KEY, longDuration = true)
                }
            }
        } catch (e: TimeoutCancellationException) {
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            setCooldown(sourceText)
            runCatching { clientProvider()?.resetClient("service_timeout_${aiTimeoutMs}ms") }
            ServiceDiagnostics.log("API_TIMEOUT", "$trigger ${elapsedMs}ms (service limit ${aiTimeoutMs}ms)")
            port.showToast(UserMessages.REQUEST_TIMED_OUT, longDuration = true)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val elapsedMs = (clockMs() - startMs).coerceAtLeast(0L)
            setCooldown(sourceText)
            runCatching { clientProvider()?.resetClient("exec_err_${e.javaClass.simpleName}") }
            ServiceDiagnostics.log("EXEC_ERR", "$trigger ${elapsedMs}ms: ${e.javaClass.simpleName}: ${e.message}")
            port.showToast(UserMessages.UNEXPECTED, longDuration = true)
        } finally {
            if (activeRequestId == requestId) {
                activeJob = null
                isReplacing = false
                replacingSinceMs = 0L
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
