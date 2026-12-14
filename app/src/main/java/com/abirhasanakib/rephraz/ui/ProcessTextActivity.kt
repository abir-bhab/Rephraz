// app/src/main/java/com/abirhasanakib/rephraz/ui/ProcessTextActivity.kt
package com.abirhasanakib.rephraz.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.abirhasanakib.rephraz.RephrazApp
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.engine.UserMessages
import com.abirhasanakib.rephraz.service.CommandRegistry
import com.abirhasanakib.rephraz.service.TriggerEngine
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
 * Wired to the exact same Room-backed [CommandRegistry] as [com.abirhasanakib.rephraz.service.TextReplaceService]
 * so visible commands, custom commands, and visible short aliases work identically and
 * deleted built-ins never resurrect.
 */
class ProcessTextActivity : Activity() {

    internal data class ResolvedProcessCommand(
        val trigger: String,
        val instruction: String,
        val matchedTrigger: String = trigger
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

        val container = (application as? RephrazApp)?.container
        if (container == null) {
            Toast.makeText(this, UserMessages.UNEXPECTED, Toast.LENGTH_LONG).show()
            setResult(RESULT_CANCELED)
            finish()
            return
        }

        // Check if the text is read-only (non-editable field)
        val isReadOnly = intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
        val activePrefix = container.modelPreferences.getTriggerPrefix()
        val trimmedSelected = TriggerEngine.normalizeInput(selectedText)

        // Launch the AI transformation using the exact same Room-backed registry as TextReplaceService
        val scope = CoroutineScope(Dispatchers.Main + Job())
        processingScope = scope

        scope.launch {
            try {
                val registry = withContext(Dispatchers.IO) {
                    DatabaseSeeder.seedCommandsIfNeeded(
                        context = applicationContext,
                        snippetDao = container.database.snippetDao(),
                        activePrefix = activePrefix,
                        onTriggerRenamesApplied = { renames ->
                            container.engineStateRepository.rekeyCommandTriggers(renames)
                            container.modelPreferences.rekeyCommandOverrides(renames)
                        }
                    )
                    val snippets = container.snippetRepository.getAllSnippets()
                    CommandRegistry.fromDatabaseSnippets(snippets, activePrefix)
                }

                val detectedCommand = resolveTrailingCommand(trimmedSelected, registry)
                val payloadText = if (detectedCommand != null) {
                    TriggerEngine.extractPayload(trimmedSelected, detectedCommand.matchedTrigger)
                } else {
                    trimmedSelected
                }

                if (payloadText.isBlank()) {
                    val emptyMessage = detectedCommand?.let { UserMessages.emptyTriggerPayload(it.matchedTrigger) }
                        ?: "No text to transform"
                    Toast.makeText(this@ProcessTextActivity, emptyMessage, Toast.LENGTH_SHORT).show()
                    setResult(RESULT_CANCELED)
                    return@launch
                }

                Toast.makeText(this@ProcessTextActivity, "Transforming text…", Toast.LENGTH_SHORT).show()

                val effectiveCommand = detectedCommand ?: ResolvedProcessCommand(
                    trigger = "${activePrefix}fix",
                    instruction = AiCommand.FIX.instruction
                )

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
                                "Rephraz Result",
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

    override fun onDestroy() {
        super.onDestroy()
        processingScope?.cancel()
        processingScope = null
    }

    companion object {
        /**
         * Detect if [text] ends with an AI command trigger (including any visible short alias
         * or dynamic `<activePrefix>translate:<lang>`) registered in [registry].
         * Returns the canonical trigger for History/counts/model pins alongside [matchedTrigger]
         * for stripping the suffix from [text].
         */
        internal fun resolveTrailingCommand(
            text: String,
            registry: CommandRegistry
        ): ResolvedProcessCommand? {
            val clean = TriggerEngine.normalizeInput(text)
            if (clean.isEmpty()) return null
            val prefix = registry.activePrefix
            val matched = TriggerEngine.matchSuffixTrigger(clean, registry.sortedTriggers, prefix)
                ?: return null
            if (TriggerEngine.isLocalTrigger(matched, prefix)) return null
            if (registry.getStaticSnippet(matched) != null) return null

            val canonical = registry.canonicalTrigger(matched)
            val instruction = registry.getInstruction(matched)
            return ResolvedProcessCommand(
                trigger = canonical,
                instruction = instruction,
                matchedTrigger = matched
            )
        }

        /**
         * Pure-JVM helper backed by the default visible [AiCommand] catalog (one trigger per command,
         * no aliases or hidden triggers).
         */
        internal fun resolveTrailingCommand(
            text: String,
            activePrefix: String
        ): ResolvedProcessCommand? {
            val prefix = activePrefix.trim().lowercase().ifEmpty { TriggerEngine.DEFAULT_PREFIX }
            val builder = CommandRegistry.Builder(prefix)
            for (cmd in AiCommand.entries) {
                builder.register(
                    rawTrigger = cmd.trigger,
                    bodyOrInstruction = cmd.instruction,
                    isAi = true,
                    isBuiltInAi = true
                )
            }
            return resolveTrailingCommand(text, builder.build())
        }
    }
}
