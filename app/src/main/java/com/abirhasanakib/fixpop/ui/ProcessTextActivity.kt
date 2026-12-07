// app/src/main/java/com/abirhasanakib/fixpop/ui/ProcessTextActivity.kt
package com.abirhasanakib.fixpop.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.data.network.AiCommand
import com.abirhasanakib.fixpop.data.network.AiResult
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
 * 3. Sends the text to AiProviderClient with the ?fix command (default)
 * 4. Returns the transformed text via setResult() with EXTRA_PROCESS_TEXT
 * 5. The calling app receives the replacement text automatically
 *
 * The activity uses a translucent theme and shows only a Toast to indicate
 * processing, keeping the UX completely non-intrusive.
 */
class ProcessTextActivity : Activity() {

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

        // Check if the text is read-only (non-editable field)
        val isReadOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)

        Toast.makeText(this, "Transforming text…", Toast.LENGTH_SHORT).show()

        // Determine the AI command from the text itself or default to ?fix
        val trimmedSelected = selectedText.trimEnd()
        val command = detectTrailingCommand(trimmedSelected)
        val payloadText = if (command != null) {
            trimmedSelected.substring(
                0,
                trimmedSelected.length - command.trigger.length
            ).trimEnd()
        } else {
            trimmedSelected
        }

        if (payloadText.isBlank()) {
            Toast.makeText(this, "No text to transform", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        val effectiveCommand = command ?: AiCommand.FIX

        // Launch the AI transformation
        val scope = CoroutineScope(Dispatchers.Main + Job())
        processingScope = scope

        scope.launch {
            try {
                val container = (application as FixPopApp).container
                val result = container.aiProviderClient.transform(payloadText, effectiveCommand)

                when (result) {
                    is AiResult.Success -> {
                        container.engineStateRepository.recordSuccessfulReplacement(
                            trigger = effectiveCommand.trigger,
                            packageName = callingPackage ?: "process_text",
                            originalText = payloadText,
                            resultText = result.text,
                            modelUsed = result.modelUsed,
                            providerUsed = result.providerUsed
                        )
                        val switchNotice = com.abirhasanakib.fixpop.engine.UserMessages.forAiResult(result)
                        if (!isReadOnly) {
                            // Return transformed text to the calling app
                            val resultIntent = Intent().apply {
                                putExtra(Intent.EXTRA_PROCESS_TEXT, result.text)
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
                                result.text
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
                                com.abirhasanakib.fixpop.engine.UserMessages.forError(result),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                        setResult(RESULT_CANCELED)
                    }

                    is AiResult.NoKeysConfigured -> {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(
                                this@ProcessTextActivity,
                                com.abirhasanakib.fixpop.engine.UserMessages.NO_API_KEY,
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
                        com.abirhasanakib.fixpop.engine.UserMessages.UNEXPECTED,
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
     * Detect if the selected text ends with a known AI command trigger.
     * e.g., "Some text ?formal" → returns AiCommand.FORMAL
     *
     * This allows users to append a trigger to their selection before
     * invoking PROCESS_TEXT to control which transformation is applied.
     * If no trigger is detected, the default ?fix is used.
     */
    private fun detectTrailingCommand(text: String): AiCommand? {
        val trimmed = text.trimEnd()
        val lastSpace = trimmed.lastIndexOf(' ')
        if (lastSpace < 0) {
            // Entire text might be a trigger — but that makes no sense for transformation
            return null
        }
        val lastWord = trimmed.substring(lastSpace + 1)
        return AiCommand.fromTrigger(lastWord)
    }

    override fun onDestroy() {
        super.onDestroy()
        processingScope?.cancel()
        processingScope = null
    }
}
