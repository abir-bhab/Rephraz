// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/KeysScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.KeyManagerViewModel
import kotlinx.coroutines.delay

private const val OPENAI_CLOUD_BASE_URL = "https://api.openai.com/v1"

/**
 * The four AI providers supported by the engine (Google Gemini, Groq, OpenAI, Ollama).
 */
private enum class ProviderOption(
    val label: String,
    val engineProvider: Provider,
    val defaultBaseUrl: String?,
    val portalUrl: String,
    val portalLabel: String,
    val keyPlaceholder: String
) {
    GEMINI(
        label = "Google Gemini",
        engineProvider = Provider.GEMINI,
        defaultBaseUrl = null,
        portalUrl = "https://aistudio.google.com/apikey",
        portalLabel = "Get your free API key",
        keyPlaceholder = "Paste your key here"
    ),
    GROQ(
        label = "Groq",
        engineProvider = Provider.GROQ,
        defaultBaseUrl = null,
        portalUrl = "https://console.groq.com/keys",
        portalLabel = "Get your free API key",
        keyPlaceholder = "Paste your key here"
    ),
    OPENAI(
        label = "OpenAI",
        engineProvider = Provider.OPENAI,
        defaultBaseUrl = OPENAI_CLOUD_BASE_URL,
        portalUrl = "https://platform.openai.com/api-keys",
        portalLabel = "Get your free API key",
        keyPlaceholder = "Paste your key here"
    ),
    OLLAMA(
        label = "Ollama",
        engineProvider = Provider.OPENAI,
        defaultBaseUrl = KeyManager.DEFAULT_OLLAMA_URL,
        portalUrl = "https://ollama.com",
        portalLabel = "Learn about Ollama",
        keyPlaceholder = "Paste your key here"
    )
}

private data class SavedKeyEntry(
    val id: String,
    val providerOption: ProviderOption,
    val rawKey: String,
    val maskedKey: String
)

