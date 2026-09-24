// app/src/main/java/com/swiftslate/service/TextReplaceService.kt
package com.swiftslate.service

import android.accessibilityservice.AccessibilityService
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.swiftslate.SwiftSlateApp
import com.swiftslate.data.network.AiCommand
import kotlinx.coroutines.runBlocking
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
    private var isSelfModifying = false

    private val registeredCommands = ConcurrentHashMap<String, String>()
    private val blacklistedPackages = mutableSetOf<String>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        loadRegisteredCommands()
        loadBlacklist()
        Log.i(TAG, "TextReplaceService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) return

        if (isSelfModifying) {
            isSelfModifying = false
            return
        }

        val packageName = event.packageName?.toString() ?: ""
        if (packageName.isNotEmpty() && isBlacklisted(packageName)) return
        if (packageName == applicationContext.packageName) return

        val node = event.source ?: return
        if (node.isPassword) return

        val rawText = node.text?.toString() ?: return
        if (rawText.isBlank()) return

        // 1. Clean, Single-Purpose Event Handler:
        // Check if text ends with a registered trigger (e.g., "?fix", "?imp", "?opt")
        val trimmed = rawText.trimEnd()
        val match = findRegisteredTrigger(trimmed) ?: return
        val trigger = match.first
        val commandPrompt = match.second

        val promptText = trimmed.removeSuffix(trigger).trim()

        // Clear the field immediately
        val emptyArgs = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
        }
        isSelfModifying = true
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, emptyArgs)

        // 2. Pure, Minimal REST Call:
        thread(start = true) {
            try {
                val apiKey = getApiKey()
                val url = URL("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key=$apiKey")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.doOutput = true
                conn.connectTimeout = 15000
                conn.readTimeout = 20000

                val contentText = "$commandPrompt:\n\n$promptText"
                val escapedPrompt = JSONObject.quote(contentText).let {
                    it.substring(1, it.length - 1)
                }
                val body = "{\"contents\":[{\"parts\":[{\"text\":\"$escapedPrompt\"}]}]}"

                conn.outputStream.use { os ->
                    os.write(body.toByteArray(Charsets.UTF_8))
                }

                val responseCode = conn.responseCode
                if (responseCode == 200) {
                    val responseText = conn.inputStream.bufferedReader().use { it.readText() }
                    val responseJson = JSONObject(responseText)
                    val aiResultText = responseJson
                        .getJSONArray("candidates")
                        .getJSONObject(0)
                        .getJSONObject("content")
                        .getJSONArray("parts")
                        .getJSONObject(0)
                        .getString("text")

                    // 3. Direct Text Insertion:
                    Handler(Looper.getMainLooper()).post {
                        isSelfModifying = true
                        val target = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: node
                        val insertArgs = Bundle().apply {
                            putCharSequence(
                                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                                aiResultText.trim()
                            )
                        }
                        target?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, insertArgs)
                    }
                } else {
                    val err = conn.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
                    Log.e(TAG, "Gemini API Error ($responseCode): $err")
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
        for ((trigger, prompt) in registeredCommands) {
            if (text.endsWith(trigger, ignoreCase = true)) {
                val prefixLen = text.length - trigger.length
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
            (application as? SwiftSlateApp)?.container?.apiKeyRepository?.getActiveKey()?.key?.takeIf { it.isNotBlank() }
                ?: DEFAULT_API_KEY
        } catch (e: Exception) {
            DEFAULT_API_KEY
        }
    }

    private fun loadRegisteredCommands() {
        registeredCommands.clear()
        for (cmd in AiCommand.entries) {
            val trigger = cmd.trigger
            val instruction = cmd.instruction
            registeredCommands[trigger.lowercase()] = instruction
            if (trigger.startsWith("?")) {
                registeredCommands["/" + trigger.substring(1).lowercase()] = instruction
            }
        }

        thread(start = true) {
            try {
                val app = application as? SwiftSlateApp
                val snippets = runBlocking {
                    app?.container?.snippetRepository?.getAllSnippets()
                }
                snippets?.forEach { snippet ->
                    val trigger = snippet.trigger
                    val body = snippet.body
                    registeredCommands[trigger.lowercase()] = body
                    if (trigger.startsWith("?")) {
                        registeredCommands["/" + trigger.substring(1).lowercase()] = body
                    }
                }
                Log.d(TAG, "Registered commands loaded: ${registeredCommands.size}")
            } catch (e: Exception) {
                Log.w(TAG, "Failed loading snippets from DB", e)
            }
        }
    }

    private fun loadBlacklist() {
        thread(start = true) {
            try {
                val app = application as? SwiftSlateApp
                val packages = runBlocking {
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
