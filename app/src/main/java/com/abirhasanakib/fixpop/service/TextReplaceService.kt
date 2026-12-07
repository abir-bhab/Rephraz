// app/src/main/java/com/abirhasanakib/fixpop/service/TextReplaceService.kt
package com.abirhasanakib.fixpop.service

import android.accessibilityservice.AccessibilityService
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.TextTransformClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicInteger

/**
 * Resilient AccessibilityService for system-wide inline FixPop replacements.
 *
 * Delegates trigger matching, single-flight locking, watchdog self-healing, bounded timeouts,
 * pre-write verification, and undo/redo/cut execution to [ReplacementCoordinator].
 */
class TextReplaceService : AccessibilityService() {

    companion object {
        private const val TAG = "TextReplaceService"
        private const val CONTENT_CHANGED_MIN_INTERVAL_MS = 120L
        private const val CLIPBOARD_RESTORE_DELAY_MS = 450L

        @Volatile
        var instance: TextReplaceService? = null
            private set

        @Volatile
        private var testClientOverride: TextTransformClient? = null

        @Volatile
        private var allowSelfPackageForTesting: Boolean = false

        @VisibleForTesting
        fun setClientOverrideForTesting(client: TextTransformClient?) {
            testClientOverride = client
        }

        @VisibleForTesting
        fun clearClientOverrideForTesting() {
            testClientOverride = null
        }

        @VisibleForTesting
        fun setAllowSelfPackageForTesting(allow: Boolean) {
            allowSelfPackageForTesting = allow
        }

        private val SYSTEM_NOISE_PACKAGES = setOf(
            "com.android.systemui",
            "com.miui.home",
            "com.miui.securitycenter",
            "com.xiaomi.misettings",
            "android"
        )
    }

    private var serviceScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var coordinator: ReplacementCoordinator

    private val blacklistedPackages: MutableSet<String> = mutableSetOf()
    private val commandLoadGeneration = AtomicInteger(0)

    @Volatile
    private var lastLoggedTraceKey: String = ""

    @Volatile
    private var lastContentEventMs: Long = 0L

    private var activeToast: Toast? = null

    @VisibleForTesting
    fun getCoordinatorForTesting(): ReplacementCoordinator = coordinator

    @VisibleForTesting
    fun isReplacingForTesting(): Boolean = ::coordinator.isInitialized && coordinator.isReplacing

