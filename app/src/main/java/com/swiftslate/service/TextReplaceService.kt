// app/src/main/java/com/swiftslate/service/TextReplaceService.kt
package com.swiftslate.service

import android.accessibilityservice.AccessibilityService
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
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
import kotlinx.coroutines.withContext
import java.util.regex.Pattern

/**
 * Core AccessibilityService that monitors text input fields across all apps,
 * detects trigger commands (e.g., ?fix, ?sig), and replaces them in-place
 * with either offline snippets or AI-generated text.
 *
 * Lifecycle:
 * - [onServiceConnected]: Initialize dependencies, load blacklist into memory
 * - [onAccessibilityEvent]: Process text change/selection events
 * - [onUnbind] / [onDestroy]: Clean up coroutines, overlay, and resources
 *
 * Security:
 * - Ignores password input fields (TYPE_TEXT_VARIATION_PASSWORD, etc.)
 * - Ignores packages in the user's blacklist
 * - Never stores or transmits raw user input beyond the triggered command text
 */
class TextReplaceService : AccessibilityService() {

    companion object {
        private const val TAG = "TextReplaceService"

        /**
         * Static reference to the running service instance.
         * Used by the UI to call [refreshBlacklist] and check service status.
         * This is the standard Android pattern for communicating with an
         * AccessibilityService, since they cannot be bound to.
         */
        @Volatile
        var instance: TextReplaceService? = null
            private set

        /**
         * Regex pattern to detect trigger commands at the end of text.
         *
         * Matches: whitespace (or start of string) followed by ? or / prefix,
         * then alphanumeric characters, underscores, colons, or hyphens.
         * Must be at the absolute end of the string.
         *
         * Group 1 captures the full trigger including prefix (e.g., "?fix", "/email").
         *
         * Examples that match:
         *   "Hello world ?fix"       → group(1) = "?fix"
         *   "?sig"                   → group(1) = "?sig"
         *   "Please review this /formal" → group(1) = "/formal"
         *   "Dear team ?email"       → group(1) = "?email"
         *
         * Examples that do NOT match:
         *   "What? is this"          → no match (not at end)
         *   "test"                   → no match (no prefix)
         */
        private val TRIGGER_PATTERN: Pattern =
            Pattern.compile("(?:\\s|^)([\\?/][a-zA-Z0-9_:\\-]+)$")

        /**
         * The undo trigger. Not part of AiCommand or snippets —
         * handled as a special case before any other processing.
         */
        private const val UNDO_TRIGGER = "?undo"

        /**
         * Maximum number of undo states to cache across different packages.
         * LRU eviction ensures memory stays bounded even if the user switches
         * between many apps.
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
         * The service must never process text from these fields.
         */
        private val PASSWORD_INPUT_TYPES = setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_NUMBER_VARIATION_PASSWORD
        )

