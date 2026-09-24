// app/src/main/java/com/swiftslate/service/TextReplaceService.kt
package com.swiftslate.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.util.LruCache
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.widget.Toast
import com.swiftslate.SwiftSlateApp
import com.swiftslate.data.network.AiCommand
import com.swiftslate.data.network.AiResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.regex.Pattern

/**
 * Core AccessibilityService that monitors text input fields across all apps,
 * detects trigger commands (e.g., ?fix, ?sig, ?undo, ?cut), and executes
 * native clipboard/edit actions, offline snippets, or AI-powered transformations.
 */
class TextReplaceService : AccessibilityService() {

    companion object {
        private const val TAG = "TextReplaceService"

        @Volatile
        var instance: TextReplaceService? = null
            private set

        /**
         * Regex pattern to detect trigger commands at the end of text (with optional prefix and optional trailing spaces).
         * Supports both prefixed ("?fix", "/fix") and unprefixed ("fix", "opt", "imp") trigger formats.
         */
        private val TRIGGER_PATTERN: Pattern =
            Pattern.compile("(?:\\s|^)([\\?/]?[a-zA-Z0-9_:\\-]+)\\s*$")

        /**
         * Maximum number of undo states to cache across different packages.
         */
        private const val UNDO_CACHE_SIZE = 20

        /**
         * Size of the pulsing overlay dot in pixels.
         */
        private const val OVERLAY_DOT_SIZE_PX = 24

        /**
         * Margin from screen edge for the overlay dot.
         */
        private const val OVERLAY_MARGIN_PX = 32

        /**
         * Input type masks for password fields.
         */
        private val PASSWORD_INPUT_TYPES = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )

        private const val INPUT_TYPE_VARIATION_MASK = 0x00000FF0

