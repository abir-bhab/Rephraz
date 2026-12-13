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
import androidx.compose.foundation.layout.height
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelDescriptor
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazIconButton
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSearchField
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.rephraz.ui.viewmodel.SettingsViewModel
import kotlinx.coroutines.delay

private val PRESET_TRIGGER_SYMBOLS = listOf("?", "!", "#")

/**
 * Calm Dark Settings screen matching final HTML Screen 19 + 13 Dec 2026 Model Picker update.
 *
 * Panels:
 * 1. Model: Provider dropdown, optional OpenAI/Ollama Server URL, name-only Model row with
 *    Selected + chevron, and Refresh models action. Choose Model picker shows used count +
 *    amber "Limit reached" for exhausted models in deterministic best-first order.
 * 2. Writing: 3-part Speed pill bar (mint selected), Trigger Symbol (? ! # Custom, 40dp height),
 *    and live Example line.
 * 3. Privacy: Save History switch + Clear History & Usage with exact confirmation popup.
 * 4. About: Setup & Permissions, Check for updates, Diagnostics (Copy / Reset), Rephraz 1.0 credit.
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToSetupPermissions: () -> Unit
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
                top = RephrazSpacing.GutterLg,
                bottom = 28.dp
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)
        ) {
            item(key = "header") {
                RephrazScreenHeader(title = "Settings")
            }

            // ── PANEL 1: Model ──
            item(key = "model_panel") {
                RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                    Text(
                        text = "Model",
                        style = RephrazTextStyles.TitleMd,
                        color = RephrazColors.OnSurface
                    )

                    // Provider selector
                    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                        Text(
                            text = "Provider",
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                        Surface(
                            onClick = { showProviderDialog = true },
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(RephrazRadius.Md),
                            color = RephrazColors.SurfaceElevated,
                            contentColor = RephrazColors.OnSurface,
                            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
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
                                    text = activeProvider.displayName,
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

                    // Model row (name-only, never breaks mid-word, Selected never squeezes name)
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
                            Text(
                                text = if (isRefreshingModels) "Refreshing..." else "Refresh models",
                                style = RephrazTextStyles.LabelMd,
                                color = RephrazColors.Mint,
                                modifier = Modifier
                                    .clickable(enabled = !isRefreshingModels) {
                                        viewModel.refreshModels()
                                    }
                                    .padding(vertical = 2.dp)
                            )
                        }

                        SettingsModelSelectorRow(
                            modelName = effectiveModel,
                            onClick = {
                                viewModel.clearModelSearchQuery()
                                showModelPickerDialog = true
                            }
                        )
                    }
                }
            }

            // ── PANEL 2: Writing ──
            item(key = "writing_panel") {
                val isCustomPrefix = triggerPrefix !in PRESET_TRIGGER_SYMBOLS
                val speedSubtitle = when (speedMode) {
                    SpeedMode.FAST -> "Fast answers in under a second"
                    SpeedMode.BALANCED -> "Balanced speed and quality"
                    SpeedMode.QUALITY -> "Best quality, takes a bit longer"
                }

                RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                    Text(
                        text = "Writing",
                        style = RephrazTextStyles.TitleMd,
                        color = RephrazColors.OnSurface
                    )

                    // Speed segmented pill bar (active = solid mint with dark text)
                    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                        Text(
                            text = "Speed",
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurfaceMuted
                        )

                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = CircleShape,
                            color = RephrazColors.SurfaceElevated,
                            border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                            shadowElevation = 0.dp,
                            tonalElevation = 0.dp
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                SpeedMode.entries.forEach { mode ->
                                    val selected = speedMode == mode
                                    Surface(
                                        onClick = { viewModel.setSpeedMode(mode) },
                                        modifier = Modifier.weight(1f),
                                        shape = CircleShape,
                                        color = if (selected) RephrazColors.Mint else Color.Transparent,
                                        contentColor = if (selected) {
                                            RephrazColors.OnMint
                                        } else {
                                            RephrazColors.OnSurfaceMuted
                                        },
                                        shadowElevation = 0.dp,
                                        tonalElevation = 0.dp
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 7.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = mode.displayName,
                                                style = RephrazTextStyles.LabelMd,
                                                color = if (selected) {
                                                    RephrazColors.OnMint
                                                } else {
                                                    RephrazColors.OnSurfaceMuted
                                                },
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        Text(
                            text = speedSubtitle,
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    RephrazDivider()

                    // Trigger Symbol (? ! # Custom — 4 equal-height 40dp chips)
                    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                        Text(
                            text = "Trigger Symbol",
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurfaceMuted
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            PRESET_TRIGGER_SYMBOLS.forEach { symbol ->
                                TriggerSymbolChip(
                                    label = symbol,
                                    selected = triggerPrefix == symbol,
                                    onClick = { viewModel.setTriggerPrefix(symbol) },
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            TriggerSymbolChip(
                                label = if (isCustomPrefix) triggerPrefix else "Custom",
                                selected = isCustomPrefix,
                                mutedWhenUnselected = !isCustomPrefix,
                                onClick = { showCustomTriggerDialog = true },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Text(
                            text = buildAnnotatedString {
                                append("Example: ")
                                withStyle(
                                    SpanStyle(
                                        fontFamily = SourceCodeProFontFamily,
                                        color = RephrazColors.Mint
                                    )
                                ) {
                                    append("${triggerPrefix}fix")
                                }
                            },
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }
            }

            // ── PANEL 3: Privacy ──
            item(key = "privacy_panel") {
                RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                    Text(
                        text = "Privacy",
                        style = RephrazTextStyles.TitleMd,
                        color = RephrazColors.OnSurface
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                        ) {
                            Text(
                                text = "Save History",
                                style = RephrazTextStyles.TitleSm,
                                color = RephrazColors.OnSurface
                            )
                            Text(
                                text = "On this device only. Turning it off just pauses. Your entries stay.",
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }
                        Switch(
                            checked = saveHistoryEnabled,
                            onCheckedChange = viewModel::setSaveHistoryEnabled,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = RephrazColors.OnMint,
                                checkedTrackColor = RephrazColors.Mint,
                                checkedBorderColor = Color.Transparent,
                                uncheckedThumbColor = RephrazColors.OnSurfaceMuted,
                                uncheckedTrackColor = RephrazColors.SurfaceElevated,
                                uncheckedBorderColor = RephrazColors.BorderSubtle
                            )
                        )
                    }

                    RephrazDivider()

                    Text(
                        text = "Clear History & Usage",
                        style = RephrazTextStyles.LabelLg,
                        color = RephrazColors.Danger,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showClearHistoryDialog = true }
                            .padding(vertical = 2.dp)
                            .testTag("settings_clear_history_usage")
                    )
                }
            }

            // ── PANEL 4: About ──
            item(key = "about_panel") {
                RephrazDividedCard {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(RephrazSpacing.CardPad)
                    ) {
                        Text(
                            text = "About",
                            style = RephrazTextStyles.TitleMd,
                            color = RephrazColors.OnSurface
                        )
                    }

                    RephrazDivider()

                    // Setup & Permissions
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onNavigateToSetupPermissions)
                            .padding(horizontal = RephrazSpacing.CardPad, vertical = 14.dp)
                            .testTag("settings_setup_permissions_row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Setup & Permissions",
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurface
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = "Open Setup and Permissions",
                            tint = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    RephrazDivider()

                    // Check for updates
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
                            .padding(horizontal = RephrazSpacing.CardPad, vertical = 14.dp),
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

                    // Diagnostics (Copy / Reset)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = RephrazSpacing.CardPad, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Diagnostics",
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurface
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                        ) {
                            Text(
                                text = if (diagnosticsCopied) "Copied" else "Copy",
                                style = RephrazTextStyles.LabelMd,
                                color = RephrazColors.Mint,
                                modifier = Modifier
                                    .clickable {
                                        val report = viewModel.exportDiagnosticsReport()
                                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                                        clipboard?.setPrimaryClip(
                                            ClipData.newPlainText("Rephraz Diagnostics", report)
                                        )
                                        diagnosticsCopied = true
                                        localFeedback = "Diagnostics copied"
                                    }
                                    .padding(vertical = 2.dp)
                            )
                            Text(
                                text = "Reset",
                                style = RephrazTextStyles.LabelMd,
                                color = RephrazColors.OnSurfaceMuted,
                                modifier = Modifier
                                    .clickable { viewModel.resetDiagnostics() }
                                    .padding(vertical = 2.dp)
                            )
                        }
                    }

                    RephrazDivider()

                    // Version & Credit footer
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(RephrazSpacing.CardPad),
                        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                    ) {
                        Text(
                            text = SettingsViewModel.VERSION_LABEL,
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurface
                        )
                        Text(
                            text = SettingsViewModel.LEGAL_ATTRIBUTION,
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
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

    // ── Choose Model Picker Dialog (13 Dec 2026: shows used count & amber Limit reached) ──
    if (showModelPickerDialog) {
        ModelPickerDialog(
            provider = activeProvider,
            selectedModel = effectiveModel,
            filteredModels = filteredModels,
            quotaState = quotaState,
            modelUsageFor = viewModel::modelUsageFor,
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

    // ── Custom Trigger Symbol Dialog ──
    if (showCustomTriggerDialog) {
        CustomTriggerSymbolDialog(
            currentPrefix = triggerPrefix,
            validate = viewModel::validateTriggerPrefix,
            onConfirm = { newPrefix ->
                if (viewModel.setTriggerPrefix(newPrefix)) {
                    showCustomTriggerDialog = false
                }
            },
            onClearToDefault = {
                viewModel.setTriggerPrefix("?")
                showCustomTriggerDialog = false
            },
            onDismiss = { showCustomTriggerDialog = false }
        )
    }

    // ── Clear History & Usage Confirmation Popup (exact copy from README) ──
    if (showClearHistoryDialog) {
        ClearHistoryAndUsageDialog(
            onConfirm = {
                viewModel.clearHistoryAndUsage()
                showClearHistoryDialog = false
            },
            onDismiss = { showClearHistoryDialog = false }
        )
    }
}

@Composable
private fun SettingsModelSelectorRow(
    modelName: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("settings_model_selector"),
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
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Text(
                text = modelName.replace("-", "-\u200B"),
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurface,
                softWrap = true,
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics { text = AnnotatedString(modelName) }
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
            ) {
                Text(
                    text = "Selected",
                    style = RephrazTextStyles.LabelSm,
                    color = RephrazColors.Mint,
                    maxLines = 1,
                    softWrap = false
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "Choose model",
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

@Composable
private fun TriggerSymbolChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    mutedWhenUnselected: Boolean = false
) {
    val bg = if (selected) RephrazColors.MintContainer else RephrazColors.SurfaceElevated
    val border = if (selected) RephrazColors.Mint else RephrazColors.BorderSubtle
    val textColor = when {
        selected -> RephrazColors.OnMintContainer
        mutedWhenUnselected -> RephrazColors.OnSurfaceMuted
        else -> RephrazColors.OnSurface
    }

    Surface(
        onClick = onClick,
        modifier = modifier.height(40.dp),
        shape = CircleShape,
        color = bg,
        contentColor = textColor,
        border = BorderStroke(1.dp, border),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Box(
            modifier = Modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = RephrazTextStyles.LabelMd,
                color = textColor,
                maxLines = 1,
                softWrap = false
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
    quotaState: Map<String, ModelQuotaInfo>,
    modelUsageFor: (String, Map<String, ModelQuotaInfo>) -> Pair<Int, Boolean>,
    searchQuery: String,
    isRefreshing: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onRefresh: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val normalizedSelected = ModelCatalog.normalizeModelId(selectedModel)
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
                            text = if (isRefreshing) "Refreshing..." else "Refresh",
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

                RephrazSearchField(
                    value = searchQuery,
                    onValueChange = onSearchQueryChange,
                    placeholder = "Filter models..."
                )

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
                            val (usedCount, isLimitReached) = modelUsageFor(model.id, quotaState)

                            ModelOptionRow(
                                title = model.id,
                                usedCount = usedCount,
                                isLimitReached = isLimitReached,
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
    usedCount: Int,
    isLimitReached: Boolean,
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
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title.replace("-", "-\u200B"),
                    style = RephrazTextStyles.MonoMd,
                    color = titleColor,
                    softWrap = true,
                    modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(title) }
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    Text(
                        text = "$usedCount used",
                        style = RephrazTextStyles.LabelSm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    if (isLimitReached) {
                        Text(
                            text = "Limit reached",
                            style = RephrazTextStyles.LabelSm,
                            color = RephrazColors.Warning
                        )
                    }
                }
            }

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
    onClearToDefault: () -> Unit,
    onDismiss: () -> Unit
) {
    val isCurrentlyCustom = currentPrefix !in PRESET_TRIGGER_SYMBOLS
    var draft by remember {
        mutableStateOf(if (isCurrentlyCustom) currentPrefix else "")
    }
    var errorText by remember { mutableStateOf<String?>(null) }

    fun submit() {
        if (draft.trim().isEmpty()) {
            onClearToDefault()
            return
        }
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
                    helperText = "Use 1 or 2 symbols like @, ~, /, or :: (no letters, numbers, or spaces). Leave empty to reset.",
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
                    if (isCurrentlyCustom) {
                        RephrazSecondaryButton(
                            text = "Clear",
                            onClick = onClearToDefault
                        )
                    } else {
                        RephrazSecondaryButton(
                            text = "Cancel",
                            onClick = onDismiss
                        )
                    }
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
private fun ClearHistoryAndUsageDialog(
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
                    text = "Clear history and usage?",
                    style = RephrazTextStyles.TitleMd,
                    color = RephrazColors.OnSurface
                )
                Text(
                    text = "This deletes all history entries and resets every usage count to zero. This cannot be undone.",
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
                        text = "Clear everything",
                        onClick = onConfirm
                    )
                }
            }
        }
    }
}
