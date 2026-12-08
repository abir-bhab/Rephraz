// app/src/main/java/com/abirhasanakib/fixpop/ui/ProcessTextActivity.kt
package com.abirhasanakib.fixpop.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.AiResult
import com.abirhasanakib.fixpop.engine.UserMessages
import com.abirhasanakib.fixpop.service.TriggerEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Fallback Activity for the system text selection menu.
 *
 * Registered with intent-filter ACTION_PROCESS_TEXT, this activity appears
 * in the Android text selection popup (alongside Copy, Paste, etc.) as
 * "AI Transform". Users can select text in any app, tap the overflow menu,
 * and choose "AI Transform" to trigger the AI text transformation pipeline.
 *
 * This serves as a reliable fallback when:
 * - The AccessibilityService is disabled or blocked by the OS
 * - The user prefers explicit text selection over inline triggers
 * - The target app doesn't fire accessible text change events
 *
 * Flow:
 * 1. Receives selected text via EXTRA_PROCESS_TEXT
 * 2. Checks if EXTRA_PROCESS_TEXT_READONLY is true (can't replace)
 * 3. Sends the text to AiProviderClient with the trailing command or default `<prefix>fix`
 * 4. Returns the transformed text via setResult() with EXTRA_PROCESS_TEXT
 * 5. The calling app receives the replacement text automatically
 *
 * The activity uses a translucent theme and shows only a Toast to indicate
 * processing, keeping the UX completely non-intrusive.
 */
class ProcessTextActivity : Activity() {

    private data class ResolvedProcessCommand(
        val trigger: String,
        val instruction: String
    )

    private var processingScope: CoroutineScope? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleProcessTextIntent()
    }

    private fun handleProcessTextIntent() {
        // Validate intent
        if (intent?.action != Intent.ACTION_PROCESS_TEXT) {
            finish()
            return
        }

        // Extract the selected text
        val selectedText = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        if (selectedText.isNullOrBlank()) {
            Toast.makeText(this, "No text selected", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val container = (application as? FixPopApp)?.container
        if (container == null) {
            Toast.makeText(this, UserMessages.UNEXPECTED, Toast.LENGTH_LONG).show()
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        // Check if the text is read-only (non-editable field)
        val isReadOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        val activePrefix = container.modelPreferences.getTriggerPrefix()

        // Determine the AI command from the text itself or default to <prefix>fix
        val trimmedSelected = selectedText.trimEnd()
        val detectedCommand = detectTrailingCommand(trimmedSelected, activePrefix)
        val payloadText = if (detectedCommand != null) {
            trimmedSelected.substring(
                0,
                trimmedSelected.length - detectedCommand.trigger.length
            ).trimEnd()
        } else {
            trimmedSelected
        }

        if (payloadText.isBlank()) {
            val emptyMessage = detectedCommand?.let { UserMessages.emptyTriggerPayload(it.trigger) }
                ?: "No text to transform"
            Toast.makeText(this, emptyMessage, Toast.LENGTH_SHORT).show()
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        Toast.makeText(this, "Transforming text…", Toast.LENGTH_SHORT).show()

        val effectiveCommand = detectedCommand ?: ResolvedProcessCommand(
            trigger = "${activePrefix}fix",
            instruction = AiCommand.FIX.instruction
        )

        // Launch the AI transformation
        val scope = CoroutineScope(Dispatchers.Main + Job())
        processingScope = scope

        scope.launch {
            try {
                val result = container.aiProviderClient.transform(
                    text = payloadText,
                    instruction = effectiveCommand.instruction,
                    trigger = effectiveCommand.trigger
                )

                when (result) {
                    is AiResult.Success -> {
                        val newText = result.text.trim()
                        if (newText.isEmpty()) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    this@ProcessTextActivity,
                                    UserMessages.EMPTY_RESPONSE,
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                            setResult(RESULT_CANCELED)
                            return@launch
                        }

                        if (TriggerEngine.normalizeForCompare(newText) == TriggerEngine.normalizeForCompare(payloadText)) {
                            if (detectedCommand != null && !isReadOnly) {
                                val resultIntent = Intent().apply {
                                    putExtra(Intent.EXTRA_PROCESS_TEXT, payloadText)
                                }
                                setResult(RESULT_OK, resultIntent)
                            } else {
                                setResult(RESULT_CANCELED)
                            }
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    this@ProcessTextActivity,
                                    UserMessages.ALREADY_LOOKS_GOOD,
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                            return@launch
                        }

                        container.engineStateRepository.recordSuccessfulReplacement(
                            trigger = effectiveCommand.trigger,
                            packageName = callingPackage ?: "process_text",
                            originalText = payloadText,
                            resultText = newText,
                            modelUsed = result.modelUsed,
                            providerUsed = result.providerUsed
                        )
                        val switchNotice = UserMessages.forAiResult(result)
                        if (!isReadOnly) {
                            // Return transformed text to the calling app
                            val resultIntent = Intent().apply {
                                putExtra(Intent.EXTRA_PROCESS_TEXT, newText)
                            }
                            setResult(RESULT_OK, resultIntent)
                            if (switchNotice != null) {
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        this@ProcessTextActivity,
                                        switchNotice,
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        } else {
                            // Can't replace — copy to clipboard as fallback
                            val clipboard = getSystemService(CLIPBOARD_SERVICE)
                                as android.content.ClipboardManager
                            val clip = android.content.ClipData.newPlainText(
                                "FixPop Result",
                                newText
                            )
                            clipboard.setPrimaryClip(clip)

                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    this@ProcessTextActivity,
                                    switchNotice ?: "Result copied to clipboard",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }

                    is AiResult.Error -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@ProcessTextActivity,
                                UserMessages.forError(result),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        setResult(RESULT_CANCELED)
                    }

                    is AiResult.NoKeysConfigured -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@ProcessTextActivity,
                                UserMessages.NO_API_KEY,
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        setResult(RESULT_CANCELED)
                    }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@ProcessTextActivity,
                        UserMessages.UNEXPECTED,
                        Toast.LENGTH_LONG
                    ).show()
                }
                setResult(RESULT_CANCELED)
            } finally {
                finish()
            }
        }
    }

    /**
     * Detect if the selected text ends with a known AI command trigger or dynamic
     * `<activePrefix>translate:<lang>` trigger using the active [activePrefix].
     * e.g., "Some text ?formal" or "Some text !translate:es"
     */
    private fun detectTrailingCommand(
        text: String,
        activePrefix: String
    ): ResolvedProcessCommand? {
        val trimmed = text.trimEnd()
        val lastSpace = trimmed.indexOfLast { it.isWhitespace() }
        if (lastSpace < 0) {
            return null
        }
        val lastWord = trimmed.substring(lastSpace + 1)
        val prefix = activePrefix.trim().ifEmpty { TriggerEngine.DEFAULT_PREFIX }
        if (!lastWord.startsWith(prefix, ignoreCase = true)) {
            return null
        }
        val bare = TriggerEngine.stripPrefix(lastWord, prefix)
        if (bare.isEmpty()) return null

        AiCommand.resolveDynamicTranslationCommand(bare, prefix)?.let { dynamicCmd ->
            return ResolvedProcessCommand(
                trigger = lastWord,
                instruction = TriggerEngine.sanitizePrompt(dynamicCmd.instruction)
            )
        }

        val command = AiCommand.fromTrigger(bare) ?: return null
        return ResolvedProcessCommand(
            trigger = lastWord,
            instruction = TriggerEngine.sanitizePrompt(command.instruction)
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        processingScope?.cancel()
        processingScope = null
    }
}