/**
 * Rephraz API Keys screen matching final screens 16 (Saved), 17 (Empty), and 18 (Invalid).
 *
 * - Slim Add Key panel (Provider dropdown, API Key input with inline error, portal link + Add Key pill).
 * - Live key validation runs before saving; invalid/no-credit/offline keys are never saved.
 * - Compact divided Saved Keys list with no section heading, no status badges, and Replace | Delete actions.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun KeysScreen(
    viewModel: KeyManagerViewModel
) {
    val keysState by viewModel.keysState.collectAsStateWithLifecycle()
    val formState by viewModel.formState.collectAsStateWithLifecycle()
    val isValidatingKey by viewModel.isValidatingKey.collectAsStateWithLifecycle()
    val replaceError by viewModel.replaceError.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current

    var selectedOptionName by rememberSaveable {
        mutableStateOf(
            initialProviderOption(
                provider = formState.selectedProvider,
                baseUrl = formState.customBaseUrl
            ).name
        )
    }
    val selectedOption = remember(selectedOptionName) {
        ProviderOption.entries.find { it.name == selectedOptionName } ?: ProviderOption.GEMINI
    }

    var replacingEntry by remember { mutableStateOf<SavedKeyEntry?>(null) }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2500L)
            viewModel.clearToast()
        }
    }

    fun selectProviderOption(option: ProviderOption) {
        selectedOptionName = option.name
        viewModel.updateSelectedProvider(option.engineProvider)
        if (option == ProviderOption.OPENAI) {
            val currentUrl = formState.customBaseUrl.trim()
            if (currentUrl.isEmpty() || isOllamaBaseUrl(currentUrl)) {
                viewModel.updateCustomBaseUrl(OPENAI_CLOUD_BASE_URL)
            }
        } else if (option == ProviderOption.OLLAMA) {
            val currentUrl = formState.customBaseUrl.trim()
            if (currentUrl.isEmpty() || isOpenAiCloudUrl(currentUrl)) {
                viewModel.updateCustomBaseUrl(KeyManager.DEFAULT_OLLAMA_URL)
            }
        }
    }

    val savedEntries = remember(keysState, formState.customBaseUrl) {
        buildSavedKeyEntries(
            keysState = keysState,
            openAiBaseUrl = formState.customBaseUrl,
            maskKey = viewModel::maskKey
        )
    }

    val configuredOptions = remember(savedEntries) {
        savedEntries.map { it.providerOption }.toSet()
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = RephrazSpacing.GutterLg,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
        ) {
            // 1. Page Header
            item(key = "keys_header") {
                RephrazScreenHeader(
                    title = "API Keys",
                    subtitle = "Your key stays only on your phone"
                )
            }

            // 2. Slim Add Key Panel
            item(key = "keys_add_card") {
                AddKeyPanel(
                    selectedOption = selectedOption,
                    configuredOptions = configuredOptions,
                    keyInput = formState.newKeyText,
                    baseUrl = formState.customBaseUrl,
                    errorText = formState.error,
                    isValidating = isValidatingKey,
                    onSelectOption = { option -> selectProviderOption(option) },
                    onKeyInputChange = viewModel::updateNewKeyText,
                    onBaseUrlChange = viewModel::updateCustomBaseUrl,
                    onSubmitKey = {
                        viewModel.updateSelectedProvider(selectedOption.engineProvider)
                        viewModel.addKey()
                    },
                    onOpenPortal = { url -> openExternalUrlSafely(context, url) }
                )
            }

            // 3. Saved Keys Panel (single divided card, no heading) OR Empty State Card
            if (savedEntries.isEmpty()) {
                item(key = "keys_empty_state") {
                    RephrazCard {
                        Text(
                            text = "No keys yet. Add one to switch on the AI commands.",
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                }
            } else {
                item(key = "keys_saved_panel") {
                    RephrazDividedCard {
                        savedEntries.forEachIndexed { index, entry ->
                            if (index > 0) {
                                RephrazDivider()
                            }
                            SavedKeyRow(
                                entry = entry,
                                enabled = !isValidatingKey,
                                onReplace = {
                                    viewModel.clearReplaceError()
                                    replacingEntry = entry
                                },
                                onDelete = {
                                    viewModel.removeKey(
                                        entry.providerOption.engineProvider,
                                        entry.rawKey
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }

        // Calm floating feedback banner for ViewModel toast messages
        val openAiSlotLabel = if (isOllamaBaseUrl(formState.customBaseUrl)) {
            ProviderOption.OLLAMA.label
        } else {
            ProviderOption.OPENAI.label
        }
        val displayToast = toastMessage?.replace(
            Provider.OPENAI.displayName,
            openAiSlotLabel
        )
        AnimatedVisibility(
            visible = !displayToast.isNullOrBlank(),
            enter = fadeIn() + slideInVertically { it / 2 },
            exit = fadeOut() + slideOutVertically { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = RephrazSpacing.PageMargin, vertical = RephrazSpacing.GutterLg)
        ) {
            if (!displayToast.isNullOrBlank()) {
                Surface(
                    shape = CircleShape,
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.OnSurface,
                    border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Text(
                        text = displayToast,
                        style = RephrazTextStyles.LabelMd,
                        color = RephrazColors.OnSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(
                            horizontal = RephrazSpacing.GutterLg,
                            vertical = RephrazSpacing.GutterMd
                        )
                    )
                }
            }
        }
    }

    replacingEntry?.let { target ->
        ReplaceKeyDialog(
            entry = target,
            currentBaseUrl = formState.customBaseUrl,
            errorText = replaceError,
            isValidating = isValidatingKey,
            onClearError = viewModel::clearReplaceError,
            onDismiss = {
                if (!isValidatingKey) {
                    viewModel.clearReplaceError()
                    replacingEntry = null
                }
            },
            onConfirm = { newKey, updatedBaseUrl ->
                val engineProvider = target.providerOption.engineProvider
                viewModel.replaceKey(
                    provider = engineProvider,
                    oldKey = target.rawKey,
                    newKey = newKey,
                    customBaseUrl = if (engineProvider == Provider.OPENAI) updatedBaseUrl else null,
                    onSuccess = { replacingEntry = null }
                )
            }
        )
    }
}

@Composable
private fun AddKeyPanel(
    selectedOption: ProviderOption,
    configuredOptions: Set<ProviderOption>,
    keyInput: String,
    baseUrl: String,
    errorText: String?,
    isValidating: Boolean,
    onSelectOption: (ProviderOption) -> Unit,
    onKeyInputChange: (String) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onSubmitKey: () -> Unit,
    onOpenPortal: (String) -> Unit
) {
    var providerMenuExpanded by remember { mutableStateOf(false) }

    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        // Provider dropdown
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Text(
                text = "Provider",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )

            Box(modifier = Modifier.fillMaxWidth()) {
                Surface(
                    onClick = { if (!isValidating) providerMenuExpanded = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(RephrazRadius.Md),
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.OnSurface,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (providerMenuExpanded) RephrazColors.Mint else RephrazColors.BorderSubtle
                    ),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = selectedOption.label,
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurface
                        )
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "Choose provider",
                            tint = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                DropdownMenu(
                    expanded = providerMenuExpanded,
                    onDismissRequest = { providerMenuExpanded = false },
                    containerColor = RephrazColors.SurfaceElevated,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                    shape = RoundedCornerShape(RephrazRadius.Md)
                ) {
                    ProviderOption.entries.forEach { option ->
                        val isSelected = option == selectedOption
                        val hasSaved = option in configuredOptions
                        DropdownMenuItem(
                            text = {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = option.label,
                                        style = RephrazTextStyles.BodyMd,
                                        color = if (isSelected) RephrazColors.Mint else RephrazColors.OnSurface
                                    )
                                    if (isSelected) {
                                        Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
                                        Icon(
                                            imageVector = Icons.Rounded.Check,
                                            contentDescription = null,
                                            tint = RephrazColors.Mint,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    } else if (hasSaved) {
                                        Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
                                        Text(
                                            text = "Saved",
                                            style = RephrazTextStyles.LabelSm,
                                            color = RephrazColors.OnSurfaceMuted
                                        )
                                    }
                                }
                            },
                            onClick = {
                                providerMenuExpanded = false
                                onSelectOption(option)
                            }
                        )
                    }
                }
            }
        }

        // Server URL input for OpenAI and Ollama endpoints
        if (selectedOption == ProviderOption.OLLAMA || selectedOption == ProviderOption.OPENAI) {
            RephrazTextField(
                value = baseUrl,
                onValueChange = onBaseUrlChange,
                label = "Server URL",
                placeholder = selectedOption.defaultBaseUrl,
                monospace = true,
                singleLine = true,
                enabled = !isValidating,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next
                )
            )
        }

        // API Key input (Item 12: explicit tap auto-fills valid API key from clipboard and runs validation;
        // never triggers on screen open, and leaves empty/non-key clipboard untouched for manual typing)
        val panelContext = LocalContext.current
        RephrazTextField(
            value = keyInput,
            onValueChange = onKeyInputChange,
            label = "API Key",
            placeholder = selectedOption.keyPlaceholder,
            errorText = errorText,
            monospace = true,
            isPassword = errorText == null,
            singleLine = true,
            enabled = !isValidating,
            fieldTestTag = "keys_api_key_input",
            onFieldTap = {
                if (!isValidating && keyInput.isBlank()) {
                    val clipText = readClipboardPlainText(panelContext)
                    val candidateKey = extractAutoPasteApiKey(clipText)
                    if (candidateKey != null) {
                        onKeyInputChange(candidateKey)
                        onSubmitKey()
                    }
                }
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmitKey() })
        )

        // Bottom row: portal link left, white pill Add Key right
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = RephrazSpacing.GutterXs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = selectedOption.portalLabel,
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Mint,
                modifier = Modifier
                    .clickable { onOpenPortal(selectedOption.portalUrl) }
                    .padding(vertical = RephrazSpacing.GutterXs)
            )

            RephrazPrimaryButton(
                text = if (isValidating) "Checking..." else "Add Key",
                onClick = onSubmitKey,
                enabled = !isValidating,
                contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                modifier = Modifier.testTag("keys_add_button")
            )
        }
    }
}

@Composable
private fun SavedKeyRow(
    entry: SavedKeyEntry,
    enabled: Boolean,
    onReplace: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(RephrazSpacing.GutterLg),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
    ) {
        Text(
            text = entry.providerOption.label,
            style = RephrazTextStyles.TitleSm,
            color = RephrazColors.OnSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = entry.maskedKey,
                style = RephrazTextStyles.MonoSm,
                color = RephrazColors.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Text(
                    text = "Replace",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.OnSurface,
                    modifier = Modifier
                        .clickable(enabled = enabled, onClick = onReplace)
                        .padding(vertical = 2.dp)
                )
                Text(
                    text = "|",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.BorderSubtle
                )
                Text(
                    text = "Delete",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.Danger,
                    modifier = Modifier
                        .clickable(enabled = enabled, onClick = onDelete)
                        .padding(vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
private fun ReplaceKeyDialog(
    entry: SavedKeyEntry,
    currentBaseUrl: String,
    errorText: String?,
    isValidating: Boolean,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onConfirm: (newKey: String, updatedBaseUrl: String) -> Unit
) {
    var replacementKey by remember { mutableStateOf("") }
    var replacementBaseUrl by remember { mutableStateOf(currentBaseUrl) }

    fun submitReplacement() {
        onConfirm(replacementKey.trim(), replacementBaseUrl)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(RephrazRadius.Card),
        containerColor = RephrazColors.SurfaceCard,
        tonalElevation = 0.dp,
        titleContentColor = RephrazColors.OnSurface,
        textContentColor = RephrazColors.OnSurfaceMuted,
        title = {
            Text(
                text = "Replace ${entry.providerOption.label} key",
                style = RephrazTextStyles.TitleMd,
                color = RephrazColors.OnSurface
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Text(
                    text = "Current key: ${entry.maskedKey}",
                    style = RephrazTextStyles.MonoSm,
                    color = RephrazColors.OnSurfaceMuted
                )
                if (entry.providerOption == ProviderOption.OLLAMA ||
                    entry.providerOption == ProviderOption.OPENAI
                ) {
                    RephrazTextField(
                        value = replacementBaseUrl,
                        onValueChange = { replacementBaseUrl = it },
                        label = "Server URL",
                        placeholder = entry.providerOption.defaultBaseUrl,
                        monospace = true,
                        singleLine = true,
                        enabled = !isValidating
                    )
                }
                RephrazTextField(
                    value = replacementKey,
                    onValueChange = {
                        replacementKey = it
                        onClearError()
                    },
                    label = "New API key",
                    placeholder = entry.providerOption.keyPlaceholder,
                    errorText = errorText,
                    monospace = true,
                    isPassword = errorText == null,
                    singleLine = true,
                    enabled = !isValidating,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitReplacement() })
                )
            }
        },
        confirmButton = {
            RephrazPrimaryButton(
                text = if (isValidating) "Checking..." else "Save",
                onClick = { submitReplacement() },
                enabled = !isValidating,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterLg,
                    vertical = RephrazSpacing.GutterSm
                )
            )
        },
        dismissButton = {
            RephrazSecondaryButton(
                text = "Cancel",
                onClick = onDismiss,
                enabled = !isValidating
            )
        }
    )
}

private fun initialProviderOption(provider: Provider, baseUrl: String): ProviderOption =
    when (provider) {
        Provider.GEMINI -> ProviderOption.GEMINI
        Provider.GROQ -> ProviderOption.GROQ
        Provider.OPENAI -> if (isOllamaBaseUrl(baseUrl)) ProviderOption.OLLAMA else ProviderOption.OPENAI
    }

private fun isOllamaBaseUrl(url: String): Boolean {
    val trimmed = url.trim().lowercase()
    return trimmed.isEmpty() ||
        "11434" in trimmed ||
        "localhost" in trimmed ||
        "127.0.0.1" in trimmed ||
        "ollama" in trimmed
}

private fun isOpenAiCloudUrl(url: String): Boolean {
    val trimmed = url.trim().lowercase()
    return trimmed.contains("api.openai.com")
}

private fun buildSavedKeyEntries(
    keysState: Map<Provider, List<String>>,
    openAiBaseUrl: String,
    maskKey: (String) -> String
): List<SavedKeyEntry> {
    val openAiOption = if (isOllamaBaseUrl(openAiBaseUrl)) {
        ProviderOption.OLLAMA
    } else {
        ProviderOption.OPENAI
    }
    val orderedProviders = listOf(Provider.GEMINI, Provider.GROQ, Provider.OPENAI)
    val result = mutableListOf<SavedKeyEntry>()
    for (provider in orderedProviders) {
        val option = when (provider) {
            Provider.GEMINI -> ProviderOption.GEMINI
            Provider.GROQ -> ProviderOption.GROQ
            Provider.OPENAI -> openAiOption
        }
        keysState[provider].orEmpty().forEachIndexed { index, rawKey ->
            result += SavedKeyEntry(
                id = "${option.name}_${index}_${rawKey.hashCode()}",
                providerOption = option,
                rawKey = rawKey,
                maskedKey = maskKey(rawKey)
            )
        }
    }
    return result
}

/**
 * Validate whether [rawClipboard] looks like an API key suitable for explicit tap-to-auto-paste
 * (Item 12). Rejects empty text, multi-line text, text with spaces, URLs, and short words so
 * non-key clipboard contents never overwrite manual typing.
 */
