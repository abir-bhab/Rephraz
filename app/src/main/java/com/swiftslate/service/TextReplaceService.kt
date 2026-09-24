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
import com.swiftslate.data.secure.KeyManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Lightweight, direct SwiftSlate text replacement AccessibilityService.
 */
class TextReplaceService : AccessibilityService() {

    companion object {
        private const val TAG = "TextReplaceService"
        private const val DEFAULT_API_KEY = "AIzaSyBpIgNpjcsL27jPXDxuS5wRtvNxO3Hzf9E"

        @Volatile
        var instance: TextReplaceService? = null
            private set
    }

    @Volatile
    private var isReplacing: Boolean = false

    private val commandMap: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    private val registeredTriggers: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    private val blacklistedPackages: MutableSet<String> = mutableSetOf()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadRegisteredCommands()
        loadBlacklist()
        Log.i(TAG, "TextReplaceService connected")
    }

    // 3. Event Extraction & Trigger Matching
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

        val node: AccessibilityNodeInfo = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: event.source
            ?: return

        if (node.isPassword) {
            node.recycle()
            return
        }

        val textSequence = node.text ?: return
        val text = textSequence.toString()
        if (text.isEmpty()) {
            node.recycle()
            return
        }

        // Match trigger even if Gboard appends a trailing space (e.g., "?opt " or "?opt")
        val trimmedEnd = text.trimEnd()
        val matchedTrigger = registeredTriggers.firstOrNull { trigger ->
            if (trimmedEnd.endsWith(trigger, ignoreCase = true)) {
                val prefixLen = trimmedEnd.length - trigger.length
                prefixLen == 0 || trimmedEnd[prefixLen - 1].isWhitespace()
            } else {
                false
            }
        } ?: return

        // Valid trigger detected -> execute immediately
        executeReplacement(node, text, matchedTrigger)
    }

    // 5. Direct Network & Safe In-Place Update
    private fun executeReplacement(node: AccessibilityNodeInfo, fullText: String, trigger: String) {
        val trimmedEnd = fullText.trimEnd()
        val promptText = if (trimmedEnd.endsWith(trigger, ignoreCase = true)) {
            trimmedEnd.substring(0, trimmedEnd.length - trigger.length).trim()
        } else {
            trimmedEnd.removeSuffix(trigger).trim()
        }

        if (promptText.isEmpty()) {
            node.recycle()
            return
        }

        isReplacing = true

        // Show immediate visual confirmation
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, "TextFix: Running $trigger...", Toast.LENGTH_SHORT).show()
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val apiKey: String = getApiKey()
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key=$apiKey")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    connectTimeout = 25000
                    readTimeout = 25000
                    doOutput = true
                }

                val commandInstruction = getInstructionForTrigger(trigger)
                val escaped = (commandInstruction + "\n\n" + promptText)
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "")
                    .replace("\t", "\\t")

                val jsonPayload = "{\"contents\":[{\"parts\":[{\"text\":\"$escaped\"}]}]}"
                conn.outputStream.use { it.write(jsonPayload.toByteArray(Charsets.UTF_8)) }

                val responseCode = conn.responseCode
                if (responseCode == 200) {
                    val respStr = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(respStr)
                    val result = json.getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")

                    Handler(Looper.getMainLooper()).post {
                        val target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
                        val bundle = Bundle().apply {
                            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, result.trim())
                        }
                        val replaced = target?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, bundle) == true

                        if (!replaced) {
                            try {
                                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                clipboard.setPrimaryClip(ClipData.newPlainText("textfix", result.trim()))
                                target?.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                            } catch (e: Exception) {
                                Log.e(TAG, "Clipboard fallback failed", e)
                            }
                        }
                    }
                } else {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: "HTTP $responseCode"
                    Log.e(TAG, "Gemini API Error ($responseCode) for trigger '$trigger': $err")
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(applicationContext, "API Error: $responseCode", Toast.LENGTH_LONG).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Execution error for trigger '$trigger'", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(applicationContext, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                Handler(Looper.getMainLooper()).postDelayed({ isReplacing = false }, 500)
            }
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "TextReplaceService interrupted")
    }

    override fun onDestroy() {
        super.onDestroy()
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

    private fun getApiKey(): String {
        return try {
            val app: SwiftSlateApp? = application as? SwiftSlateApp
            app?.container?.keyManager?.getNextKey(KeyManager.Provider.GEMINI)?.takeIf { it.isNotBlank() }
                ?: DEFAULT_API_KEY
        } catch (e: Exception) {
            DEFAULT_API_KEY
        }
    }

    // 4. Trigger List & JSON Seed Support
    private fun loadRegisteredCommands() {
        commandMap.clear()
        val triggerSet = mutableSetOf<String>()

        fun register(rawTrigger: String, instruction: String) {
            val clean = rawTrigger.trim()
            if (clean.isEmpty()) return
            val lower = clean.lowercase()
            val noPrefix = lower.trimStart('?', '/')
            val withQuestion = "?$noPrefix"

            commandMap[lower] = instruction
            commandMap[noPrefix] = instruction
            commandMap[withQuestion] = instruction

            // Strip leading question mark matching if user writes "?opt" vs "opt"
            triggerSet.add(withQuestion)
            triggerSet.add(noPrefix)
        }

        // Defaults
        register("?fix", "Fix grammar, spelling, typos, and punctuation errors. Maintain the original sentence structure and tone as closely as possible without rewriting it completely. Output ONLY the final corrected text without quotes, introductions, or filler.")
        register("?imp", "Rewrite the text to significantly improve clarity, flow, coherence, and vocabulary. Elevate the writing to be smoother and more engaging while strictly preserving the original meaning and core tone. Output ONLY the final improved text without quotes, introductions, or filler.")
        register("?opt", "Rewrite the provided text into a clear, concise, and highly effective AI prompt. Improve directness and precision without adding unnecessary length, complex frameworks, or extra fluff. Ensure the original intent is preserved but optimized for the best possible AI response. Output ONLY the final text without quotes, introductions, or filler.")
        register("?short", "Rewrite to be more concise while preserving all important information, tone, intent, and key details. Do not omit essential context. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.")
        register("?formal", "Rewrite in a formal, professional tone while preserving the original meaning. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.")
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
                register(trigger, prompt)
            }
            Log.d(TAG, "Loaded commands from JSON asset: ${commandMap.size}")
        } catch (e: Exception) {
            Log.w(TAG, "Could not load TextFix_commands.json asset", e)
        }

        // Update trigger list sorted by length descending so longer triggers match first
        registeredTriggers.clear()
        registeredTriggers.addAll(triggerSet.sortedByDescending { it.length })

        // 3. User-customized snippets/commands from Room DB
        thread(start = true) {
            try {
                val app: SwiftSlateApp? = application as? SwiftSlateApp
                val snippets: List<SnippetEntity>? = runBlocking {
                    app?.container?.snippetRepository?.getAllSnippets()
                }
                snippets?.forEach { snippet ->
                    register(snippet.trigger, snippet.body)
                }
                registeredTriggers.clear()
                registeredTriggers.addAll(triggerSet.sortedByDescending { it.length })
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

    fun refreshBlacklist() {
        loadBlacklist()
    }
}