        /**
         * Android Accessibility Action IDs for Undo and Redo.
         */
        private const val ACTION_UNDO_ID = 0x00100000
        private const val ACTION_REDO_ID = 0x00200000
    }

    // ──────────────────────────────────────────────
    // Dependencies & State
    // ──────────────────────────────────────────────

    private lateinit var serviceScope: CoroutineScope
    private val blacklistedPackages = mutableSetOf<String>()
    private val undoCache = LruCache<String, String>(UNDO_CACHE_SIZE)

    @Volatile
    private var isSelfModifying = false
    private val typedBuffer = StringBuilder()
    private var typedText = ""
    private val activeAiJobs = mutableMapOf<String, Job>()

    // Overlay State
    private var windowManager: WindowManager? = null
    private var overlayDotView: View? = null
    private var overlayAnimator: ObjectAnimator? = null

    // ──────────────────────────────────────────────
    // Service Lifecycle
    // ──────────────────────────────────────────────

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        Log.i(TAG, "Service connected")

        // Configure runtime AccessibilityServiceInfo flags
        try {
            val info = serviceInfo ?: AccessibilityServiceInfo()
            info.flags = info.flags or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            info.feedbackType = info.feedbackType or AccessibilityServiceInfo.FEEDBACK_GENERIC
            info.eventTypes = AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED or AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
            serviceInfo = info
        } catch (e: Exception) {
            Log.e(TAG, "Failed to configure serviceInfo flags", e)
        }

        serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        // Load blacklisted packages into memory
        serviceScope.launch(Dispatchers.IO) {
            try {
                val container = (application as SwiftSlateApp).container
                val packages = container.blacklistRepository.getAllPackageNames()
                synchronized(blacklistedPackages) {
                    blacklistedPackages.clear()
                    blacklistedPackages.addAll(packages)
                }
                Log.d(TAG, "Loaded ${packages.size} blacklisted packages")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load blacklist", e)
            }
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.i(TAG, "Service unbound")
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        instance = null
        Log.i(TAG, "Service destroyed")
        cleanup()
    }

    private fun cleanup() {
        removeOverlay()
        activeAiJobs.values.forEach { it.cancel() }
        activeAiJobs.clear()
        if (::serviceScope.isInitialized) {
            serviceScope.cancel()
        }
    }

    // ──────────────────────────────────────────────
    // Accessibility Event Processing
    // ──────────────────────────────────────────────

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        ) {
            return
        }

        // Re-entrancy guard: ignore self-triggered accessibility echo events
        if (isSelfModifying) {
            isSelfModifying = false
            return
        }

        val source = event.source ?: return

        try {
            processNode(source, event)
        } finally {
            source.recycle()
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "Service interrupted")
        removeOverlay()
    }

    /**
     * Main processing pipeline for a text input node.
     */
    private fun processNode(node: AccessibilityNodeInfo, event: AccessibilityEvent) {
        if (isPasswordField(node)) return

        val packageName = event.packageName?.toString() ?: return
        if (isBlacklisted(packageName)) return
        if (packageName == applicationContext.packageName) return

        val currentText = node.text?.toString() ?: return
        if (currentText.isBlank()) return

        typedText = currentText
        typedBuffer.setLength(0)
        typedBuffer.append(currentText)

        val matcher = TRIGGER_PATTERN.matcher(currentText)
        if (!matcher.find()) return

        val trigger = matcher.group(1) ?: return
        val triggerStart = matcher.start(1)
        val payloadText = currentText.substring(0, triggerStart).trimEnd()

        Log.d(TAG, "Trigger detected: '$trigger' in package: $packageName")

        // ── 1. Native Actions (Undo, Redo, Cut, Copy) ──
        if (handleNativeAction(node, packageName, currentText, payloadText, trigger)) {
            return
        }

        // ── 2. Room Database Lookup (Snippets & Seeded AI Commands) ──
        val container = (application as SwiftSlateApp).container
        val snippet = runBlocking(Dispatchers.IO) {
            try {
                container.snippetRepository.findMatchingTrigger(trigger)
            } catch (e: Exception) {
                Log.e(TAG, "Snippet lookup failed", e)
                null
            }
        }

        if (snippet != null) {
            if (snippet.isAi) {
                Log.d(TAG, "Database AI command match: '${snippet.trigger}' -> launching AI")
                handleAiTransform(packageName, currentText, payloadText, snippet.body)
            } else {
                Log.d(TAG, "Database static snippet match: '${snippet.trigger}' -> replacing")
                val replacementText = if (payloadText.isNotEmpty()) {
                    "$payloadText ${snippet.body}"
                } else {
                    snippet.body
                }
                cacheAndReplace(packageName, currentText, replacementText)
            }
            return
        }

        // ── 3. Built-in AI Command Fallback ──
        val aiCommand = AiCommand.fromTrigger(trigger)
        if (aiCommand != null) {
            Log.d(TAG, "Built-in AI command match: '${aiCommand.trigger}' -> launching AI")
            handleAiTransform(packageName, currentText, payloadText, aiCommand.instruction)
            return
        }

        Log.d(TAG, "Unknown trigger '$trigger' — ignoring")
    }

    // ──────────────────────────────────────────────
    // Native Actions (Undo / Redo / Cut / Copy)
    // ──────────────────────────────────────────────

    /**
     * Intercepts native command triggers before routing to AI or snippet engines.
     * Returns true if the trigger was handled as a native action.
     */
    private fun handleNativeAction(
        node: AccessibilityNodeInfo,
        packageName: String,
        currentText: String,
        payloadText: String,
        trigger: String
    ): Boolean {
        val lower = trigger.lowercase()

        when (lower) {
            "?undo", "/undo", "undo" -> {
                Log.d(TAG, "Executing native/cached undo")
                val nativeSuccess = try {
                    node.performAction(ACTION_UNDO_ID)
                } catch (e: Exception) {
                    false
                }

                if (!nativeSuccess) {
                    handleCachedUndo(packageName)
                }
                return true
            }

            "?redo", "/redo", "redo" -> {
                Log.d(TAG, "Executing native redo")
                try {
                    performReplacement(payloadText)
                    node.performAction(ACTION_REDO_ID)
                } catch (e: Exception) {
                    Log.e(TAG, "Redo action failed", e)
                }
                return true
            }

            "?cut", "/cut" -> {
                Log.d(TAG, "Executing native cut")
                try {
                    performReplacement(payloadText)
                    node.performAction(AccessibilityNodeInfo.ACTION_CUT)
                } catch (e: Exception) {
                    Log.e(TAG, "Cut action failed", e)
                }
                return true
            }

            "?copy", "/copy" -> {
                Log.d(TAG, "Executing native copy")
                try {
                    performReplacement(payloadText)
                    node.performAction(AccessibilityNodeInfo.ACTION_COPY)
                } catch (e: Exception) {
                    Log.e(TAG, "Copy action failed", e)
                }
                return true
            }
        }

        return false
    }

    private fun handleCachedUndo(packageName: String) {
        val cachedText = undoCache.get(packageName)
        if (cachedText == null) {
            Log.d(TAG, "No cached undo state for $packageName")
            return
        }

        val currentText = typedText
        undoCache.put(packageName, currentText)
        performReplacement(cachedText)
        Log.d(TAG, "Cached undo restored for $packageName")
    }

    // ──────────────────────────────────────────────
    // Security & Validation
    // ──────────────────────────────────────────────

    private fun isPasswordField(node: AccessibilityNodeInfo): Boolean {
        if (node.isPassword) return true
        val inputType = node.inputType
        if (inputType != 0) {
            val variation = inputType and INPUT_TYPE_VARIATION_MASK
            if (variation in PASSWORD_INPUT_TYPES) return true
        }
        return false
    }

    private fun isBlacklisted(packageName: String): Boolean {
        return synchronized(blacklistedPackages) {
            packageName in blacklistedPackages
        }
    }

    // ──────────────────────────────────────────────
    // Text Replacement Engine
    // ──────────────────────────────────────────────

    private fun cacheAndReplace(
        packageName: String,
        originalText: String,
        replacementText: String
    ) {
        undoCache.put(packageName, originalText)
        performReplacement(replacementText)
    }

    /**
     * Re-fetches the currently focused input node fresh from the active window
     * and performs replacement strictly on the main thread, with mandatory clipboard paste fallback.
     */
    private fun performReplacement(resultText: String): Boolean {
        isSelfModifying = true
        typedBuffer.clear()
        typedText = ""

        val targetNode = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)

        val args = Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                resultText
            )
        }

        val replaced = targetNode?.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) == true

        if (replaced) {
            Log.d(TAG, "ACTION_SET_TEXT succeeded (${resultText.length} chars)")
            targetNode?.recycle()
            return true
        }

        Log.w(TAG, "ACTION_SET_TEXT failed or targetNode null. Falling back to clipboard paste.")
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("textfix", resultText))
            val pasted = targetNode?.performAction(AccessibilityNodeInfo.ACTION_PASTE) == true
            if (pasted) {
                Log.d(TAG, "ACTION_PASTE fallback succeeded")
            } else {
                Log.w(TAG, "ACTION_PASTE fallback returned false. Text remains on clipboard.")
            }
            return pasted
        } catch (e: Exception) {
            Log.e(TAG, "Clipboard fallback failed", e)
            return false
        } finally {
            targetNode?.recycle()
        }
    }

    // ──────────────────────────────────────────────
    // AI Transformation Handler
    // ──────────────────────────────────────────────

    /**
     * Handles an AI transformation with custom or predefined instructions.
     */
    private fun handleAiTransform(
        packageName: String,
        fullOriginalText: String,
        payloadText: String,
        instruction: String
    ) {
        if (payloadText.isBlank()) {
            Log.d(TAG, "Empty payload for AI transformation — clearing trigger")
            performReplacement("")
            return
        }

        activeAiJobs[packageName]?.cancel()
        undoCache.put(packageName, fullOriginalText)

        // Strip ONLY the matched trigger suffix from the end of the text, leaving the full sentence intact
        performReplacement(payloadText)

        showOverlay()

        Handler(Looper.getMainLooper()).post {
            Toast.makeText(applicationContext, "TextFix: Processing...", Toast.LENGTH_SHORT).show()
        }

        val job = CoroutineScope(Dispatchers.IO + SupervisorJob()).launch {
            try {
                val container = (application as SwiftSlateApp).container
                val result = container.aiProviderClient.transform(payloadText, instruction)

                when (result) {
                    is AiResult.Success -> {
                        Handler(Looper.getMainLooper()).post {
                            removeOverlay()
                            performReplacement(result.text)
                            Log.d(TAG, "AI result applied (${result.text.length} chars)")
                        }
                    }

                    is AiResult.Error -> {
                        Log.e(TAG, "AI error: ${result.message} (code=${result.code})")
                        Handler(Looper.getMainLooper()).post {
                            removeOverlay()
                            Toast.makeText(
                                applicationContext,
                                "TextFix Error: ${result.message}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }

                    is AiResult.NoKeysConfigured -> {
                        Log.w(TAG, "No API keys configured for active provider")
                        Handler(Looper.getMainLooper()).post {
                            removeOverlay()
                            Toast.makeText(
                                applicationContext,
                                "TextFix Error: No API keys configured. Open app to add keys.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "AI transformation failed", e)
                Handler(Looper.getMainLooper()).post {
                    removeOverlay()
                    Toast.makeText(
                        applicationContext,
                        "TextFix Error: ${e.message}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                activeAiJobs.remove(packageName)
            }
        }

        activeAiJobs[packageName] = job
    }

    // ──────────────────────────────────────────────
    // WindowManager Overlay (Processing Indicator)
    // ──────────────────────────────────────────────

    private fun showOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission not granted — skipping indicator")
            return
        }

        removeOverlay()

        try {
            val dotView = View(this).apply {
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#4FC3F7"))
                    setSize(OVERLAY_DOT_SIZE_PX, OVERLAY_DOT_SIZE_PX)
                }
                background = dot
            }

            val layoutParams = WindowManager.LayoutParams().apply {
                width = OVERLAY_DOT_SIZE_PX
                height = OVERLAY_DOT_SIZE_PX
                type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                } else {
                    @Suppress("DEPRECATION")
                    WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY
                }
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                        WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                format = PixelFormat.TRANSLUCENT
                gravity = Gravity.TOP or Gravity.END
                x = OVERLAY_MARGIN_PX
                y = OVERLAY_MARGIN_PX * 3
            }

            windowManager?.addView(dotView, layoutParams)
            overlayDotView = dotView

            val animator = ObjectAnimator.ofFloat(dotView, View.ALPHA, 0.3f, 1.0f).apply {
                duration = 600
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = AccelerateDecelerateInterpolator()
                start()
            }
            overlayAnimator = animator

            Log.d(TAG, "Overlay indicator shown")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to show overlay", e)
        }
    }

    private fun removeOverlay() {
        try {
            overlayAnimator?.cancel()
            overlayAnimator = null

            overlayDotView?.let { view ->
                try {
                    windowManager?.removeView(view)
                } catch (e: Exception) {
                    Log.w(TAG, "Error in windowManager.removeView", e)
                }
            }
            overlayDotView = null
        } catch (e: Exception) {
            Log.w(TAG, "Error removing overlay", e)
            overlayDotView = null
            overlayAnimator = null
        }
    }

    // ──────────────────────────────────────────────
    // Public API
    // ──────────────────────────────────────────────

    fun refreshBlacklist() {
        if (!::serviceScope.isInitialized) return

        serviceScope.launch(Dispatchers.IO) {
            try {
                val container = (application as SwiftSlateApp).container
                val packages = container.blacklistRepository.getAllPackageNames()
                synchronized(blacklistedPackages) {
                    blacklistedPackages.clear()
                    blacklistedPackages.addAll(packages)
                }
                Log.d(TAG, "Blacklist refreshed: ${packages.size} packages")
            } catch (e: Exception) {
                Log.e(TAG, "Failed to refresh blacklist", e)
            }
        }
    }
}