internal fun extractAutoPasteApiKey(rawClipboard: String?): String? {
    val trimmed = rawClipboard?.trim() ?: return null
    if (trimmed.isEmpty()) return null
    if ('\n' in trimmed || '\r' in trimmed || trimmed.any { it.isWhitespace() }) return null
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) {
        return null
    }
    if (!trimmed.all { it.code in 33..126 }) return null
    val hasKnownPrefix = trimmed.startsWith("AIza") ||
        trimmed.startsWith("gsk_") ||
        trimmed.startsWith("sk-") ||
        trimmed.startsWith("sk_")
    val minLength = if (hasKnownPrefix) 12 else 20
    if (trimmed.length !in minLength..256) return null
    // Require a mix of alphanumeric characters (not just punctuation or a single plain lowercase word)
    val hasDigit = trimmed.any { it.isDigit() }
    val hasUpper = trimmed.any { it.isUpperCase() }
    val hasSeparator = trimmed.any { it == '-' || it == '_' }
    if (!hasKnownPrefix && !hasDigit && !hasUpper && !hasSeparator) return null
    return trimmed
}

private fun readClipboardPlainText(context: Context): String? = runCatching {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    if (!clipboard.hasPrimaryClip()) return null
    clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
}.getOrNull()

private fun openExternalUrlSafely(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
