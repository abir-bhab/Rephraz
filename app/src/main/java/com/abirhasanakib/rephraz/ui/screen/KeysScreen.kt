// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/KeysScreen.kt
package com.abirhasanakib.rephraz.ui.screen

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
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyOff
import androidx.compose.material.icons.outlined.Lock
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.KeyStatus
import com.abirhasanakib.rephraz.ui.components.BadgeTone
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazEmptyState
import com.abirhasanakib.rephraz.ui.components.RephrazPillChip
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSectionHeader
import com.abirhasanakib.rephraz.ui.components.RephrazStatusBadge
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.KeyManagerViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val OPENAI_CLOUD_BASE_URL = "https://api.openai.com/v1"

/**
 * The four separate AI providers presented on the Keys screen (never merged).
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
        portalLabel = "Get your free API key here",
        keyPlaceholder = "Paste your API key here"
    ),
    GROQ(
        label = "Groq",
        engineProvider = Provider.GROQ,
        defaultBaseUrl = null,
        portalUrl = "https://console.groq.com/keys",
        portalLabel = "Get your free API key here",
        keyPlaceholder = "Paste your API key here"
    ),
    OPENAI(
        label = "OpenAI",
        engineProvider = Provider.OPENAI,
        defaultBaseUrl = OPENAI_CLOUD_BASE_URL,
        portalUrl = "https://platform.openai.com/api-keys",
        portalLabel = "Get your OpenAI API key",
        keyPlaceholder = "Paste your API key here"
    ),
    OLLAMA(
        label = "Ollama",
        engineProvider = Provider.OPENAI,
        defaultBaseUrl = KeyManager.DEFAULT_OLLAMA_URL,
        portalUrl = "https://ollama.com",
        portalLabel = "Learn about Ollama",
        keyPlaceholder = "Paste your server key or token"
    )
}

private data class SavedKeyEntry(
    val id: String,
    val providerOption: ProviderOption,
    val rawKey: String,
    val maskedKey: String
)

/**
 * Rephraz API Keys screen covering API Keys and Empty states.
 *
 * Manages encrypted keys for the 4 separate providers (Google Gemini, Groq, OpenAI, Ollama)
 * with masked display, live status testing, replace/edit, and delete actions.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun KeysScreen(
    viewModel: KeyManagerViewModel
) {
    val keysState by viewModel.keysState.collectAsStateWithLifecycle()
    val activeProvider by viewModel.activeProvider.collectAsStateWithLifecycle()
    val providerKeyStatuses by viewModel.providerKeyStatuses.collectAsStateWithLifecycle()
    val testingProvider by viewModel.testingProvider.collectAsStateWithLifecycle()
    val formState by viewModel.formState.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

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
    val unconfiguredOptions = remember(configuredOptions) {
        ProviderOption.entries.filter { it !in configuredOptions }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = RephrazSpacing.PageMargin,
                vertical = RephrazSpacing.GutterXl
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
        ) {
            // 1. Page Header
            item(key = "keys_header") {
                RephrazScreenHeader(
                    title = "API Keys",
                    subtitle = "Your key stays only on your phone"
                )
            }

            // 2. Add Key Card (supports all 4 separate providers)
            item(key = "keys_add_card") {
                AddKeyCard(
                    selectedOption = selectedOption,
                    configuredOptions = configuredOptions,
                    keyInput = formState.newKeyText,
                    baseUrl = formState.customBaseUrl,
                    errorText = formState.error,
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

            // 3. Saved Keys Heading
            item(key = "keys_saved_heading") {
                RephrazSectionHeader(title = "Saved Keys")
            }

            // 4. Saved Keys List or Empty State
            if (savedEntries.isEmpty()) {
                item(key = "keys_empty_state") {
                    RephrazEmptyState(
                        icon = Icons.Outlined.KeyOff,
                        message = "No keys yet. Add one to switch on the AI commands.",
                        secondaryNote = "Offline Snippets still work without a key."
                    )
                }
            } else {
                items(
                    items = savedEntries,
                    key = { it.id }
                ) { entry ->
                    val engineProvider = entry.providerOption.engineProvider
                    val isTesting = testingProvider == engineProvider
                    val status = providerKeyStatuses[engineProvider]
                        ?: viewModel.keyStatusFor(engineProvider)
                    val isActive = engineProvider == activeProvider

                    SavedKeyCard(
                        entry = entry,
                        isActive = isActive,
                        isTesting = isTesting,
                        anyTestingInFlight = testingProvider != null,
                        status = status,
                        onSetActive = { viewModel.setActiveProvider(engineProvider) },
                        onTest = { viewModel.testKey(engineProvider) },
                        onReplace = { replacingEntry = entry },
                        onDelete = { viewModel.removeKey(engineProvider, entry.rawKey) }
                    )
                }

                if (unconfiguredOptions.isNotEmpty()) {
                    item(key = "keys_other_providers") {
                        RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                            Text(
                                text = "Add another provider",
                                style = RephrazTextStyles.TitleSm,
                                color = RephrazColors.OnSurface
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
                                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                            ) {
                                unconfiguredOptions.forEach { option ->
                                    RephrazPillChip(
                                        text = option.label,
                                        selected = selectedOption == option,
                                        onClick = {
                                            selectProviderOption(option)
                                            coroutineScope.launch {
                                                listState.animateScrollToItem(1)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 5. Quiet Encryption Security Note Card
            item(key = "keys_security_note") {
                SecurityEncryptionNoteCard()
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
            onDismiss = { replacingEntry = null },
            onConfirm = { newKey, updatedBaseUrl ->
                val engineProvider = target.providerOption.engineProvider
                val trimmedNewKey = newKey.trim()
                if (engineProvider == Provider.OPENAI && updatedBaseUrl.isNotBlank()) {
                    viewModel.updateCustomBaseUrl(updatedBaseUrl.trim())
                    viewModel.saveCustomBaseUrl()
                }
                if (trimmedNewKey != target.rawKey.trim()) {
                    val previousOption = selectedOption
                    val previousDraft = formState.newKeyText
                    viewModel.updateSelectedProvider(engineProvider)
                    viewModel.updateNewKeyText(trimmedNewKey)
                    viewModel.removeKey(engineProvider, target.rawKey)
                    viewModel.addKey()
                    viewModel.updateSelectedProvider(previousOption.engineProvider)
                    if (previousDraft.isNotEmpty()) {
                        viewModel.updateNewKeyText(previousDraft)
                    }
                }
                replacingEntry = null
            }
        )
    }
}

@Composable
private fun AddKeyCard(
    selectedOption: ProviderOption,
    configuredOptions: Set<ProviderOption>,
    keyInput: String,
    baseUrl: String,
    errorText: String?,
    onSelectOption: (ProviderOption) -> Unit,
    onKeyInputChange: (String) -> Unit,
    onBaseUrlChange: (String) -> Unit,
    onSubmitKey: () -> Unit,
    onOpenPortal: (String) -> Unit
) {
    var providerMenuExpanded by remember { mutableStateOf(false) }

    RephrazCard(verticalSpacing = RephrazSpacing.GutterLg) {
        Text(
            text = "Add Key",
            style = RephrazTextStyles.TitleMd,
            color = RephrazColors.OnSurface
        )

        // Provider dropdown (4 separate providers: Google Gemini, Groq, OpenAI, Ollama)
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
                    onClick = { providerMenuExpanded = true },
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
                            .padding(
                                horizontal = RephrazSpacing.GutterLg,
                                vertical = RephrazSpacing.GutterMd
                            ),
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
                helperText = if (selectedOption == ProviderOption.OLLAMA) {
                    "Local Ollama server (default ${KeyManager.DEFAULT_OLLAMA_URL})"
                } else {
                    "OpenAI API endpoint (default $OPENAI_CLOUD_BASE_URL)"
                },
                monospace = true,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Next
                )
            )
        }

        // Masked API key input
        RephrazTextField(
            value = keyInput,
            onValueChange = onKeyInputChange,
            label = "API key",
            placeholder = selectedOption.keyPlaceholder,
            errorText = errorText,
            monospace = true,
            isPassword = true,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done
            ),
            keyboardActions = KeyboardActions(onDone = { onSubmitKey() })
        )

        // Single primary off-white CTA + helper link
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            RephrazPrimaryButton(
                text = "Add Key",
                onClick = onSubmitKey,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = selectedOption.portalLabel,
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Mint,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .clickable { onOpenPortal(selectedOption.portalUrl) }
                    .padding(vertical = RephrazSpacing.GutterXs)
            )
        }
    }
}

@Composable
private fun SavedKeyCard(
    entry: SavedKeyEntry,
    isActive: Boolean,
    isTesting: Boolean,
    anyTestingInFlight: Boolean,
    status: KeyStatus,
    onSetActive: () -> Unit,
    onTest: () -> Unit,
    onReplace: () -> Unit,
    onDelete: () -> Unit
) {
    val (badgeText, badgeTone) = when {
        isTesting -> "Checking" to BadgeTone.WARNING
        status == KeyStatus.WORKING -> "Working" to BadgeTone.MINT
        status == KeyStatus.INVALID -> "Invalid key" to BadgeTone.DANGER
        else -> "Not tested" to BadgeTone.NEUTRAL
    }

    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    Text(
                        text = entry.providerOption.label,
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isActive) {
                        Text(
                            text = "Active",
                            style = RephrazTextStyles.LabelSm,
                            color = RephrazColors.Mint
                        )
                    } else {
                        Text(
                            text = "Set active",
                            style = RephrazTextStyles.LabelSm,
                            color = RephrazColors.Mint,
                            modifier = Modifier.clickable(onClick = onSetActive)
                        )
                    }
                }
                Text(
                    text = entry.maskedKey,
                    style = RephrazTextStyles.MonoSm,
                    color = RephrazColors.OnSurfaceMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))

            RephrazStatusBadge(text = badgeText, tone = badgeTone)
        }

        RephrazDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RephrazSecondaryButton(
                text = if (isTesting) "Checking…" else "Test",
                onClick = onTest,
                enabled = !anyTestingInFlight
            )
            RephrazSecondaryButton(
                text = "Replace",
                onClick = onReplace,
                enabled = !anyTestingInFlight
            )
            RephrazDestructiveButton(
                text = "Delete",
                onClick = onDelete,
                enabled = !anyTestingInFlight
            )
        }
    }
}

@Composable
private fun SecurityEncryptionNoteCard() {
    RephrazCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            Icon(
                imageVector = Icons.Outlined.Lock,
                contentDescription = null,
                tint = RephrazColors.Mint,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(20.dp)
            )
            Text(
                text = "Stored encrypted on this phone only. Keys are never shared with anyone.",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }
    }
}

@Composable
private fun ReplaceKeyDialog(
    entry: SavedKeyEntry,
    currentBaseUrl: String,
    onDismiss: () -> Unit,
    onConfirm: (newKey: String, updatedBaseUrl: String) -> Unit
) {
    var replacementKey by remember { mutableStateOf("") }
    var replacementBaseUrl by remember { mutableStateOf(currentBaseUrl) }
    var validationError by remember { mutableStateOf<String?>(null) }

    fun submitReplacement() {
        val trimmed = replacementKey.trim()
        when {
            trimmed.isEmpty() -> validationError = "Paste a new API key first"
            trimmed.length < 8 -> validationError = "API key looks too short"
            else -> onConfirm(trimmed, replacementBaseUrl)
        }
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
                        singleLine = true
                    )
                }
                RephrazTextField(
                    value = replacementKey,
                    onValueChange = {
                        replacementKey = it
                        validationError = null
                    },
                    label = "New API key",
                    placeholder = entry.providerOption.keyPlaceholder,
                    errorText = validationError,
                    monospace = true,
                    isPassword = true,
                    singleLine = true,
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
                text = "Save",
                onClick = { submitReplacement() },
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterLg,
                    vertical = RephrazSpacing.GutterSm
                )
            )
        },
        dismissButton = {
            RephrazSecondaryButton(
                text = "Cancel",
                onClick = onDismiss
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

private fun resolveOpenAiSlotOption(rawKey: String, baseUrl: String): ProviderOption {
    val trimmedKey = rawKey.trim()
    return when {
        trimmedKey.startsWith("sk-", ignoreCase = true) && !isOllamaBaseUrl(baseUrl) -> ProviderOption.OPENAI
        isOllamaBaseUrl(baseUrl) -> ProviderOption.OLLAMA
        else -> ProviderOption.OPENAI
    }
}

private fun isOllamaBaseUrl(url: String): Boolean {
    val lower = url.trim().lowercase()
    return lower.isEmpty() ||
        "localhost" in lower ||
        "127.0.0.1" in lower ||
        ":11434" in lower ||
        "ollama" in lower
}

private fun isOpenAiCloudUrl(url: String): Boolean {
    val lower = url.trim().lowercase()
    return "api.openai.com" in lower
}

private fun buildSavedKeyEntries(
    keysState: Map<Provider, List<String>>,
    openAiBaseUrl: String,
    maskKey: (String) -> String
): List<SavedKeyEntry> {
    val result = mutableListOf<SavedKeyEntry>()
    val providerOrder = listOf(Provider.GEMINI, Provider.GROQ, Provider.OPENAI)
    for (provider in providerOrder) {
        val keys = keysState[provider].orEmpty()
        keys.forEachIndexed { index, rawKey ->
            val option = when (provider) {
                Provider.GEMINI -> ProviderOption.GEMINI
                Provider.GROQ -> ProviderOption.GROQ
                Provider.OPENAI -> resolveOpenAiSlotOption(rawKey, openAiBaseUrl)
            }
            result += SavedKeyEntry(
                id = "${provider.name}_${index}_${KeyManager.keyFingerprint(rawKey)}",
                providerOption = option,
                rawKey = rawKey,
                maskedKey = maskKey(rawKey)
            )
        }
    }
    return result
}

private fun openExternalUrlSafely(context: Context, url: String) {
    runCatching {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
