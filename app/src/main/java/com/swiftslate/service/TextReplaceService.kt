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
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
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
    private var isSelfModifying: Boolean = false

    @Volatile
    private var isAiInFlight: Boolean = false

    private val typedBuffer: StringBuilder = StringBuilder()
    private var typedText: String = ""

    private val registeredCommands: ConcurrentHashMap<String, String> = ConcurrentHashMap()
    private val blacklistedPackages: MutableSet<String> = mutableSetOf()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadRegisteredCommands()
        loadBlacklist()
        Log.i(TAG, "TextReplaceService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return

        // 3. Bulletproof Re-Entrancy Guard:
        if (isSelfModifying || isAiInFlight) return

        val packageName: String = event.packageName?.toString() ?: ""
        if (packageName.isNotEmpty() && isBlacklisted(packageName)) return
        if (packageName == applicationContext.packageName) return

        val node: AccessibilityNodeInfo = event.source ?: return
        if (node.isPassword) {
            node.recycle()
            return
        }

        val rawText: String = node.text?.toString() ?: run {
            node.recycle()
            return
        }
        if (rawText.isBlank()) {
            node.recycle()
            return
        }

        // Keystroke tracking
        typedText = rawText
        typedBuffer.clear()
        typedBuffer.append(rawText)

        // 2. Audit Command Execution & Dynamic Matching:
        val trimmed: String = rawText.trimEnd()
        val match: Pair<String, String>? = findRegisteredTrigger(trimmed)
        if (match == null) {
            node.recycle()
            return
        }

        val matchedTrigger: String = match.first
        val commandPrompt: String = match.second

        // 2. Calculate the text to process by stripping ONLY the matched trigger from the end
        val originalText: String = rawText
        val cleanedText: String = originalText.removeSuffix(matchedTrigger).trim()

        // 4. Reset keystroke buffer immediately so edits do not re-fire old triggers
        typedBuffer.clear()
        typedText = ""

        // 1. Never Clear Text Ahead of Time: Keep original text visible on screen while API is in-flight
        isAiInFlight = true
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, "TextFix: Rewriting...", Toast.LENGTH_SHORT).show()
        }

        // Execute transformation in background and perform atomic in-place replacement
        executeAiTransformation(node, matchedTrigger, commandPrompt, cleanedText)
    }

    private fun executeAiTransformation(
        node: AccessibilityNodeInfo,
        trigger: String,
        commandPrompt: String,
        promptText: String
    ) {
        thread(start = true) {
            try {
                val apiKey: String = getApiKey()
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key=$apiKey")
                val conn: HttpURLConnection = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 15000
                conn.readTimeout = 20000

                val fullPrompt: String = if (commandPrompt.isNotBlank()) {
                    "$commandPrompt:\n\n$promptText"
                } else {
                    promptText
                }

                val escapedPrompt: String = fullPrompt
                    .replace("\\", "\\\\")
                    .replace("\"", "\\\"")
                    .replace("\n", "\\n")
                    .replace("\r", "\\r")
                    .replace("\t", "\\t")

                val body: String = "{\"contents\":[{\"parts\":[{\"text\":\"$escapedPrompt\"}]}]}"

                conn.outputStream.use { os ->
                    os.write(body.toByteArray(Charsets.UTF_8))
                }

                val responseCode: Int = conn.responseCode
                if (responseCode == 200) {
                    val responseText: String = conn.inputStream.bufferedReader().use { it.readText() }
                    if (responseText.isNotBlank()) {
                        val responseJson = JSONObject(responseText)
                        val candidates = responseJson.optJSONArray("candidates")
                        val candidate = candidates?.optJSONObject(0)
                        val content = candidate?.optJSONObject("content")
                        val parts = content?.optJSONArray("parts")
                        val aiResultText: String = parts?.optJSONObject(0)?.optString("text")?.trim() ?: ""

                        if (aiResultText.isNotEmpty()) {
                            // 2 & 3. Atomic One-Step In-Place Replacement on Main Thread
                            Handler(Looper.getMainLooper()).post {
                                isSelfModifying = true
                                val targetNode: AccessibilityNodeInfo? =
                                    rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
                                val args: Bundle = Bundle().apply {
                                    putCharSequence(
                                        AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                        aiResultText.trim()
                                    )
                                }
                                val replaced: Boolean =
                                    targetNode?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true

                                // Resilient clipboard fallback if ACTION_SET_TEXT returned false or targetNode was null
                                if (!replaced) {
                                    try {
                                        val clipboard: ClipboardManager =
                                            getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        clipboard.setPrimaryClip(ClipData.newPlainText("textfix", aiResultText.trim()))
                                        targetNode?.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                                    } catch (e: Exception) {
                                        Log.e(TAG, "Clipboard fallback failed", e)
                                    }
                                }

                                // 3. Reset the flag after a brief delay so the event loop finishes processing the change
                                Handler(Looper.getMainLooper()).postDelayed({
                                    isSelfModifying = false
                                }, 300)
                            }
                        }
                    }
                } else {
                    val errorText: String = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    Log.e(TAG, "Gemini API error ($responseCode) for trigger '$trigger': $errorText")
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(
                            applicationContext,
                            "TextFix API Error: $responseCode",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Request failed for trigger '$trigger'", e)
                Handler(Looper.getMainLooper()).post {
                    Toast.makeText(
                        applicationContext,
                        "TextFix Error: ${e.message}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                isAiInFlight = false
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

    private fun findRegisteredTrigger(text: String): Pair<String, String>? {
        var longestMatch: Pair<String, String>? = null
        for ((trigger: String, prompt: String) in registeredCommands) {
            if (text.endsWith(trigger, ignoreCase = true)) {
                val prefixLen: Int = text.length - trigger.length
                if (prefixLen == 0 || text[prefixLen - 1].isWhitespace()) {
                    if (longestMatch == null || trigger.length > longestMatch.first.length) {
                        longestMatch = Pair(trigger, prompt)
                    }
                }
            }
        }
        return longestMatch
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

    private fun loadRegisteredCommands() {
        registeredCommands.clear()

        // 1. Built-in enum commands
        for (cmd: AiCommand in AiCommand.entries) {
            val trigger: String = cmd.trigger
            val instruction: String = cmd.instruction
            registeredCommands[trigger.lowercase()] = instruction
            if (trigger.startsWith("?")) {
                registeredCommands["/" + trigger.substring(1).lowercase()] = instruction
            }
        }

        // 2. Direct load from TextFix_commands.json asset
        try {
            val jsonString: String = assets.open("TextFix_commands.json").bufferedReader().use { it.readText() }
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val trigger: String = obj.getString("trigger").trim()
                val prompt: String = obj.getString("prompt").trim()
                registeredCommands[trigger.lowercase()] = prompt
                if (trigger.startsWith("?")) {
                    registeredCommands["/" + trigger.substring(1).lowercase()] = prompt
                }
            }
            Log.d(TAG, "Loaded commands from JSON asset: ${registeredCommands.size}")
        } catch (e: Exception) {
            Log.w(TAG, "Could not load TextFix_commands.json asset", e)
        }

        // 3. User-customized snippets/commands from Room DB
        thread(start = true) {
            try {
                val app: SwiftSlateApp? = application as? SwiftSlateApp
                val snippets: List<SnippetEntity>? = runBlocking {
                    app?.container?.snippetRepository?.getAllSnippets()
                }
                snippets?.forEach { snippet: SnippetEntity ->
                    val trigger: String = snippet.trigger
                    val body: String = snippet.body
                    registeredCommands[trigger.lowercase()] = body
                    if (trigger.startsWith("?")) {
                        registeredCommands["/" + trigger.substring(1).lowercase()] = body
                    }
                }
                Log.d(TAG, "Total registered commands loaded: ${registeredCommands.size}")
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
