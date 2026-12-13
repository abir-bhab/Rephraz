// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/SettingsScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelDescriptor
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.ui.components.BadgeTone
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazIconButton
import com.abirhasanakib.rephraz.ui.components.RephrazPillChip
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSearchField
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSectionHeader
import com.abirhasanakib.rephraz.ui.components.RephrazStatusBadge
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.components.RephrazToggleRow
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.delay

private val PRESET_TRIGGER_SYMBOLS = listOf("?", "!", "/")

/**
 * Calm Dark Settings screen (engine-backed controls only).
 *
 * Sections:
 * - Model: Provider selector, optional OpenAI/Ollama Base URL, name-only Model selector and
 *   best-first scrollable text-generation Model Picker, Refresh models action.
 * - Writing: Speed pills (Fast / Balanced / Quality), Trigger Symbol (?, !, /, Custom),
 *   and Show fixing indicator toggle (default ON).
 * - Privacy: Save History toggle (default ON) and Clear History with confirmation dialog (no Excluded Apps).
 * - About: Rephraz, Version 1.0, credit, Guided Setup, Check for updates, Copy & Reset Diagnostics.
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToOnboarding: () -> Unit
) {
    val context = LocalContext.current

    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val activeProvider by viewModel.activeProvider.collectAsStateWithLifecycle()
    val keysState by viewModel.keysState.collectAsStateWithLifecycle()
    val speedMode by viewModel.speedMode.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()
    val showFixingIndicator by viewModel.showFixingIndicator.collectAsStateWithLifecycle()
    val saveHistoryEnabled by viewModel.saveHistoryEnabled.collectAsStateWithLifecycle()
    val pinnedModels by viewModel.pinnedModels.collectAsStateWithLifecycle()
    val availableModels by viewModel.availableModels.collectAsStateWithLifecycle()
    val quotaState by viewModel.quotaState.collectAsStateWithLifecycle()
    val unavailableState by viewModel.unavailableState.collectAsStateWithLifecycle()
    val openAiBaseUrl by viewModel.openAiBaseUrl.collectAsStateWithLifecycle()
    val modelSearchQuery by viewModel.modelSearchQuery.collectAsStateWithLifecycle()
    val isRefreshingModels by viewModel.isRefreshingModels.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()

    var showProviderDialog by remember { mutableStateOf(false) }
    var showModelPickerDialog by remember { mutableStateOf(false) }
    var showClearHistoryDialog by remember { mutableStateOf(false) }
    var showCustomTriggerDialog by remember { mutableStateOf(false) }
    var diagnosticsCopied by remember { mutableStateOf(false) }
    var localFeedback by remember { mutableStateOf<String?>(null) }

    val effectiveModel = remember(activeProvider, pinnedModels, availableModels, openAiBaseUrl, engineState) {
        viewModel.effectiveModelFor(activeProvider)
    }
    val filteredModels = remember(
        activeProvider,
        pinnedModels,
        availableModels,
        unavailableState,
        quotaState,
        keysState,
        openAiBaseUrl,
        modelSearchQuery
    ) {
        viewModel.filteredAvailableModels(
            provider = activeProvider,
            modelsByProvider = availableModels,
            query = modelSearchQuery,
            unavailableByKey = unavailableState,
            quotas = quotaState
        )
    }

    LaunchedEffect(toastMessage) {
        if (toastMessage != null) {
            delay(2_400L)
            viewModel.clearToast()
        }
    }

    LaunchedEffect(diagnosticsCopied) {
        if (diagnosticsCopied) {
            delay(2_000L)
            diagnosticsCopied = false
        }
    }

    LaunchedEffect(localFeedback) {
        if (localFeedback != null) {
            delay(2_200L)
            localFeedback = null
        }
    }

    val activeBannerMessage = localFeedback ?: toastMessage
    var displayedBannerMessage by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(activeBannerMessage) {
        if (activeBannerMessage != null) {
            displayedBannerMessage = activeBannerMessage
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = RephrazSpacing.GutterXl,
                bottom = 84.dp
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
        ) {
            item(key = "header") {
                RephrazScreenHeader(title = "Settings")
            }

            // ── Model Section ──
            item(key = "model_section") {
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                    RephrazSectionHeader(title = "Model")

                    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                        // Provider selector
                        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                            Text(
                                text = "Provider",
                                style = RephrazTextStyles.LabelMd,
                                color = RephrazColors.OnSurfaceMuted
                            )
                            SelectorField(
                                primaryText = activeProvider.displayName,
                                secondaryText = null,
                                monospacePrimary = false,
                                onClick = { showProviderDialog = true }
                            )
                        }

                        // Optional Server URL for OpenAI / Ollama
                        if (activeProvider == Provider.OPENAI) {
                            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                                RephrazTextField(
                                    value = openAiBaseUrl,
                                    onValueChange = viewModel::updateOpenAiBaseUrl,
                                    label = "Server URL",
                                    placeholder = KeyManager.DEFAULT_OLLAMA_URL,
                                    monospace = true,
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Uri,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(
                                        onDone = { viewModel.saveOpenAiBaseUrl() }
                                    )
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    RephrazSecondaryButton(
                                        text = "Save URL",
                                        onClick = viewModel::saveOpenAiBaseUrl,
                                        enabled = openAiBaseUrl.isNotBlank()
                                    )
                                }
                            }
                        }

                        // Model selector + Refresh models action
                        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Model",
                                    style = RephrazTextStyles.LabelMd,
                                    color = RephrazColors.OnSurfaceMuted
                                )
                                RephrazSecondaryButton(
                                    text = if (isRefreshingModels) "Refreshing…" else "Refresh models",
                                    onClick = viewModel::refreshModels,
                                    enabled = !isRefreshingModels,
                                    leadingIcon = Icons.Rounded.Refresh,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }

                            SelectorField(
                                primaryText = effectiveModel,
                                secondaryText = null,
                                monospacePrimary = true,
                                statusBadge = "Selected" to BadgeTone.MINT,
                                onClick = {
                                    viewModel.clearModelSearchQuery()
                                    showModelPickerDialog = true
                                }
                            )
                        }

                        Text(
                            text = "Rephraz always uses your selected model. Switch models here anytime if one hits its limit.",
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                }
            }

            // ── Writing Section (Speed, Trigger Symbol, Show fixing indicator; no Behaviour header) ──
            item(key = "writing_section") {
                val isCustomPrefix = triggerPrefix !in PRESET_TRIGGER_SYMBOLS
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                    RephrazSectionHeader(title = "Writing")

                    RephrazDividedCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RephrazSpacing.CardPad),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            Text(
                                text = "Speed",
                                style = RephrazTextStyles.BodyLg,
                                color = RephrazColors.OnSurface
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                            ) {
                                SpeedMode.entries.forEach { mode ->
                                    RephrazPillChip(
                                        text = mode.displayName,
                                        selected = speedMode == mode,
                                        onClick = { viewModel.setSpeedMode(mode) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }

                            Text(
                                text = speedMode.subtitle,
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }

                        RephrazDivider()

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RephrazSpacing.CardPad),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            Text(
                                text = "Trigger Symbol",
                                style = RephrazTextStyles.BodyLg,
                                color = RephrazColors.OnSurface
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                            ) {
                                PRESET_TRIGGER_SYMBOLS.forEach { symbol ->
                                    RephrazPillChip(
                                        text = symbol,
                                        selected = triggerPrefix == symbol,
                                        onClick = { viewModel.setTriggerPrefix(symbol) },
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                RephrazPillChip(
                                    text = "Custom",
                                    selected = isCustomPrefix,
                                    onClick = { showCustomTriggerDialog = true },
                                    modifier = Modifier.weight(1.3f)
                                )
                            }

                            Text(
                                text = "Commands start with this symbol, e.g. ${triggerPrefix}fix",
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }

                        RephrazDivider()

                        RephrazToggleRow(
                            title = "Show fixing indicator",
                            description = "Show a small spinner beside your text while a replacement is running. Tap it to cancel.",
                            checked = showFixingIndicator,
                            onCheckedChange = viewModel::setShowFixingIndicator,
                            modifier = Modifier.padding(RephrazSpacing.CardPad)
                        )
                    }
                }
            }

            // ── Privacy Section (Item 18: Save History + Clear History; NO Excluded Apps) ──
            item(key = "privacy_section") {
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                    RephrazSectionHeader(title = "Privacy")

                    RephrazDividedCard {
                        RephrazToggleRow(
                            title = "Save History",
                            description = "Record new replacements on this device. Turning this off pauses recording without erasing existing entries.",
                            checked = saveHistoryEnabled,
                            onCheckedChange = viewModel::setSaveHistoryEnabled,
                            modifier = Modifier.padding(RephrazSpacing.CardPad)
                        )

                        RephrazDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showClearHistoryDialog = true }
                                .padding(RephrazSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Clear History",
                                style = RephrazTextStyles.BodyLg,
                                color = RephrazColors.Danger
                            )
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Clear History",
                                tint = RephrazColors.Danger,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // ── About Section (Quiet Last Section) ──
            item(key = "about_section") {
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                    RephrazSectionHeader(
                        title = "About",
                        titleColor = RephrazColors.OnSurfaceMuted
                    )

                    RephrazDividedCard {
                        // App Name, Version 1.0, and credit line (Item 11)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RephrazSpacing.CardPad),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = SettingsViewModel.APP_NAME,
                                    style = RephrazTextStyles.BodyMd,
                                    color = RephrazColors.OnSurface
                                )
                                Text(
                                    text = SettingsViewModel.VERSION_LABEL,
                                    style = RephrazTextStyles.BodySm,
                                    color = RephrazColors.OnSurfaceMuted
                                )
                            }
                            Text(
                                text = SettingsViewModel.LEGAL_ATTRIBUTION,
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }

                        RephrazDivider()

                        // Guided Setup
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onNavigateToOnboarding)
                                .padding(RephrazSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Guided Setup",
                                style = RephrazTextStyles.BodyMd,
                                color = RephrazColors.OnSurface
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Open Guided Setup",
                                tint = RephrazColors.OnSurfaceMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        RephrazDivider()

                        // Check for updates (Item 16)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    runCatching {
                                        val intent = Intent(
                                            Intent.ACTION_VIEW,
                                            Uri.parse(SettingsViewModel.GITHUB_RELEASES_URL)
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        context.startActivity(intent)
                                    }.onFailure {
                                        localFeedback = "Couldn't open browser"
                                    }
                                }
                                .padding(RephrazSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Check for updates",
                                style = RephrazTextStyles.BodyMd,
                                color = RephrazColors.OnSurface
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Check for updates",
                                tint = RephrazColors.OnSurfaceMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        RephrazDivider()

                        // Copy Diagnostics & Reset diagnostics (Item 5)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(RephrazSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            RephrazSecondaryButton(
                                text = if (diagnosticsCopied) "Copied" else "Copy Diagnostics",
                                leadingIcon = if (diagnosticsCopied) {
                                    Icons.Rounded.Check
                                } else {
                                    Icons.Rounded.ContentCopy
                                },
                                mintStyle = diagnosticsCopied,
                                onClick = {
                                    val report = viewModel.exportDiagnosticsReport()
                                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                                    clipboard?.setPrimaryClip(
                                        ClipData.newPlainText("Rephraz Diagnostics", report)
                                    )
                                    diagnosticsCopied = true
                                    localFeedback = "Diagnostics copied"
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(
                                    horizontal = RephrazSpacing.GutterMd,
                                    vertical = RephrazSpacing.GutterSm
                                )
                            )
                            RephrazSecondaryButton(
                                text = "Reset diagnostics",
                                leadingIcon = Icons.Rounded.Refresh,
                                onClick = viewModel::resetDiagnostics,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(
                                    horizontal = RephrazSpacing.GutterMd,
                                    vertical = RephrazSpacing.GutterSm
                                )
                            )
                        }
                    }
                }
            }
        }

        // Calm floating status pill
        AnimatedVisibility(
            visible = activeBannerMessage != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = RephrazSpacing.PageMargin, vertical = RephrazSpacing.GutterLg),
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
        ) {
            displayedBannerMessage?.let { message ->
                Surface(
                    shape = CircleShape,
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.OnSurface,
                    border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = RephrazSpacing.GutterLg,
                            vertical = RephrazSpacing.GutterSm
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = RephrazColors.Mint,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = message,
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    // ── Provider Picker Dialog ──
    if (showProviderDialog) {
        ProviderPickerDialog(
            activeProvider = activeProvider,
            onSelectProvider = { provider ->
                viewModel.setActiveProvider(provider)
                showProviderDialog = false
            },
            onDismiss = { showProviderDialog = false }
        )
    }

    // ── Scrollable Model Picker Dialog (ALL text models selectable, name-only rows, ordered best-first) ──
    if (showModelPickerDialog) {
        ModelPickerDialog(
            provider = activeProvider,
            selectedModel = effectiveModel,
            filteredModels = filteredModels,
            searchQuery = modelSearchQuery,
            isRefreshing = isRefreshingModels,
            onSearchQueryChange = viewModel::updateModelSearchQuery,
            onRefresh = viewModel::refreshModels,
            onSelectModel = { modelId ->
                viewModel.selectModel(modelId)
                viewModel.clearModelSearchQuery()
                showModelPickerDialog = false
            },
            onDismiss = {
                viewModel.clearModelSearchQuery()
                showModelPickerDialog = false
            }
        )
    }

    // ── Custom Trigger Symbol Dialog (Item 10) ──
    if (showCustomTriggerDialog) {
        CustomTriggerSymbolDialog(
            currentPrefix = triggerPrefix,
            validate = viewModel::validateTriggerPrefix,
            onConfirm = { newPrefix ->
                if (viewModel.setTriggerPrefix(newPrefix)) {
                    showCustomTriggerDialog = false
                }
            },
            onDismiss = { showCustomTriggerDialog = false }
        )
    }

    // ── Clear History Confirmation Dialog ──
    if (showClearHistoryDialog) {
        ClearHistoryConfirmDialog(
            onConfirm = {
                viewModel.clearHistory()
                showClearHistoryDialog = false
            },
            onDismiss = { showClearHistoryDialog = false }
        )
    }
}

@Composable
private fun SelectorField(
    primaryText: String,
    secondaryText: String?,
    monospacePrimary: Boolean,
    onClick: () -> Unit,
    statusBadge: Pair<String, BadgeTone>? = null
) {
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Md),
        color = RephrazColors.SurfaceElevated,
        contentColor = RephrazColors.OnSurfaceElevated,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = primaryText,
                    style = if (monospacePrimary) RephrazTextStyles.MonoMd else RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurface,
                    softWrap = true
                )
                if (!secondaryText.isNullOrBlank()) {
                    Text(
                        text = secondaryText,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (statusBadge != null) {
                RephrazStatusBadge(
                    text = statusBadge.first,
                    tone = statusBadge.second
                )
            }

            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Select",
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun ProviderPickerDialog(
    activeProvider: Provider,
    onSelectProvider: (Provider) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.PageMargin),
            shape = RoundedCornerShape(RephrazRadius.Card),
            color = RephrazColors.SurfaceCard,
            contentColor = RephrazColors.OnSurfaceCard,
            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(RephrazSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Choose Provider",
                        style = RephrazTextStyles.TitleMd,
                        color = RephrazColors.OnSurface
                    )
                    RephrazIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        onClick = onDismiss,
                        containerColor = RephrazColors.SurfaceElevated
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                    Provider.entries.forEach { provider ->
                        val isSelected = provider == activeProvider
                        Surface(
                            onClick = { onSelectProvider(provider) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(RephrazRadius.Md),
                            color = if (isSelected) RephrazColors.MintContainer else RephrazColors.SurfaceElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isSelected) RephrazColors.Mint else RephrazColors.BorderSubtle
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
                                    text = provider.displayName,
                                    style = RephrazTextStyles.BodyMd,
                                    color = if (isSelected) {
                                        RephrazColors.OnMintContainer
                                    } else {
                                        RephrazColors.OnSurface
                                    }
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = RephrazColors.Mint,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelPickerDialog(
    provider: Provider,
    selectedModel: String,
    filteredModels: List<ModelDescriptor>,
    searchQuery: String,
    isRefreshing: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val normalizedSelected = ModelCatalog.normalizeModelId(selectedModel)
    // Deduplicate model IDs before LazyColumn.items(key = { it.id })
    val safeModels = remember(filteredModels) {
        filteredModels.distinctBy { it.id }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterXl)
                .heightIn(max = 580.dp),
            shape = RoundedCornerShape(RephrazRadius.Card),
            color = RephrazColors.SurfaceCard,
            contentColor = RephrazColors.OnSurfaceCard,
            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(RephrazSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                // Dialog header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = "Choose Model",
                            style = RephrazTextStyles.TitleMd,
                            color = RephrazColors.OnSurface
                        )
                        Text(
                            text = provider.displayName,
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                    ) {
                        RephrazSecondaryButton(
                            text = if (isRefreshing) "Refreshing…" else "Refresh",
                            onClick = onRefresh,
                            enabled = !isRefreshing,
                            leadingIcon = Icons.Rounded.Refresh,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        )
                        RephrazIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Close",
                            onClick = onDismiss,
                            containerColor = RephrazColors.SurfaceElevated
                        )
                    }
                }

                // Live filter input for long model catalogs
                RephrazSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = "Filter models…"
                )

                // Scrollable list of ALL text-generation models (zero cap, name-only rows, ordered best-first)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
                    contentPadding = PaddingValues(bottom = RephrazSpacing.GutterXs)
                ) {
                    if (safeModels.isEmpty()) {
                        item(key = "empty_models") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = RephrazSpacing.GutterXl),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        "No models matching \"$searchQuery\""
                                    } else {
                                        "No models loaded yet. Tap Refresh to fetch."
                                    },
                                    style = RephrazTextStyles.BodySm,
                                    color = RephrazColors.OnSurfaceMuted
                                )
                            }
                        }
                    } else {
                        items(
                            items = safeModels,
                            key = { it.id }
                        ) { model ->
                            val isSelected = ModelCatalog.normalizeModelId(model.id) == normalizedSelected

                            ModelOptionRow(
                                title = model.id,
                                isSelected = isSelected,
                                onClick = { onSelectModel(model.id) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelOptionRow(
    title: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (isSelected) RephrazColors.MintContainer else RephrazColors.SurfaceElevated
    val borderColor = if (isSelected) RephrazColors.Mint else RephrazColors.BorderSubtle
    val titleColor = if (isSelected) RephrazColors.OnMintContainer else RephrazColors.OnSurface

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Md),
        color = containerColor,
        contentColor = titleColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Text(
                text = title,
                style = RephrazTextStyles.MonoMd,
                color = titleColor,
                softWrap = true,
                modifier = Modifier.weight(1f)
            )

            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = RephrazColors.Mint,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun CustomTriggerSymbolDialog(
    currentPrefix: String,
    validate: (String) -> String?,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember {
        mutableStateOf(if (currentPrefix in PRESET_TRIGGER_SYMBOLS) "" else currentPrefix)
    }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun submit() {
        val err = validate(draft)
        if (err != null) {
            errorText = err
        } else {
            onConfirm(draft.trim())
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.PageMargin),
            shape = RoundedCornerShape(RephrazRadius.Card),
            color = RephrazColors.SurfaceCard,
            contentColor = RephrazColors.OnSurfaceCard,
            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(RephrazSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Custom Trigger Symbol",
                        style = RephrazTextStyles.TitleMd,
                        color = RephrazColors.OnSurface
                    )
                    RephrazIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        onClick = onDismiss,
                        containerColor = RephrazColors.SurfaceElevated
                    )
                }

                RephrazTextField(
                    value = draft,
                    onValueChange = {
                        draft = it.take(2)
                        errorText = null
                    },
                    label = "Symbol",
                    placeholder = "@",
                    helperText = "Use 1–2 symbols like @, ~, #, or :: (no letters, numbers, or spaces).",
                    errorText = errorText,
                    monospace = true,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submit() })
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(
                        RephrazSpacing.GutterSm,
                        Alignment.End
                    )
                ) {
                    RephrazSecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss
                    )
                    RephrazPrimaryButton(
                        text = "Save",
                        onClick = { submit() },
                        contentPadding = PaddingValues(
                            horizontal = RephrazSpacing.GutterLg,
                            vertical = RephrazSpacing.GutterSm
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun ClearHistoryConfirmDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.PageMargin),
            shape = RoundedCornerShape(RephrazRadius.Card),
            color = RephrazColors.SurfaceCard,
            contentColor = RephrazColors.OnSurfaceCard,
            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(RephrazSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Text(
                    text = "Clear history?",
                    style = RephrazTextStyles.TitleMd,
                    color = RephrazColors.OnSurface
                )
                Text(
                    text = "This removes all saved text replacements from this device. Your API keys and commands will not be affected.",
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurfaceMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(
                        RephrazSpacing.GutterSm,
                        Alignment.End
                    )
                ) {
                    RephrazSecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss
                    )
                    RephrazDestructiveButton(
                        text = "Clear History",
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}