        /**
         * Input type mask to extract the variation bits.
         */
        private const val INPUT_TYPE_VARIATION_MASK = 0x00000FF0
    }

    // ──────────────────────────────────────────────
    // Dependencies (initialized in onServiceConnected)
    // ──────────────────────────────────────────────

    private lateinit var serviceScope: CoroutineScope

    /**
     * In-memory set of blacklisted package names for O(1) hot-path checks.
     * Loaded from Room on service start, refreshed when the user modifies
     * the blacklist from the UI.
     */
    private val blacklistedPackages = mutableSetOf<String>()

    /**
     * LRU cache storing the last replaced text per package name.
     * Key = package name, Value = the full text before replacement.
     * Enables the ?undo command to revert the last transformation.
     */
    private val undoCache = LruCache<String, String>(UNDO_CACHE_SIZE)

    /**
     * Guard flag to prevent re-triggering when we set text via ACTION_SET_TEXT.
     * When we replace text in a field, Android fires another TEXT_CHANGED event
     * for our own change — this flag suppresses processing that echo event.
     */
    @Volatile
    private var selfTriggeredChange = false

    /**
     * Tracks the currently active AI processing job per package name
     * to prevent duplicate concurrent requests for the same field.
     */
    private val activeAiJobs = mutableMapOf<String, Job>()

    // ──────────────────────────────────────────────
    // Overlay State
    // ──────────────────────────────────────────────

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

        // Only process text change events
        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
        ) {
            return
        }

        // Suppress echo from our own ACTION_SET_TEXT calls
        if (selfTriggeredChange) {
            selfTriggeredChange = false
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
     *
     * Order of operations:
     * 1. Security checks (password field, blacklist)
     * 2. Extract text from the node
     * 3. Run trigger regex
     * 4. Route to undo / snippet / AI handler
     */
    private fun processNode(node: AccessibilityNodeInfo, event: AccessibilityEvent) {
        // ── Security Check: Password fields ──
        if (isPasswordField(node)) {
            return
        }

        // ── Security Check: Blacklisted package ──
        val packageName = event.packageName?.toString() ?: return
        if (isBlacklisted(packageName)) {
            return
        }

        // Ignore events from our own app
        if (packageName == applicationContext.packageName) {
            return
        }

        // ── Extract current text ──
        val currentText = node.text?.toString() ?: return
        if (currentText.isBlank()) return

        // ── Regex: Detect trigger at end of text ──
        val matcher = TRIGGER_PATTERN.matcher(currentText)
        if (!matcher.find()) return

        val trigger = matcher.group(1) ?: return
        val triggerStart = matcher.start(1)

        // Payload is everything before the trigger (excluding the whitespace separator)
        // For "Hello world ?fix":
        //   triggerStart points to '?' -> payload = "Hello world"
        val payloadText = currentText.substring(0, triggerStart).trimEnd()

        Log.d(TAG, "Trigger detected: '$trigger' in package: $packageName")

        // ── Route: ?undo ──
        if (trigger.equals(UNDO_TRIGGER, ignoreCase = true)) {
            handleUndo(node, packageName)
            return
        }

        // ── Route: Offline Snippet ──
        // Check Room DB for a user-defined snippet matching this trigger.
        // This runs synchronously (blocking) because the AccessibilityService
        // event callback must complete before the node is invalidated.
        // Room internally dispatches to its IO executor, and snippet lookups
        // are O(1) via the unique index, so this blocks for < 1ms typically.
        val container = (application as SwiftSlateApp).container
        val snippet = runBlocking(Dispatchers.IO) {
            try {
                container.snippetRepository.findByTrigger(trigger)
            } catch (e: Exception) {
                Log.e(TAG, "Snippet lookup failed", e)
                null
            }
        }

        if (snippet != null) {
            Log.d(TAG, "Snippet match: '${snippet.trigger}' -> replacing")
            // For snippets: the replacement is the snippet body.
            // The payload text is discarded — the snippet fully replaces
            // the trigger (and only the trigger).
            // But if the user typed "Hello ?sig", we want "Hello <snippet body>".
            val replacementText = if (payloadText.isNotEmpty()) {
                "$payloadText ${snippet.body}"
            } else {
                snippet.body
            }
            cacheAndReplace(node, packageName, currentText, replacementText)
            return
        }

        // ── Route: AI Command ──
        val aiCommand = AiCommand.fromTrigger(trigger)
        if (aiCommand != null) {
            Log.d(TAG, "AI command match: '${aiCommand.trigger}' -> launching")
            handleAiCommand(node, packageName, currentText, payloadText, aiCommand)
            return
        }

        // No match — trigger is neither a snippet nor an AI command.
        // Silently ignore; the user may be typing a URL or code.
        Log.d(TAG, "Unknown trigger '$trigger' — ignoring")
    }

    // ──────────────────────────────────────────────
    // Security Checks
    // ──────────────────────────────────────────────

    /**
     * Check if the given node is a password input field.
     *
     * Checks both the node's inputType property and the isPassword flag.
     * Covers standard password fields, visible password fields, web password
     * fields, and numeric PIN fields.
     */
    private fun isPasswordField(node: AccessibilityNodeInfo): Boolean {
        // Check the isPassword flag (most reliable)
        if (node.isPassword) return true

        // Check input type variations as a fallback
        val inputType = node.inputType
        if (inputType != 0) {
            val variation = inputType and INPUT_TYPE_VARIATION_MASK
            if (variation in PASSWORD_INPUT_TYPES) return true
        }

        return false
    }

    /**
     * Check if a package name is in the user's blacklist.
     * Uses the in-memory set for O(1) lookups on the hot path.
     */
    private fun isBlacklisted(packageName: String): Boolean {
        return synchronized(blacklistedPackages) {
            packageName in blacklistedPackages
        }
    }

    // ──────────────────────────────────────────────
    // Text Replacement
    // ──────────────────────────────────────────────

    /**
     * Cache the current text for undo, then perform the in-place replacement.
     *
     * @param node The text field node to update
     * @param packageName The source app's package (for undo cache key)
     * @param originalText The full original text (cached for undo)
     * @param replacementText The new text to set in the field
     */
    private fun cacheAndReplace(
        node: AccessibilityNodeInfo,
        packageName: String,
        originalText: String,
        replacementText: String
    ) {
        // Cache original text for ?undo
        undoCache.put(packageName, originalText)

        // Perform the replacement
        replaceText(node, replacementText)
    }

    /**
     * Execute ACTION_SET_TEXT on the given node.
     *
     * Sets the [selfTriggeredChange] flag before performing the action
     * to suppress the echo TEXT_CHANGED event that Android will fire.
     *
     * @param node The accessibility node to update
     * @param newText The replacement text
     */
    private fun replaceText(node: AccessibilityNodeInfo, newText: String) {
        try {
            selfTriggeredChange = true

            val arguments = Bundle().apply {
                putCharSequence(
                    AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    newText
                )
            }

            val success = node.performAction(
                AccessibilityNodeInfo.ACTION_SET_TEXT,
                arguments
            )

            if (success) {
                Log.d(TAG, "Text replaced successfully (${newText.length} chars)")
            } else {
                Log.w(TAG, "ACTION_SET_TEXT returned false — node may not be editable")
                selfTriggeredChange = false
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to replace text", e)
            selfTriggeredChange = false
        }
    }

    // ──────────────────────────────────────────────
    // Undo Handler
    // ──────────────────────────────────────────────

    /**
     * Handle the ?undo command.
     *
     * Retrieves the last cached text for this package from the LRU cache
     * and restores it. The undo itself is also cached, enabling redo
     * (typing ?undo again swaps between the two states).
     */
    private fun handleUndo(node: AccessibilityNodeInfo, packageName: String) {
        val cachedText = undoCache.get(packageName)
        if (cachedText == null) {
            Log.d(TAG, "No undo state available for $packageName")
            return
        }

        val currentText = node.text?.toString() ?: return

        // Cache current text so ?undo can toggle back and forth
        undoCache.put(packageName, currentText)

        // Restore the cached state (removing the "?undo" trigger text)
        replaceText(node, cachedText)
        Log.d(TAG, "Undo performed for $packageName")
    }

    // ──────────────────────────────────────────────
    // AI Command Handler
    // ──────────────────────────────────────────────

    /**
     * Handle an AI transformation command.
     *
     * 1. Immediately replace the field text with just the payload (removing the trigger)
     *    to give visual feedback that the command was recognized
     * 2. Show the pulsing overlay dot to indicate processing
     * 3. Launch a coroutine to call the AI provider
     * 4. On response, replace the field text with the AI result
     * 5. Remove the overlay
     *
     * If the payload is empty (user typed just "?fix" with no preceding text),
     * the AI call is skipped — there's nothing to transform.
     */
    private fun handleAiCommand(
        node: AccessibilityNodeInfo,
        packageName: String,
        fullOriginalText: String,
        payloadText: String,
        command: AiCommand
    ) {
        if (payloadText.isBlank()) {
            Log.d(TAG, "Empty payload for AI command '${command.trigger}' — skipping")
            // Remove the trigger text from the field to avoid confusion
            replaceText(node, "")
            return
        }

        // Cancel any existing AI job for this package to prevent stacking
        activeAiJobs[packageName]?.cancel()

        // Cache original text for undo before any modification
        undoCache.put(packageName, fullOriginalText)

        // Immediately strip the trigger from the visible text
        // so the user sees "Processing..." state with their payload only
        replaceText(node, payloadText)

        // Show processing overlay
        showOverlay()

        // Launch the AI request in a coroutine
        val job = serviceScope.launch {
            try {
                val container = (application as SwiftSlateApp).container
                val result = container.aiProviderClient.transform(payloadText, command)

                withContext(Dispatchers.Main) {
                    removeOverlay()

                    when (result) {
                        is AiResult.Success -> {
                            // Find the currently focused editable node to set the result.
                            // The original `node` reference may have been recycled or
                            // invalidated during the async API call, so we must find
                            // the active input field fresh.
                            val activeNode = findFocusedEditableNode()
                            if (activeNode != null) {
                                try {
                                    replaceText(activeNode, result.text)
                                    Log.d(TAG, "AI result applied (${result.text.length} chars)")
                                } finally {
                                    activeNode.recycle()
                                }
                            } else {
                                Log.w(TAG, "No focused editable node found after AI response")
                            }
                        }

                        is AiResult.Error -> {
                            Log.e(TAG, "AI error: ${result.message} (code=${result.code})")
                            // Leave the payload text in place — don't disrupt the user
                        }

                        is AiResult.NoKeysConfigured -> {
                            Log.w(TAG, "No API keys configured for active provider")
                            // Leave the payload text in place
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "AI command coroutine failed", e)
                withContext(Dispatchers.Main) {
                    removeOverlay()
                }
            } finally {
                activeAiJobs.remove(packageName)
            }
        }

        activeAiJobs[packageName] = job
    }

    /**
     * Find the currently focused editable text node in the active window.
     *
     * After an async AI call completes, the original node reference is stale.
     * This method traverses the current window to find the input field that
     * has focus, so we can inject the AI result.
     *
     * @return The focused editable node (caller must recycle), or null if not found
     */
    private fun findFocusedEditableNode(): AccessibilityNodeInfo? {
        val rootNode = rootInActiveWindow ?: return null
        return try {
            val focusedNode = rootNode.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            if (focusedNode != null && focusedNode.isEditable) {
                focusedNode
            } else {
                focusedNode?.recycle()
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to find focused editable node", e)
            null
        } finally {
            rootNode.recycle()
        }
    }

    // ──────────────────────────────────────────────
    // WindowManager Overlay (Processing Indicator)
    // ──────────────────────────────────────────────

    /**
     * Show a small pulsing dot overlay in the top-right corner of the screen
     * to indicate an AI request is in flight.
     *
     * The overlay is:
     * - Non-intrusive: 24px dot, not blocking any input
     * - Non-focusable and non-touchable: passes through all touch events
     * - Pulsing animation: alpha oscillates 0.3 → 1.0 for visibility
     *
     * Fails gracefully if SYSTEM_ALERT_WINDOW permission is not granted.
     */
    private fun showOverlay() {
        // Check overlay permission
        if (!Settings.canDrawOverlays(this)) {
            Log.w(TAG, "Overlay permission not granted — skipping indicator")
            return
        }

        // Remove existing overlay if present (shouldn't happen, but defensive)
        removeOverlay()

        try {
            // Create the dot view
            val dotView = View(this).apply {
                val dot = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.parseColor("#4FC3F7")) // Material Light Blue 300
                    setSize(OVERLAY_DOT_SIZE_PX, OVERLAY_DOT_SIZE_PX)
                }
                background = dot
            }

            // Configure window layout parameters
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
                y = OVERLAY_MARGIN_PX * 3 // Below status bar area
            }

            // Add the view to the window
            windowManager?.addView(dotView, layoutParams)
            overlayDotView = dotView

            // Start pulsing animation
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
            // Non-fatal — the AI request still proceeds without visual indicator
        }
    }

    /**
     * Remove the pulsing dot overlay and clean up animation resources.
     * Safe to call multiple times or when no overlay is shown.
     */
    private fun removeOverlay() {
        try {
            overlayAnimator?.cancel()
            overlayAnimator = null

            overlayDotView?.let { view ->
                windowManager?.removeView(view)
            }
            overlayDotView = null
        } catch (e: Exception) {
            // View might have already been removed or window manager invalidated
            Log.w(TAG, "Error removing overlay (non-fatal)", e)
            overlayDotView = null
            overlayAnimator = null
        }
    }

    // ──────────────────────────────────────────────
    // Public API for UI ↔ Service Communication
    // ──────────────────────────────────────────────

    /**
     * Refresh the in-memory blacklist from Room.
     * Called by the UI (via a broadcast or direct reference) when the user
     * modifies the blacklist settings.
     */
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