    override fun onCreate() {
        super.onCreate()
        if (!serviceScope.isActive) {
            serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
        coordinator = createCoordinator()
        ServiceDiagnostics.log("CREATED", "SDK=${Build.VERSION.SDK_INT}")
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!serviceScope.isActive) {
            serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            coordinator = createCoordinator()
        } else if (!::coordinator.isInitialized) {
            coordinator = createCoordinator()
        }
        coordinator.resetTransientState("onServiceConnected")
        lastLoggedTraceKey = ""
        lastContentEventMs = 0L
        instance = this
        (application as? FixPopApp)?.container?.engineStateRepository?.updateServiceRunning(true)
        ServiceDiagnostics.log("CONNECTED", "SDK=${Build.VERSION.SDK_INT}")
        updateProviderDiagnostics()
        loadRegisteredCommands()
        loadBlacklist()
        Log.i(TAG, "TextReplaceService connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::coordinator.isInitialized) return

        val eventType = event.eventType
        if (eventType != AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED &&
            eventType != AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED &&
            eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) {
            return
        }

        val eventPackageName: String = event.packageName?.toString() ?: ""
        if (!allowSelfPackageForTesting && eventPackageName == applicationContext.packageName) return

        // Throttle noisy TYPE_WINDOW_CONTENT_CHANGED events and drop known system/launcher churn
        // before walking all interactive windows on the main thread.
        if (eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
            if (eventPackageName in SYSTEM_NOISE_PACKAGES) return
            val nowMs = SystemClock.elapsedRealtime()
            if (nowMs - lastContentEventMs < CONTENT_CHANGED_MIN_INTERVAL_MS) return
            lastContentEventMs = nowMs
        }

        val focusedNode: AccessibilityNodeInfo = resolveTargetNode(event) ?: run {
            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                ServiceDiagnostics.logTrace("SKIP no-node pkg=$eventPackageName")
            }
            return
        }

        try {
            // Ensure fresh node text from the accessibility tree (avoids MIUI/WhatsApp stale cache).
            runCatching { focusedNode.refresh() }

            val packageName: String = focusedNode.packageName?.toString()?.takeIf { it.isNotEmpty() }
                ?: eventPackageName
            if (!allowSelfPackageForTesting && packageName == applicationContext.packageName) return
            if (packageName.isNotEmpty() && isBlacklisted(packageName)) {
                return
            }

            if (focusedNode.isPassword) {
                return
            }

            if (!isEditableNode(focusedNode)) {
                return
            }

            val isShowingHint = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && focusedNode.isShowingHintText
            val rawNodeText: CharSequence? = if (isShowingHint) "" else focusedNode.text
            val nodeText: CharSequence? = rawNodeText?.takeIf { it.isNotEmpty() }
            val eventText: CharSequence? = event.text?.takeIf { it.isNotEmpty() }?.joinToString("")

            // Prefer event.text on TYPE_VIEW_TEXT_CHANGED (always fresh for the EditText).
            // On selection / window-content events, the refreshed nodeText is authoritative:
            // never fall back to stale event.text when the live node has text or is showing hint.
            val candidates: List<CharSequence?> =
                if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) {
                    listOf(eventText, nodeText)
                } else {
                    when {
                        isShowingHint -> return
                        rawNodeText != null -> listOf(nodeText)
                        else -> listOf(eventText)
                    }
                }

            val primaryClean = candidates.firstNotNullOfOrNull { raw ->
                raw?.let { TriggerEngine.normalizeInput(it) }?.takeIf { it.isNotEmpty() }
            } ?: return

            if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
                eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED
            ) {
                val tail = primaryClean.takeLast(18)
                val key = "$packageName|$tail"
                if (key != lastLoggedTraceKey) {
                    lastLoggedTraceKey = key
                    val typeTag = if (eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED) "TXT" else "SEL"
                    ServiceDiagnostics.logTrace("$typeTag pkg=$packageName len=${primaryClean.length} tail=\"$tail\"")
                }
            }

