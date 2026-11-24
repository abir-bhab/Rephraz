// app/src/main/java/com/swiftslate/service/TextReplaceService.kt
package com.swiftslate.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.swiftslate.SwiftSlateApp
import com.swiftslate.data.local.entity.SnippetEntity
import com.swiftslate.data.network.AiCommand
import com.swiftslate.data.network.AiResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Lightweight, direct SwiftSlate text replacement AccessibilityService.
 */
class TextReplaceService : AccessibilityService() {

    companion object {
        private const val TAG = "TextReplaceService"
        private const val MAX_UNDO_ENTRIES = 10

        @Volatile
        var instance: TextReplaceService? = null
            private set
    }

    @Volatile
    private var isReplacing: Boolean = false

    // Text (including trigger) of the last request that failed. Prevents the same
    // failing text from re-firing an API call on every subsequent content-change event.
    @Volatile
    private var lastFailedText: String? = null

    // In-memory undo history for ?undo: (text before rewrite, AI result). Bounded.
    private data class UndoEntry(val original: String, val result: String)
    private val undoStack: java.util.ArrayDeque<UndoEntry> = java.util.ArrayDeque()

    // Service-scoped coroutines: cancelled in onDestroy so no work outlives the service.
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val commandMap: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    private val staticSnippetMap: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    private val registeredTriggers: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    private val blacklistedPackages: MutableSet<String> = mutableSetOf()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadRegisteredCommands()
        loadBlacklist()
        Log.i(TAG, "TextReplaceService connected")
    }

    // 1. Gboard & Composing Region Normalization + Trigger Matching
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || isReplacing) return
        if (event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val packageName: String = event.packageName?.toString() ?: ""
        if (packageName.isNotEmpty() && isBlacklisted(packageName)) return
        if (packageName == applicationContext.packageName) return

        // Extract the current text from either the focused node or event.text
        val focusedNode: AccessibilityNodeInfo = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: event.source
            ?: return

        if (focusedNode.isPassword) {
            focusedNode.recycle()
            return
        }

        val rawCharSequence = focusedNode.text?.takeIf { it.isNotEmpty() } ?: event.text.joinToString("")

        // Strip all IME composing spans, invisible zero-width spaces (\u200B), and trailing whitespace
        val cleanString = rawCharSequence.toString()
            .replace("\u200B", "")
            .replace("\u00A0", " ")
            .trimEnd()

        if (cleanString.isEmpty()) {
            focusedNode.recycle()
            return
        }

        // Same text already failed once: wait until the user edits it before retrying.
        // Any different text clears the guard, so retyping the same command retries.
        val failed = lastFailedText
        if (failed != null) {
            if (cleanString == failed) return
            lastFailedText = null
        }

        // 2. Robust Trigger Matching: find if cleanString ends with ANY registered trigger (case-insensitive)
        val matchedTrigger = registeredTriggers.firstOrNull { trigger ->
            cleanString.endsWith(trigger, ignoreCase = true)
        } ?: return

        isReplacing = true

        // 4. Extract content and execute API call & atomic swap
        val textToProcess = if (cleanString.endsWith(matchedTrigger, ignoreCase = true)) {
            cleanString.substring(0, cleanString.length - matchedTrigger.length).trim()
        } else {
            cleanString.removeSuffix(matchedTrigger).trim()
        }

        // ?undo is handled locally: restore the text from before the last AI rewrite.
        if (isUndoTrigger(matchedTrigger)) {
            performUndo(focusedNode, textToProcess)
            return
        }

        // Non-AI static snippets expand literally in-place with no API call.
        val literalBody = getStaticSnippetForTrigger(matchedTrigger)
        if (literalBody != null) {
            performStaticReplacement(focusedNode, cleanString, matchedTrigger, literalBody)
            return
        }

        if (textToProcess.isEmpty()) {
            isReplacing = false
            focusedNode.recycle()
            return
        }

        // 3. Visual Toast on UI Thread: split-second confirmation
        showToast("TextFix: Running $matchedTrigger...", Toast.LENGTH_SHORT)

        executeReplacement(focusedNode, cleanString, textToProcess, matchedTrigger)
    }

    private fun isUndoTrigger(trigger: String): Boolean =
        trigger.trim().trimStart('?', '/').equals("undo", ignoreCase = true)

    /**
     * Restore the text that was in the field before the most recent AI rewrite
     * of that same text. Only fires if the field still holds the AI result
     * (minus the "?undo" suffix), so it never clobbers unrelated text or another
     * app's field. Repeated ?undo walks back through chained rewrites.
     * Runs on the main thread (called from onAccessibilityEvent).
     */
    private fun performUndo(node: AccessibilityNodeInfo, currentText: String) {
        try {
            val current = normalizeForCompare(currentText)
            val entry: UndoEntry? = synchronized(undoStack) {
                val iter = undoStack.descendingIterator()
                var found: UndoEntry? = null
                while (iter.hasNext()) {
                    val candidate = iter.next()
                    if (normalizeForCompare(candidate.result) == current) {
                        found = candidate
                        iter.remove()
                        break
                    }
                }
                found
            }

            if (entry != null) {
                replaceFocusedText(node, entry.original)
                showToast("TextFix: Undone", Toast.LENGTH_SHORT)
            } else {
                // Nothing to restore for this text: just drop the "?undo" suffix.
                replaceFocusedText(node, currentText)
                showToast("TextFix: Nothing to undo", Toast.LENGTH_SHORT)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Undo failed", e)
        } finally {
            mainHandler.postDelayed({ isReplacing = false }, 500)
        }
    }

    private fun recordUndo(original: String, result: String) {
        synchronized(undoStack) {
            undoStack.addLast(UndoEntry(original = original, result = result))
            while (undoStack.size > MAX_UNDO_ENTRIES) undoStack.removeFirst()
        }
    }

    private fun normalizeForCompare(text: String): String =
        text.replace("\u200B", "").replace("\u00A0", " ").trim()

    /**
     * Expand a non-AI static snippet literally in-place without calling any LLM.
     * Preserves any text typed before the trigger and records an undo entry.
     */
    private fun performStaticReplacement(
        node: AccessibilityNodeInfo,
        cleanString: String,
        matchedTrigger: String,
        literalBody: String
    ) {
        try {
            val prefix = cleanString.substring(0, cleanString.length - matchedTrigger.length)
            val expanded = prefix + literalBody
            replaceFocusedText(node, expanded)
            recordUndo(original = prefix.trimEnd(), result = expanded)
        } catch (e: Exception) {
            Log.e(TAG, "Static snippet replacement failed for '$matchedTrigger'", e)
        } finally {
            mainHandler.postDelayed({ isReplacing = false }, 500)
        }
    }

    // 4. Execute API & Atomic Swap
    // All LLM traffic goes through the shared AiProviderClient so the service gets the
    // system guardrail, generationConfig, the user's selected provider/keys, and
    // round-robin failover. With no user keys it falls back to the built-in Gemini key.
    private fun executeReplacement(
        node: AccessibilityNodeInfo,
        sourceText: String,
        textToProcess: String,
        trigger: String
    ) {
        serviceScope.launch {
            try {
                val client = (application as? SwiftSlateApp)?.container?.aiProviderClient
                    ?: throw IllegalStateException("App container unavailable")
                val instruction = getInstructionForTrigger(trigger)

                when (val result = client.transform(textToProcess, instruction)) {
                    is AiResult.Success -> {
                        lastFailedText = null
                        val newText = result.text.trim()
                        withContext(Dispatchers.Main) {
                            replaceFocusedText(node, newText)
                        }
                        recordUndo(original = textToProcess, result = newText)
                    }
                    is AiResult.Error -> {
                        lastFailedText = sourceText
                        Log.e(TAG, "AI error for trigger '$trigger': ${result.message}")
                        showToast("TextFix: ${result.message}", Toast.LENGTH_LONG)
                    }
                    is AiResult.NoKeysConfigured -> {
                        lastFailedText = sourceText
                        showToast("TextFix: No API key configured", Toast.LENGTH_LONG)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastFailedText = sourceText
                Log.e(TAG, "Execution error for trigger '$trigger'", e)
                showToast("TextFix: ${e.message ?: "Failed"}", Toast.LENGTH_SHORT)
            } finally {
                mainHandler.postDelayed({ isReplacing = false }, 500)
            }
        }
    }

    /**
     * Replace the whole content of the currently focused field in one action.
     * Re-fetches the focused node because the original reference may be stale
     * after the network round-trip. Falls back to clipboard + paste.
     * Must be called on the main thread.
     */
    private fun replaceFocusedText(originalNode: AccessibilityNodeInfo, newText: String) {
        val target: AccessibilityNodeInfo =
            rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: originalNode
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
        }
        val replaced = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)

        if (!replaced) {
            try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("textfix", newText))
                target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (e: Exception) {
                Log.e(TAG, "Clipboard fallback failed", e)
            }
        }
    }

    private fun showToast(message: String, duration: Int) {
        mainHandler.post {
            Toast.makeText(applicationContext, message, duration).show()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "TextReplaceService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        instance = null
        Log.i(TAG, "TextReplaceService destroyed")
    }

    private fun getInstructionForTrigger(trigger: String): String {
        val clean = trigger.trim().lowercase()
        return commandMap[clean]
            ?: commandMap[clean.trimStart('?', '/')]
            ?: commandMap["?" + clean.trimStart('?', '/')]
            ?: "Improve and rewrite the provided text clearly and concisely. Output ONLY the final text without quotes, markdown, or explanations."
    }

    private fun getStaticSnippetForTrigger(trigger: String): String? {
        val clean = trigger.trim().lowercase()
        return staticSnippetMap[clean]
            ?: staticSnippetMap[clean.trimStart('?', '/')]
            ?: staticSnippetMap["?" + clean.trimStart('?', '/')]
    }

    // 2. Robust Trigger Matching: Load standard triggers + dynamic database & JSON triggers
    private fun loadRegisteredCommands() {
        commandMap.clear()
        staticSnippetMap.clear()
        val triggerSet = mutableSetOf<String>()

        fun register(rawTrigger: String, bodyOrInstruction: String, isAi: Boolean = true) {
            val clean = rawTrigger.trim()
            if (clean.isEmpty()) return
            val lower = clean.lowercase()
            val noPrefix = lower.trimStart('?', '/')
            if (noPrefix.isEmpty()) return
            val withQuestion = "?$noPrefix"

            val targetMap = if (isAi) commandMap else staticSnippetMap
            val otherMap = if (isAi) staticSnippetMap else commandMap

            // Lookup map stays lenient so "fix", "?fix" and "/fix" all resolve cleanly.
            targetMap[lower] = bodyOrInstruction
            targetMap[noPrefix] = bodyOrInstruction
            targetMap[withQuestion] = bodyOrInstruction

            // Prevent stale entries if a trigger switched between AI and literal snippet.
            otherMap.remove(lower)
            otherMap.remove(noPrefix)
            otherMap.remove(withQuestion)

            // Matchable triggers MUST carry a prefix. Registering the bare word
            // (e.g. "en", "ft", "red", "fix") made ordinary words like "seen",
            // "left", "covered", "prefix" fire AI rewrites while typing.
            triggerSet.add(withQuestion)
            if (lower != noPrefix) triggerSet.add(lower) // keep custom prefixes like "/sig"
        }

        // Standard defaults
        val standardTriggers = listOf("?fix", "?imp", "?opt", "?polish", "?human", "?undo", "?formal", "?short")
        register("?fix", "Fix grammar, spelling, typos, and punctuation errors. Maintain the original sentence structure and tone as closely as possible without rewriting it completely. Output ONLY the final corrected text without quotes, introductions, or filler.")
        register("?imp", "Rewrite the text to significantly improve clarity, flow, coherence, and vocabulary. Elevate the writing to be smoother and more engaging while strictly preserving the original meaning and core tone. Output ONLY the final improved text without quotes, introductions, or filler.")
        register("?opt", "Rewrite the provided text into a clear, concise, and highly effective AI prompt. Improve directness and precision without adding unnecessary length, complex frameworks, or extra fluff. Ensure the original intent is preserved but optimized for the best possible AI response. Output ONLY the final text without quotes, introductions, or filler.")
        register("?polish", "Make the writing smoother and more professional without changing the intended message. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.")
        register("?human", "Rewrite the text to sound naturally human, casual, and authentic. Eliminate all robotic AI clichés, unnecessary filler phrases, and repetitive structures. Output ONLY the final humanized text without quotes, introductions, or filler.")
        register("?formal", "Rewrite in a formal, professional tone while preserving the original meaning. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.")
        register("?short", "Rewrite to be more concise while preserving all important information, tone, intent, and key details. Do not omit essential context. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.")
        register("?undo", "Undo the previous text change.")
        register("?op", "Rewrite the provided text into a clear, concise, and highly effective AI prompt. Improve directness and precision without adding unnecessary length, complex frameworks, or extra fluff. Ensure the original intent is preserved but optimized for the best possible AI response. Output ONLY the final text without quotes, introductions, or filler.")
        register("?hum", "Rewrite the text to sound naturally human, casual, and authentic. Eliminate all robotic AI clichés, unnecessary filler phrases, and repetitive structures. Output ONLY the final humanized text without quotes, introductions, or filler.")

        // 1. Built-in AiCommand enum triggers
        for (cmd in AiCommand.entries) {
            register(cmd.trigger, cmd.instruction)
        }

        // 2. Direct load from TextFix_commands.json asset
        try {
            val jsonString: String = assets.open("TextFix_commands.json").bufferedReader().use { it.readText() }
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val trigger = obj.getString("trigger").trim()
                val prompt = obj.getString("prompt").trim()
                val isAi = obj.optString("type", "AI").equals("AI", ignoreCase = true)
                register(trigger, prompt, isAi = isAi)
            }
            Log.d(TAG, "Loaded commands from JSON asset: ${commandMap.size}")
        } catch (e: Exception) {
            Log.w(TAG, "Could not load TextFix_commands.json asset", e)
        }

        // Combine standard triggers + dynamic triggers sorted by length descending
        registeredTriggers.clear()
        registeredTriggers.addAll((standardTriggers + triggerSet).distinct().sortedByDescending { it.length })

        // 3. User-customized snippets/commands from Room DB
        thread(start = true) {
            try {
                val app: SwiftSlateApp? = application as? SwiftSlateApp
                val snippets: List<SnippetEntity>? = runBlocking {
                    app?.container?.snippetRepository?.getAllSnippets()
                }
                snippets?.forEach { snippet ->
                    register(snippet.trigger, snippet.body, isAi = snippet.isAi)
                }
                registeredTriggers.clear()
                registeredTriggers.addAll((standardTriggers + triggerSet).distinct().sortedByDescending { it.length })
                Log.d(TAG, "Total registered triggers: ${registeredTriggers.size}")
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading snippets from DB", e)
            }
        }
    }

    private fun loadBlacklist() {
        thread(start = true) {
            try {
                val app: SwiftSlateApp? = application as? SwiftSlateApp
                val packages: List<String>? = runBlocking {
                    app?.container?.blacklistRepository?.getAllPackageNames()
                }
                if (packages != null) {
                    synchronized(blacklistedPackages) {
                        blacklistedPackages.clear()
                        blacklistedPackages.addAll(packages)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading blacklist", e)
            }
        }
    }

    private fun isBlacklisted(packageName: String): Boolean {
        return synchronized(blacklistedPackages) {
            packageName in blacklistedPackages
        }
    }

    fun refreshCommands() {
        loadRegisteredCommands()
    }

    fun refreshBlacklist() {
        loadBlacklist()
    }
}
