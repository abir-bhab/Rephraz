// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SettingsScreen.kt
package com.abirhasanakib.fixpop.ui.screen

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
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.ui.components.BadgeTone
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDestructiveButton
import com.abirhasanakib.fixpop.ui.components.FixPopDividedCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopIconButton
import com.abirhasanakib.fixpop.ui.components.FixPopPillChip
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSearchField
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopSectionHeader
import com.abirhasanakib.fixpop.ui.components.FixPopStatusBadge
import com.abirhasanakib.fixpop.ui.components.FixPopTextField
import com.abirhasanakib.fixpop.ui.components.FixPopToggleRow
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopRadius
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.delay

private val PRESET_TRIGGER_SYMBOLS = listOf("?", "!", "/")

/**
 * Calm Dark Settings screen (engine-backed controls only).
 *
 * Sections:
 * - Model: Provider selector, optional OpenAI/Ollama Base URL, live scrollable text-generation
 *   Model Picker (zero item cap), Refresh models action, and active/quota indicators.
 * - Writing: Speed pills (Fast / Balanced / Quality) applied to whichever model is chosen.
 * - Behaviour: Trigger Symbol (?, !, /, Custom) with automatic trigger migration.
 * - Privacy: Save History toggle (default ON) and Clear History with confirmation dialog (no Excluded Apps).
 * - About: FixPop, Version 1.0, credit, Guided Setup, Check for updates, Copy & Reset Diagnostics.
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

    val pinnedModel = pinnedModels[activeProvider]
    val visibleProviderModels = remember(activeProvider, availableModels, unavailableState, keysState) {
        viewModel.visibleAvailableModels(
            provider = activeProvider,
            modelsByProvider = availableModels,
            unavailableByKey = unavailableState
        )
    }
    // Item 9: real Auto model (never returns pinnedModel by shortcut)
    val autoModel = remember(activeProvider, speedMode, availableModels, unavailableState, quotaState, keysState, engineState) {
        viewModel.autoModelFor(activeProvider, unavailableState)
    }
    val effectiveModel = remember(activeProvider, speedMode, pinnedModels, availableModels, unavailableState, quotaState, keysState, engineState) {
        viewModel.effectiveModelFor(activeProvider, unavailableState)
    }
    val filteredModels = remember(activeProvider, availableModels, unavailableState, keysState, modelSearchQuery) {
        viewModel.filteredAvailableModels(
            provider = activeProvider,
            modelsByProvider = availableModels,
            query = modelSearchQuery,
            unavailableByKey = unavailableState
        )
    }

    val activeModelQuota = quotaState[ModelCatalog.normalizeModelId(effectiveModel)]
    val activeModelUnavailable = viewModel.isModelUnavailable(
        provider = activeProvider,
        modelId = effectiveModel,
        unavailableByKey = unavailableState
    )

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
                start = FixPopSpacing.PageMargin,
                end = FixPopSpacing.PageMargin,
                top = FixPopSpacing.GutterXl,
                bottom = 84.dp
            ),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
        ) {
            item(key = "header") {
                FixPopScreenHeader(title = "Settings")
            }

            // ── Model Section ──
            item(key = "model_section") {
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                    FixPopSectionHeader(title = "Model")

                    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
                        // Provider selector
                        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
                            Text(
                                text = "Provider",
                                style = FixPopTextStyles.LabelMd,
                                color = FixPopColors.OnSurfaceMuted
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
                            Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)) {
                                FixPopTextField(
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
                                    FixPopSecondaryButton(
                                        text = "Save URL",
                                        onClick = viewModel::saveOpenAiBaseUrl,
                                        enabled = openAiBaseUrl.isNotBlank()
                                    )
                                }
                            }
                        }

                        // Model selector + Refresh models action
                        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Model",
                                    style = FixPopTextStyles.LabelMd,
                                    color = FixPopColors.OnSurfaceMuted
                                )
                                FixPopSecondaryButton(
                                    text = if (isRefreshingModels) "Refreshing…" else "Refresh models",
                                    onClick = viewModel::refreshModels,
                                    enabled = !isRefreshingModels,
                                    leadingIcon = Icons.Rounded.Refresh,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }

                            val primaryModelLabel = if (pinnedModel == null) {
                                "Auto ($autoModel)"
                            } else {
                                pinnedModel
                            }
                            val modelStatusDetail = buildActiveModelSubtitle(
                                pinnedModel = pinnedModel,
                                totalModelsCount = visibleProviderModels.size,
                                quotaInfo = activeModelQuota,
                                isUnavailable = activeModelUnavailable
                            )

                            SelectorField(
                                primaryText = primaryModelLabel,
                                secondaryText = modelStatusDetail,
                                monospacePrimary = true,
                                statusBadge = when {
                                    activeModelUnavailable -> "Unavailable" to BadgeTone.DANGER
                                    activeModelQuota?.isExhausted == true -> "Limit reached" to BadgeTone.WARNING
                                    pinnedModel == null -> "Auto" to BadgeTone.MINT
                                    else -> "Pinned" to BadgeTone.MINT
                                },
                                onClick = {
                                    viewModel.clearModelSearchQuery()
                                    showModelPickerDialog = true
                                }
                            )
                        }

                        if (pinnedModel != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "Manually pinned for ${activeProvider.displayName}",
                                    style = FixPopTextStyles.BodySm,
                                    color = FixPopColors.OnSurfaceMuted,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(FixPopSpacing.GutterSm))
                                FixPopSecondaryButton(
                                    text = "Use Auto",
                                    onClick = viewModel::useAutoModel,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }

                        Text(
                            text = "If a model hits its daily limit or goes offline, FixPop automatically falls back to a working model.",
                            style = FixPopTextStyles.BodySm,
                            color = FixPopColors.OnSurfaceMuted
                        )
                    }
                }
            }

            // ── Writing / Speed Section (NO Writing Modes; applies to pinned or Auto model) ──
            item(key = "writing_section") {
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                    FixPopSectionHeader(title = "Writing")

                    FixPopCard(verticalSpacing = FixPopSpacing.GutterSm) {
                        Text(
                            text = "Speed",
                            style = FixPopTextStyles.BodyLg,
                            color = FixPopColors.OnSurface
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                        ) {
                            SpeedMode.entries.forEach { mode ->
                                FixPopPillChip(
                                    text = mode.displayName,
                                    selected = speedMode == mode,
                                    onClick = { viewModel.setSpeedMode(mode) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }

                        Text(
                            text = speedMode.subtitle,
                            style = FixPopTextStyles.BodySm,
                            color = FixPopColors.OnSurfaceMuted
                        )
                    }
                }
            }

            // ── Behaviour Section (Item 10: Trigger Symbol) ──
            item(key = "behaviour_section") {
                val isCustomPrefix = triggerPrefix !in PRESET_TRIGGER_SYMBOLS
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                    FixPopSectionHeader(title = "Behaviour")

                    FixPopCard(verticalSpacing = FixPopSpacing.GutterSm) {
                        Text(
                            text = "Trigger Symbol",
                            style = FixPopTextStyles.BodyLg,
                            color = FixPopColors.OnSurface
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                        ) {
                            PRESET_TRIGGER_SYMBOLS.forEach { symbol ->
                                FixPopPillChip(
                                    text = symbol,
                                    selected = triggerPrefix == symbol,
                                    onClick = { viewModel.setTriggerPrefix(symbol) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            FixPopPillChip(
                                text = "Custom",
                                selected = isCustomPrefix,
                                onClick = { showCustomTriggerDialog = true },
                                modifier = Modifier.weight(1.3f)
                            )
                        }

                        Text(
                            text = "Commands start with this symbol, e.g. ${triggerPrefix}fix",
                            style = FixPopTextStyles.BodySm,
                            color = FixPopColors.OnSurfaceMuted
                        )
                    }
                }
            }

            // ── Privacy Section (Item 18: Save History + Clear History; NO Excluded Apps) ──
            item(key = "privacy_section") {
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                    FixPopSectionHeader(title = "Privacy")

                    FixPopDividedCard {
                        FixPopToggleRow(
                            title = "Save History",
                            description = "Record new replacements on this device. Turning this off pauses recording without erasing existing entries.",
                            checked = saveHistoryEnabled,
                            onCheckedChange = viewModel::setSaveHistoryEnabled,
                            modifier = Modifier.padding(FixPopSpacing.CardPad)
                        )

                        FixPopDivider()

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showClearHistoryDialog = true }
                                .padding(FixPopSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Clear History",
                                style = FixPopTextStyles.BodyLg,
                                color = FixPopColors.Danger
                            )
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "Clear History",
                                tint = FixPopColors.Danger,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            // ── About Section (Quiet Last Section) ──
            item(key = "about_section") {
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                    FixPopSectionHeader(
                        title = "About",
                        titleColor = FixPopColors.OnSurfaceMuted
                    )

                    FixPopDividedCard {
                        // App Name, Version 1.0, and credit line (Item 11)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(FixPopSpacing.CardPad),
                            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = SettingsViewModel.APP_NAME,
                                    style = FixPopTextStyles.BodyMd,
                                    color = FixPopColors.OnSurface
                                )
                                Text(
                                    text = SettingsViewModel.VERSION_LABEL,
                                    style = FixPopTextStyles.BodySm,
                                    color = FixPopColors.OnSurfaceMuted
                                )
                            }
                            Text(
                                text = SettingsViewModel.LEGAL_ATTRIBUTION,
                                style = FixPopTextStyles.BodySm,
                                color = FixPopColors.OnSurfaceMuted
                            )
                        }

                        FixPopDivider()

                        // Guided Setup
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onNavigateToOnboarding)
                                .padding(FixPopSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Guided Setup",
                                style = FixPopTextStyles.BodyMd,
                                color = FixPopColors.OnSurface
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Open Guided Setup",
                                tint = FixPopColors.OnSurfaceMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        FixPopDivider()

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
                                .padding(FixPopSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "Check for updates",
                                style = FixPopTextStyles.BodyMd,
                                color = FixPopColors.OnSurface
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                contentDescription = "Check for updates",
                                tint = FixPopColors.OnSurfaceMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        FixPopDivider()

                        // Copy Diagnostics & Reset diagnostics (Item 5)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(FixPopSpacing.CardPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                        ) {
                            FixPopSecondaryButton(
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
                                        ClipData.newPlainText("FixPop Diagnostics", report)
                                    )
                                    diagnosticsCopied = true
                                    localFeedback = "Diagnostics copied"
                                },
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(
                                    horizontal = FixPopSpacing.GutterMd,
                                    vertical = FixPopSpacing.GutterSm
                                )
                            )
                            FixPopSecondaryButton(
                                text = "Reset diagnostics",
                                leadingIcon = Icons.Rounded.Refresh,
                                onClick = viewModel::resetDiagnostics,
                                modifier = Modifier.weight(1f),
                                contentPadding = PaddingValues(
                                    horizontal = FixPopSpacing.GutterMd,
                                    vertical = FixPopSpacing.GutterSm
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
                .padding(horizontal = FixPopSpacing.PageMargin, vertical = FixPopSpacing.GutterLg),
            enter = fadeIn() + slideInVertically(initialOffsetY = { it / 2 }),
            exit = fadeOut() + slideOutVertically(targetOffsetY = { it / 2 })
        ) {
            displayedBannerMessage?.let { message ->
                Surface(
                    shape = CircleShape,
                    color = FixPopColors.SurfaceElevated,
                    contentColor = FixPopColors.OnSurface,
                    border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier.padding(
                            horizontal = FixPopSpacing.GutterLg,
                            vertical = FixPopSpacing.GutterSm
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = FixPopColors.Mint,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = message,
                            style = FixPopTextStyles.LabelMd,
                            color = FixPopColors.OnSurface,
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

    // ── Scrollable Model Picker Dialog (ALL text models selectable, zero item cap) ──
    if (showModelPickerDialog) {
        ModelPickerDialog(
            provider = activeProvider,
            autoModel = autoModel,
            pinnedModel = pinnedModel,
            totalModelsCount = visibleProviderModels.size,
            filteredModels = filteredModels,
            searchQuery = modelSearchQuery,
            isRefreshing = isRefreshingModels,
            quotaState = quotaState,
            isModelUnavailable = { modelId ->
                viewModel.isModelUnavailable(activeProvider, modelId, unavailableState)
            },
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
        shape = RoundedCornerShape(FixPopRadius.Md),
        color = FixPopColors.SurfaceElevated,
        contentColor = FixPopColors.OnSurfaceElevated,
        border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FixPopSpacing.GutterLg, vertical = FixPopSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = primaryText,
                    style = if (monospacePrimary) FixPopTextStyles.MonoMd else FixPopTextStyles.BodyMd,
                    color = FixPopColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!secondaryText.isNullOrBlank()) {
                    Text(
                        text = secondaryText,
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (statusBadge != null) {
                FixPopStatusBadge(
                    text = statusBadge.first,
                    tone = statusBadge.second
                )
            }

            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = "Select",
                tint = FixPopColors.OnSurfaceMuted,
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
                .padding(horizontal = FixPopSpacing.PageMargin),
            shape = RoundedCornerShape(FixPopRadius.Card),
            color = FixPopColors.SurfaceCard,
            contentColor = FixPopColors.OnSurfaceCard,
            border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(FixPopSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Choose Provider",
                        style = FixPopTextStyles.TitleMd,
                        color = FixPopColors.OnSurface
                    )
                    FixPopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        onClick = onDismiss,
                        containerColor = FixPopColors.SurfaceElevated
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)) {
                    Provider.entries.forEach { provider ->
                        val isSelected = provider == activeProvider
                        Surface(
                            onClick = { onSelectProvider(provider) },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(FixPopRadius.Md),
                            color = if (isSelected) FixPopColors.MintContainer else FixPopColors.SurfaceElevated,
                            border = BorderStroke(
                                width = 1.dp,
                                color = if (isSelected) FixPopColors.Mint else FixPopColors.BorderSubtle
                            ),
                            shadowElevation = 0.dp,
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        horizontal = FixPopSpacing.GutterLg,
                                        vertical = FixPopSpacing.GutterMd
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = provider.displayName,
                                    style = FixPopTextStyles.BodyMd,
                                    color = if (isSelected) {
                                        FixPopColors.OnMintContainer
                                    } else {
                                        FixPopColors.OnSurface
                                    }
                                )
                                if (isSelected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = "Selected",
                                        tint = FixPopColors.Mint,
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
    autoModel: String,
    pinnedModel: String?,
    totalModelsCount: Int,
    filteredModels: List<ModelDescriptor>,
    searchQuery: String,
    isRefreshing: Boolean,
    quotaState: Map<String, ModelQuotaInfo>,
    isModelUnavailable: (String) -> Boolean,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String?) -> Unit,
    onDismiss: () -> Unit
) {
    // Item 0: deduplicate model IDs before LazyColumn.items(key = { it.id })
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
                .padding(horizontal = FixPopSpacing.GutterLg, vertical = FixPopSpacing.GutterXl)
                .heightIn(max = 580.dp),
            shape = RoundedCornerShape(FixPopRadius.Card),
            color = FixPopColors.SurfaceCard,
            contentColor = FixPopColors.OnSurfaceCard,
            border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(FixPopSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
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
                            style = FixPopTextStyles.TitleMd,
                            color = FixPopColors.OnSurface
                        )
                        Text(
                            text = "${provider.displayName} · $totalModelsCount models",
                            style = FixPopTextStyles.BodySm,
                            color = FixPopColors.OnSurfaceMuted
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
                    ) {
                        FixPopSecondaryButton(
                            text = if (isRefreshing) "Refreshing…" else "Refresh",
                            onClick = onRefresh,
                            enabled = !isRefreshing,
                            leadingIcon = Icons.Rounded.Refresh,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        )
                        FixPopIconButton(
                            icon = Icons.Rounded.Close,
                            contentDescription = "Close",
                            onClick = onDismiss,
                            containerColor = FixPopColors.SurfaceElevated
                        )
                    }
                }

                // Live filter input for long model catalogs
                FixPopSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = "Filter models…"
                )

                // Scrollable list of ALL text-generation models (zero cap)
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm),
                    contentPadding = PaddingValues(bottom = FixPopSpacing.GutterXs)
                ) {
                    if (searchQuery.isBlank()) {
                        item(key = "auto_option") {
                            val isAutoSelected = pinnedModel == null
                            // Item 9: ALWAYS show real autoModel, NEVER the pinned model
                            ModelOptionRow(
                                title = "Auto ($autoModel)",
                                subtitle = "Picks the best working model with automatic fallback",
                                isSelected = isAutoSelected,
                                badge = if (isAutoSelected) "Active" to BadgeTone.MINT else null,
                                onClick = { onSelectModel(null) }
                            )
                        }
                    }

                    if (safeModels.isEmpty()) {
                        item(key = "empty_models") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = FixPopSpacing.GutterXl),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (searchQuery.isNotBlank()) {
                                        "No models matching \"$searchQuery\""
                                    } else {
                                        "No models loaded yet. Tap Refresh to fetch."
                                    },
                                    style = FixPopTextStyles.BodySm,
                                    color = FixPopColors.OnSurfaceMuted
                                )
                            }
                        }
                    } else {
                        items(
                            items = safeModels,
                            key = { it.id }
                        ) { model ->
                            val isPinned = pinnedModel == model.id
                            val isEffectiveInAuto = pinnedModel == null && autoModel == model.id
                            val unavailable = isModelUnavailable(model.id)
                            val quotaInfo = quotaState[ModelCatalog.normalizeModelId(model.id)]

                            val subtitleParts = buildList {
                                if (model.displayName.isNotBlank() &&
                                    !model.displayName.equals(model.id, ignoreCase = true)
                                ) {
                                    add(model.displayName)
                                }
                                if (isEffectiveInAuto) {
                                    add("Active in Auto")
                                }
                            }

                            val statusBadge = resolveModelBadge(
                                model = model,
                                quotaInfo = quotaInfo,
                                isUnavailable = unavailable
                            )

                            ModelOptionRow(
                                title = model.id,
                                subtitle = subtitleParts.joinToString(" · ").ifEmpty { null },
                                isSelected = isPinned,
                                badge = statusBadge,
                                dimmed = unavailable,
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
    subtitle: String?,
    isSelected: Boolean,
    badge: Pair<String, BadgeTone>?,
    dimmed: Boolean = false,
    onClick: () -> Unit
) {
    val containerColor = if (isSelected) FixPopColors.MintContainer else FixPopColors.SurfaceElevated
    val borderColor = if (isSelected) FixPopColors.Mint else FixPopColors.BorderSubtle
    val titleColor = when {
        isSelected -> FixPopColors.OnMintContainer
        dimmed -> FixPopColors.OnSurfaceMuted
        else -> FixPopColors.OnSurface
    }

    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(FixPopRadius.Md),
        color = containerColor,
        contentColor = titleColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FixPopSpacing.GutterLg, vertical = FixPopSpacing.GutterMd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = FixPopTextStyles.MonoMd,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = FixPopTextStyles.BodySm,
                        color = if (isSelected) {
                            FixPopColors.OnMintContainer.copy(alpha = 0.85f)
                        } else {
                            FixPopColors.OnSurfaceMuted
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            if (badge != null) {
                FixPopStatusBadge(
                    text = badge.first,
                    tone = badge.second
                )
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = "Selected",
                    tint = FixPopColors.Mint,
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
                .padding(horizontal = FixPopSpacing.PageMargin),
            shape = RoundedCornerShape(FixPopRadius.Card),
            color = FixPopColors.SurfaceCard,
            contentColor = FixPopColors.OnSurfaceCard,
            border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(FixPopSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Custom Trigger Symbol",
                        style = FixPopTextStyles.TitleMd,
                        color = FixPopColors.OnSurface
                    )
                    FixPopIconButton(
                        icon = Icons.Rounded.Close,
                        contentDescription = "Close",
                        onClick = onDismiss,
                        containerColor = FixPopColors.SurfaceElevated
                    )
                }

                FixPopTextField(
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
                        FixPopSpacing.GutterSm,
                        Alignment.End
                    )
                ) {
                    FixPopSecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss
                    )
                    FixPopPrimaryButton(
                        text = "Save",
                        onClick = { submit() },
                        contentPadding = PaddingValues(
                            horizontal = FixPopSpacing.GutterLg,
                            vertical = FixPopSpacing.GutterSm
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
                .padding(horizontal = FixPopSpacing.PageMargin),
            shape = RoundedCornerShape(FixPopRadius.Card),
            color = FixPopColors.SurfaceCard,
            contentColor = FixPopColors.OnSurfaceCard,
            border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
            shadowElevation = 0.dp,
            tonalElevation = 0.dp
        ) {
            Column(
                modifier = Modifier.padding(FixPopSpacing.CardPad),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
            ) {
                Text(
                    text = "Clear history?",
                    style = FixPopTextStyles.TitleMd,
                    color = FixPopColors.OnSurface
                )
                Text(
                    text = "This removes all saved text replacements from this device. Your API keys and commands will not be affected.",
                    style = FixPopTextStyles.BodyMd,
                    color = FixPopColors.OnSurfaceMuted
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(
                        FixPopSpacing.GutterSm,
                        Alignment.End
                    )
                ) {
                    FixPopSecondaryButton(
                        text = "Cancel",
                        onClick = onDismiss
                    )
                    FixPopDestructiveButton(
                        text = "Clear History",
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}

private fun buildActiveModelSubtitle(
    pinnedModel: String?,
    totalModelsCount: Int,
    quotaInfo: ModelQuotaInfo?,
    isUnavailable: Boolean
): String {
    val parts = mutableListOf<String>()
    when {
        isUnavailable -> parts.add("Unavailable for this key")
        quotaInfo?.isExhausted == true -> parts.add("Daily limit reached")
        quotaInfo != null && quotaInfo.successCount == 0 && quotaInfo.failedCount > 0 ->
            parts.add("0 worked · ${quotaInfo.failedCount} tried")
        quotaInfo != null && quotaInfo.dailyLimit != null && quotaInfo.dailyLimit > 0 ->
            parts.add("${quotaInfo.successCount} of ${quotaInfo.dailyLimit} used today")
        quotaInfo != null && quotaInfo.successCount > 0 ->
            parts.add("${quotaInfo.successCount} used today")
        pinnedModel != null -> parts.add("Pinned")
        else -> parts.add("Automatic")
    }
    if (totalModelsCount > 0) {
        parts.add("$totalModelsCount available")
    }
    return parts.joinToString(" · ")
}

private fun resolveModelBadge(
    model: ModelDescriptor,
    quotaInfo: ModelQuotaInfo?,
    isUnavailable: Boolean
): Pair<String, BadgeTone>? {
    if (isUnavailable) return "Unavailable" to BadgeTone.DANGER
    if (quotaInfo?.isExhausted == true) return "Limit reached" to BadgeTone.WARNING
    if (model.dailyFreeLimit == 0) return "0 free/day" to BadgeTone.WARNING
    if (quotaInfo != null && quotaInfo.successCount == 0 && quotaInfo.failedCount > 0) {
        return "0 worked · ${quotaInfo.failedCount} tried" to BadgeTone.WARNING
    }
    if (quotaInfo != null && quotaInfo.successCount > 0) {
        val label = if (quotaInfo.dailyLimit != null && quotaInfo.dailyLimit > 0) {
            "${quotaInfo.successCount}/${quotaInfo.dailyLimit}"
        } else {
            "${quotaInfo.successCount} used"
        }
        return label to BadgeTone.NEUTRAL
    }
    val limit = model.dailyFreeLimit
    if (limit != null && limit > 0) {
        return "$limit/day" to BadgeTone.NEUTRAL
    }
    return null
}