            val port = AccessibilityTextFieldPort(
                expectedPackage = packageName,
                fallbackNode = AccessibilityNodeInfo.obtain(focusedNode)
            )
            val dispatched = coordinator.onTextCandidates(candidates, port)
            if (!dispatched) {
                port.releaseFallbackNode()
            }
        } finally {
            recycleSafely(focusedNode)
        }
    }

    override fun onInterrupt() {
        Log.w(TAG, "TextReplaceService interrupted")
        if (::coordinator.isInitialized) {
            coordinator.resetTransientState("onInterrupt")
        }
        ServiceDiagnostics.log("INTERRUPTED", "reset transient locks")
    }

    override fun onUnbind(intent: Intent?): Boolean {
        Log.w(TAG, "TextReplaceService unbound by OS")
        if (::coordinator.isInitialized) {
            coordinator.resetTransientState("onUnbind")
        }
        if (instance === this) {
            instance = null
        }
        (application as? FixPopApp)?.container?.engineStateRepository?.updateServiceRunning(false)
        ServiceDiagnostics.log("UNBOUND", "OS unbound service")
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::coordinator.isInitialized) {
            coordinator.resetTransientState("onDestroy")
        }
        serviceScope.cancel()
        if (instance === this) {
            instance = null
        }
        (application as? FixPopApp)?.container?.engineStateRepository?.updateServiceRunning(false)
        ServiceDiagnostics.log("DESTROYED", "service destroyed")
        Log.i(TAG, "TextReplaceService destroyed")
    }

    private fun createCoordinator(): ReplacementCoordinator =
        ReplacementCoordinator(
            scope = serviceScope,
            clientProvider = { resolveActiveClient() },
            clockMs = { SystemClock.elapsedRealtime() },
            mainDispatcher = Dispatchers.Main.immediate,
            onReplacementSuccess = { trigger, pkg, original, result, modelUsed, providerUsed ->
                (application as? FixPopApp)?.container?.engineStateRepository?.recordSuccessfulReplacement(
                    trigger = trigger,
                    packageName = pkg,
                    originalText = original,
                    resultText = result,
                    modelUsed = modelUsed,
                    providerUsed = providerUsed
                )
            }
        )

    private fun resolveActiveClient(): TextTransformClient? {
        testClientOverride?.let { return it }
        return (application as? FixPopApp)?.container?.aiProviderClient
    }

    private fun updateProviderDiagnostics() {
        val container = (application as? FixPopApp)?.container ?: return
        val summary = container.keyManager.formatProviderDiagnosticsSummary()
        ServiceDiagnostics.updateHealth { it.copy(providerSummary = summary) }
    }

    /**
     * Resolve the editable input node for [event].
     * Strictly requires an editable node (never returns message bubbles, labels, or suggestion chips).
     */
    private fun resolveTargetNode(event: AccessibilityEvent): AccessibilityNodeInfo? {
        val isDirectTextEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED

        if (isDirectTextEvent) {
            val source = event.source
            if (source != null) {
                if (isEditableNode(source)) {
                    return source
                }
                recycleSafely(source)
            }
        }

        return findFocusedEditableNode()
    }

    /**
     * Locate the currently focused editable input node across [rootInActiveWindow] and all
     * interactive application windows (critical on Xiaomi/HyperOS + Gboard where
     * `rootInActiveWindow` can point to the IME window instead of the host app).
     */
    private fun findFocusedEditableNode(preferredPackage: String? = null): AccessibilityNodeInfo? {
        val activeRoot = rootInActiveWindow
        if (activeRoot != null) {
            val activeFocused = activeRoot.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            recycleSafely(activeRoot)
            if (activeFocused != null) {
                if (isEditableNode(activeFocused) && matchesPackageIfSpecified(activeFocused, preferredPackage)) {
                    return activeFocused
                }
                recycleSafely(activeFocused)
            }
        }

        try {
            val allWindows = windows ?: emptyList()
            val ordered = allWindows.sortedBy {
                if (it.type == AccessibilityWindowInfo.TYPE_APPLICATION) 0 else 1
            }
            for (window in ordered) {
                val root = window.root ?: continue
                val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                recycleSafely(root)
                if (focused != null) {
                    if (isEditableNode(focused) && matchesPackageIfSpecified(focused, preferredPackage)) {
                        return focused
                    }
                    recycleSafely(focused)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Window search for FOCUS_INPUT failed", e)
        }

        return null
    }

    private fun isEditableNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isEditable) return true
        val cls = node.className?.toString() ?: return false
        return cls.contains("EditText", ignoreCase = true)
    }

    private fun matchesPackageIfSpecified(node: AccessibilityNodeInfo, expectedPackage: String?): Boolean {
        if (expectedPackage.isNullOrEmpty()) return true
        val nodePkg = node.packageName?.toString()
        return nodePkg.isNullOrEmpty() || nodePkg == expectedPackage
    }

    private fun recycleSafely(node: AccessibilityNodeInfo?) {
        if (node == null) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }

    private fun showToastOnMain(message: String, longDuration: Boolean) {
        mainHandler.post {
            activeToast?.cancel()
            val duration = if (longDuration) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
            activeToast = Toast.makeText(applicationContext, message, duration).also { it.show() }
        }
    }

    /**
     * Live [TextFieldPort] backed by Android's AccessibilityNodeInfo + ClipboardManager.
     */
    private inner class AccessibilityTextFieldPort(
        private val expectedPackage: String,
        private var fallbackNode: AccessibilityNodeInfo?
    ) : TextFieldPort {

        override val packageName: String = expectedPackage

        fun releaseFallbackNode() {
            val node = fallbackNode
            fallbackNode = null
            recycleSafely(node)
        }

        private fun acquireFreshTarget(): Pair<AccessibilityNodeInfo, Boolean>? {
            val fresh = findFocusedEditableNode(preferredPackage = expectedPackage)
            if (fresh != null) {
                runCatching { fresh.refresh() }
                return fresh to true
            }
            val fallback = fallbackNode ?: return null
            runCatching { fallback.refresh() }
            if (!isEditableNode(fallback) || !matchesPackageIfSpecified(fallback, expectedPackage)) {
                return null
            }
            return fallback to false
        }

        override fun readCurrentTextIfSameTarget(): CharSequence? {
            val (target, shouldRecycle) = acquireFreshTarget() ?: return null
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && target.isShowingHintText) {
                    ""
                } else {
                    target.text
                }
            } finally {
                if (shouldRecycle) recycleSafely(target)
            }
        }

        override fun setTextAndMoveCursorToEnd(newText: String): Boolean {
            val (target, shouldRecycle) = acquireFreshTarget() ?: return false
            return try {
                val args = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, newText)
                }
                val replaced = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
                if (replaced) {
                    moveCursorToEnd(target, newText.length)
                }
                replaced
            } catch (e: Exception) {
                ServiceDiagnostics.log("SET_TEXT_ERR", "${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, "ACTION_SET_TEXT failed", e)
                false
            } finally {
                if (shouldRecycle) recycleSafely(target)
            }
        }

        override fun replaceViaClipboardFallback(newText: String): Boolean {
            val (target, shouldRecycle) = acquireFreshTarget() ?: return false
            return try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val previousClip: ClipData? = runCatching {
                    if (clipboard.hasPrimaryClip()) clipboard.primaryClip else null
                }.getOrNull()

                // Select all existing text first so ACTION_PASTE replaces instead of appending.
                val currentLen = target.text?.length ?: 0
                if (currentLen > 0) {
                    val selectAllArgs = Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, currentLen)
                    }
                    target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selectAllArgs)
                }

                clipboard.setPrimaryClip(ClipData.newPlainText("fixpop", newText))
                val pasted = target.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                if (pasted) {
                    moveCursorToEnd(target, newText.length)
                }

                // Restore prior clipboard text after target app finishes reading paste payload.
                if (previousClip != null) {
                    mainHandler.postDelayed({
                        runCatching { clipboard.setPrimaryClip(previousClip) }
                    }, CLIPBOARD_RESTORE_DELAY_MS)
                }
                pasted
            } catch (e: Exception) {
                ServiceDiagnostics.log("PASTE_ERR", "${e.javaClass.simpleName}: ${e.message}")
                Log.e(TAG, "Clipboard fallback failed", e)
                false
            } finally {
                if (shouldRecycle) recycleSafely(target)
            }
        }

        override fun copyToClipboard(label: String, text: String): Boolean {
            return try {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                true
            } catch (e: Exception) {
                Log.e(TAG, "copyToClipboard failed", e)
                false
            }
        }

        override fun showToast(message: String, longDuration: Boolean) {
            showToastOnMain(message, longDuration)
        }

        override fun onComplete() {
            releaseFallbackNode()
        }

        private fun moveCursorToEnd(target: AccessibilityNodeInfo, endIndex: Int) {
            val selArgs = Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, endIndex)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, endIndex)
            }
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }
    }

    /**
     * Build an immutable [CommandRegistry] snapshot from built-in defaults, [AiCommand],
     * `FixPop_commands.json`, and Room DB user snippets, then swap atomically.
     */
    private fun loadRegisteredCommands() {
        val generation = commandLoadGeneration.incrementAndGet()
        val baseBuilder = buildBaseCommandRegistryBuilder()
        val baseSnapshot = baseBuilder.build()

        if (::coordinator.isInitialized) {
            coordinator.updateRegistry(baseSnapshot)
        }
        ServiceDiagnostics.log(
            "COMMANDS_READY",
            "total=${baseSnapshot.sortedTriggers.size} ai=${baseSnapshot.aiTriggerCount} static=${baseSnapshot.staticTriggerCount}"
        )

        // Overlay user-customized snippets/commands from Room DB asynchronously and swap atomically.
        serviceScope.launch {
            try {
                val app: FixPopApp? = application as? FixPopApp
                val snippets: List<SnippetEntity>? =
                    app?.container?.snippetRepository?.getAllSnippets()

                if (commandLoadGeneration.get() != generation) return@launch

                val mergedBuilder = buildBaseCommandRegistryBuilder()
                snippets?.forEach { snippet ->
                    mergedBuilder.register(
                        rawTrigger = snippet.trigger,
                        bodyOrInstruction = snippet.body,
                        isAi = snippet.isAi,
                        fromDatabase = true
                    )
                }
                val mergedSnapshot = mergedBuilder.build()

                if (commandLoadGeneration.get() == generation && ::coordinator.isInitialized) {
                    coordinator.updateRegistry(mergedSnapshot)
                    ServiceDiagnostics.log(
                        "DB_SYNCED",
                        "total=${mergedSnapshot.sortedTriggers.size} ai=${mergedSnapshot.aiTriggerCount} static=${mergedSnapshot.staticTriggerCount}"
                    )
                }
            } catch (e: Exception) {
                ServiceDiagnostics.log("DB_ERR", "${e.javaClass.simpleName}: ${e.message?.take(60)}")
                Log.w(TAG, "Failed loading snippets from DB", e)
            }
        }
    }

    private fun buildBaseCommandRegistryBuilder(): CommandRegistry.Builder {
        val builder = CommandRegistry.Builder()

        // Local built-in commands (?undo, ?redo, ?cut)
        builder.registerLocalTriggers("?undo", "/undo", "?redo", "/redo", "?cut", "/cut")

        // Short aliases & standard defaults
        builder.register(
            "?short",
            "Rewrite to be more concise while preserving all important information, tone, intent, and key details. Do not omit essential context. Output ONLY the final text. Do not include explanations, notes, introductions, markdown, quotation marks, or code fences unless explicitly requested.",
            isAi = true,
            isBuiltInAi = true
        )
        builder.register(
            "?op",
            "Rewrite the provided text into a clear, concise, and highly effective AI prompt. Improve directness and precision without adding unnecessary length, complex frameworks, or extra fluff. Ensure the original intent is preserved but optimized for the best possible AI response. Output ONLY the final text without quotes, introductions, or filler.",
            isAi = true,
            isBuiltInAi = true
        )
        builder.register(
            "?hum",
            "Rewrite the text to sound naturally human, casual, and authentic. Eliminate all robotic AI clichés, unnecessary filler phrases, and repetitive structures. Output ONLY the final humanized text without quotes, introductions, or filler.",
            isAi = true,
            isBuiltInAi = true
        )

        // 1. Built-in AiCommand enum triggers
        for (cmd in AiCommand.entries) {
            builder.register(cmd.trigger, cmd.instruction, isAi = true, isBuiltInAi = true)
        }

        // 2. Direct load from FixPop_commands.json asset
        try {
            val jsonString: String = assets.open("FixPop_commands.json").bufferedReader().use { it.readText() }
            val jsonArray = JSONArray(jsonString)
            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val trigger = obj.getString("trigger").trim()
                val prompt = obj.getString("prompt").trim()
                val isAi = obj.optString("type", "AI").equals("AI", ignoreCase = true)
                builder.register(trigger, prompt, isAi = isAi, isBuiltInAi = isAi)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not load FixPop_commands.json asset", e)
        }

        return builder
    }

    private fun loadBlacklist() {
        serviceScope.launch {
            try {
                val app: FixPopApp? = application as? FixPopApp
                val packages: List<String>? =
                    app?.container?.blacklistRepository?.getAllPackageNames()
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
        updateProviderDiagnostics()
        loadRegisteredCommands()
    }

    fun refreshBlacklist() {
        loadBlacklist()
    }
}
