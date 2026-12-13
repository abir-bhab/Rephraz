// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/CommandsScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.local.CommandsTransferCodec
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazEmptyState
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSearchField
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSectionHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSegmentedControl
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.BuiltInCommandInfo
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsSegment
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_IMPORT_FILE_BYTES = 1_048_576

/**
 * Commands tab screen hosting the 3-segment Calm Dark experience:
 * `Commands`, `Playground`, and `Snippets`.
 */
@Composable
fun CommandsScreen(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val context = LocalContext.current
    val selectedSegment by viewModel.selectedSegment.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val scrollState = rememberScrollState()

    LaunchedEffect(toastMessage) {
        toastMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    LaunchedEffect(selectedSegment) {
        scrollState.scrollTo(0)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scrollState)
            .padding(horizontal = RephrazSpacing.PageMargin),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
    ) {
        Spacer(modifier = Modifier.height(RephrazSpacing.GutterSm))

        // Header + 3-Tab Segmented Control
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)) {
            RephrazScreenHeader(title = "Commands")
            RephrazSegmentedControl(
                options = CommandsSegment.entries.map { it.label },
                selectedIndex = selectedSegment.ordinal,
                onSelect = { idx -> viewModel.selectSegment(CommandsSegment.entries[idx]) }
            )
        }

        AnimatedContent(
            targetState = selectedSegment,
            transitionSpec = {
                fadeIn(
                    animationSpec = tween(
                        durationMillis = RephrazMotion.SurfaceEnterMs,
                        easing = RephrazMotion.EnterEasing
                    )
                ) togetherWith fadeOut(
                    animationSpec = tween(
                        durationMillis = RephrazMotion.SurfaceExitMs,
                        easing = RephrazMotion.ExitEasing
                    )
                )
            },
            label = "commandsSegmentContent"
        ) { segment ->
            when (segment) {
                CommandsSegment.COMMANDS -> CommandsTabContent(viewModel = viewModel)
                CommandsSegment.PLAYGROUND -> PlaygroundPanel(viewModel = viewModel)
                CommandsSegment.SNIPPETS -> SnippetsSection(
                    viewModel = viewModel,
                    onNavigateToAddSnippet = onNavigateToAddSnippet
                )
            }
        }

        Spacer(modifier = Modifier.height(RephrazSpacing.GutterXl))
    }
}

@Composable
private fun CommandsTabContent(
    viewModel: CommandsViewModel
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()
    val builtInCommands by viewModel.filteredBuiltInCommands.collectAsStateWithLifecycle()
    val aiCommands by viewModel.filteredAiCommands.collectAsStateWithLifecycle()
    val commandForm by viewModel.commandForm.collectAsStateWithLifecycle()
    val importError by viewModel.importError.collectAsStateWithLifecycle()
    val importSummary by viewModel.importSummary.collectAsStateWithLifecycle()

    // SAF Export: creates rephraz-commands.json (commands & snippets ONLY — never keys)
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val jsonPayload = viewModel.buildExportJson()
                val wrote = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri, "wt")
                        ?: context.contentResolver.openOutputStream(uri)
                    stream?.use { out ->
                        out.bufferedWriter(Charsets.UTF_8).use { writer ->
                            writer.write(jsonPayload)
                        }
                        true
                    } ?: false
                }
                if (wrote) {
                    viewModel.reportExportSucceeded()
                } else {
                    viewModel.reportFileTransferFailed("Could not write export file")
                }
            } catch (_: Exception) {
                viewModel.reportFileTransferFailed("Could not export commands")
            }
        }
    }

    // SAF Import: strictly validates Rephraz commands JSON schema
    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val rawJson = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        val buffer = ByteArray(MAX_IMPORT_FILE_BYTES + 1)
                        var totalRead = 0
                        while (totalRead < buffer.size) {
                            val count = input.read(buffer, totalRead, buffer.size - totalRead)
                            if (count == -1) break
                            totalRead += count
                        }
                        if (totalRead > MAX_IMPORT_FILE_BYTES) {
                            ""
                        } else {
                            String(buffer, 0, totalRead, Charsets.UTF_8)
                        }
                    }
                }
                if (rawJson != null) {
                    viewModel.importCommandsJson(rawJson)
                } else {
                    viewModel.reportFileTransferFailed("Could not read selected file")
                }
            } catch (_: Exception) {
                viewModel.reportFileTransferFailed("Could not read selected file")
            }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
    ) {
        // 1. Search Bar
        RephrazSearchField(
            value = searchQuery,
            onValueChange = viewModel::updateSearchQuery,
            placeholder = "Search commands..."
        )

        // 2. Built-in Section (ONLY ?fix, ?cut, ?undo, ?redo — NO Edit, NO Delete)
        if (builtInCommands.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                RephrazSectionHeader(title = "Built-in")
                RephrazDividedCard {
                    builtInCommands.forEachIndexed { index, cmd ->
                        BuiltInCommandRow(
                            command = cmd,
                            onTest = { viewModel.openPlayground(trigger = cmd.trigger) }
                        )
                        if (index < builtInCommands.lastIndex) {
                            RephrazDivider()
                        }
                    }
                }
            }
        }

        // 3. Your Commands Section (Export/Import + Import Error + Flat List)
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
            RephrazSectionHeader(
                title = "Your Commands",
                subtitle = CommandsTransferCodec.HELPER_TEXT
            )

            // Export & Import side-by-side pills
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                ) {
                    TransferActionPill(
                        label = "Export",
                        icon = Icons.Rounded.Upload,
                        onClick = { exportLauncher.launch(CommandsTransferCodec.EXPORT_FILENAME) },
                        modifier = Modifier.weight(1f)
                    )
                    TransferActionPill(
                        label = "Import",
                        icon = Icons.Rounded.Download,
                        onClick = {
                            importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "Export creates a file named ${CommandsTransferCodec.EXPORT_FILENAME}",
                    style = RephrazTextStyles.LabelSm,
                    color = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.padding(horizontal = RephrazSpacing.GutterXs)
                )
            }

            // Commands — Import Error state card
            AnimatedVisibility(
                visible = importError != null,
                enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)) +
                    expandVertically(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)),
                exit = fadeOut(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing)) +
                    shrinkVertically(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing))
            ) {
                ImportErrorCard(
                    message = importError ?: CommandsTransferCodec.INVALID_FILE_ERROR,
                    onDismiss = viewModel::dismissImportError
                )
            }

            // Commands — Import Summary card (skipped duplicates + similarity warnings, Item 3 rule 7)
            AnimatedVisibility(
                visible = importSummary != null,
                enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)) +
                    expandVertically(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)),
                exit = fadeOut(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing)) +
                    shrinkVertically(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing))
            ) {
                importSummary?.let { summary ->
                    ImportSummaryCard(
                        summary = summary,
                        onDismiss = viewModel::dismissImportSummary
                    )
                }
            }

            // Flat list of all other preset + custom AI commands
            if (aiCommands.isEmpty()) {
                val emptyMessage = if (searchQuery.isNotBlank()) {
                    "No commands match \"${searchQuery.trim()}\"."
                } else {
                    "No commands here yet. Add a custom command below or restore defaults."
                }
                RephrazEmptyState(message = emptyMessage)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)) {
                    aiCommands.forEach { command ->
                        key(command.id) {
                            EditableCommandCard(
                                command = command,
                                onTest = { viewModel.openPlayground(trigger = command.trigger) },
                                onEdit = { viewModel.openEditCommand(command) },
                                onDelete = { viewModel.deleteCommand(command) }
                            )
                        }
                    }
                }
            }
        }

        // 4. Add Custom Command Card (Collapsed by default, NO Speed field per D3)
        AddCustomCommandCard(
            form = commandForm,
            triggerPrefix = triggerPrefix,
            onToggleExpanded = viewModel::toggleAddCommandExpanded,
            onTriggerChange = viewModel::updateCommandTrigger,
            onBodyChange = viewModel::updateCommandBody,
            onSave = viewModel::saveCustomCommand
        )

        // 5. Quiet Restore Default Commands Row
        RestoreDefaultsRow(onRestore = viewModel::restoreDefaultCommands)
    }

    // Edit Command Dialog
    if (commandForm.isEditDialogOpen) {
        EditCommandDialog(
            form = commandForm,
            triggerPrefix = triggerPrefix,
            onTriggerChange = viewModel::updateCommandTrigger,
            onBodyChange = viewModel::updateCommandBody,
            onDismiss = viewModel::dismissEditCommand,
            onSave = viewModel::saveCustomCommand
        )
    }
}

@Composable
private fun BuiltInCommandRow(
    command: BuiltInCommandInfo,
    onTest: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(RephrazSpacing.CardPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Text(
                text = command.trigger,
                style = RephrazTextStyles.MonoMd,
                color = RephrazColors.OnSurface
            )
            Text(
                text = command.description,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Text(
                text = "Built-in",
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.OnSurfaceMuted
            )
            if (command.isTestableInPlayground) {
                RephrazSecondaryButton(
                    text = "Test",
                    onClick = onTest,
                    contentPadding = PaddingValues(
                        horizontal = RephrazSpacing.GutterMd,
                        vertical = 6.dp
                    )
                )
            }
        }
    }
}

@Composable
private fun TransferActionPill(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = CircleShape,
        color = RephrazColors.SurfaceCard,
        contentColor = RephrazColors.OnSurface,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterMd, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(RephrazSpacing.GutterXs))
            Text(
                text = label,
                style = RephrazTextStyles.LabelMd,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ImportErrorCard(
    message: String,
    onDismiss: () -> Unit
) {
    RephrazCard(verticalSpacing = RephrazSpacing.GutterLg) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = RephrazColors.Danger,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp)
            )
            Text(
                text = message,
                style = RephrazTextStyles.BodyLg,
                color = RephrazColors.OnSurface,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            RephrazPrimaryButton(
                text = "OK",
                onClick = onDismiss,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterXl,
                    vertical = RephrazSpacing.GutterSm
                )
            )
        }
    }
}

@Composable
private fun ImportSummaryCard(
    summary: CommandsViewModel.ImportSummaryState,
    onDismiss: () -> Unit
) {
    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Text(
            text = if (summary.addedCount > 0) {
                "Imported ${summary.addedCount} command(s)"
            } else {
                "No new commands imported"
            },
            style = RephrazTextStyles.TitleSm,
            color = RephrazColors.OnSurface
        )

        if (summary.skippedDuplicates.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = RephrazColors.Danger,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp)
                )
                Text(
                    text = "Skipped duplicates: ${summary.skippedDuplicates.joinToString(", ")}",
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.Danger,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        if (summary.similarWarnings.isNotEmpty()) {
            val formattedWarnings = summary.similarWarnings.joinToString(", ") {
                "${it.importedTrigger} (similar to ${it.similarToTrigger})"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = RephrazColors.Warning,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp)
                )
                Text(
                    text = "Imported with similarity warnings: $formattedWarnings",
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.Warning,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            RephrazPrimaryButton(
                text = "OK",
                onClick = onDismiss,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterXl,
                    vertical = RephrazSpacing.GutterSm
                )
            )
        }
    }
}

@Composable
private fun TriggerWarningInlineRow(message: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
    ) {
        Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = "Warning",
            tint = RephrazColors.Warning,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp)
        )
        Text(
            text = message,
            style = RephrazTextStyles.BodySm,
            color = RephrazColors.Warning
        )
    }
}

@Composable
private fun EditableCommandCard(
    command: SnippetEntity,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = command.trigger,
                style = RephrazTextStyles.MonoMd,
                color = RephrazColors.OnSurface
            )
            Text(
                text = command.body,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        RephrazDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            RephrazSecondaryButton(
                text = "Test",
                onClick = onTest,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterMd,
                    vertical = 6.dp
                )
            )
            RephrazSecondaryButton(
                text = "Edit",
                onClick = onEdit,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterMd,
                    vertical = 6.dp
                )
            )
            RephrazDestructiveButton(
                text = "Delete",
                onClick = onDelete,
                contentPadding = PaddingValues(
                    horizontal = RephrazSpacing.GutterMd,
                    vertical = 6.dp
                )
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun AddCustomCommandCard(
    form: CommandsViewModel.CommandFormState,
    triggerPrefix: String,
    onToggleExpanded: () -> Unit,
    onTriggerChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSave: () -> Unit
) {
    val chevronRotation by animateFloatAsState(
        targetValue = if (form.isAddExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "addCommandChevron"
    )
    val hasSimilarityWarning = form.triggerError == null && !form.triggerWarning.isNullOrBlank()

    RephrazCard(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .clickable(onClick = onToggleExpanded),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Add Custom Command",
                style = RephrazTextStyles.TitleMd,
                color = RephrazColors.OnSurface
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (form.isAddExpanded) "Collapse" else "Expand",
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(
            visible = form.isAddExpanded,
            enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)) +
                expandVertically(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)),
            exit = fadeOut(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing)) +
                shrinkVertically(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)) {
                RephrazDivider()

                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                    RephrazTextField(
                        value = form.trigger,
                        onValueChange = onTriggerChange,
                        label = "Command name",
                        placeholder = "${triggerPrefix}tldr",
                        errorText = form.triggerError,
                        monospace = true,
                        singleLine = true,
                        enabled = !form.isSaving,
                        fieldTestTag = "add_command_trigger_input"
                    )
                    if (hasSimilarityWarning) {
                        TriggerWarningInlineRow(message = form.triggerWarning.orEmpty())
                    }
                }

                RephrazTextField(
                    value = form.body,
                    onValueChange = onBodyChange,
                    label = "What should it do?",
                    placeholder = "Summarize into two short bullet points",
                    errorText = form.bodyError,
                    singleLine = false,
                    minLines = 2,
                    maxLines = 5,
                    enabled = !form.isSaving,
                    fieldTestTag = "add_command_body_input"
                )

                val saveLabel = when {
                    form.isSaving -> "Saving…"
                    hasSimilarityWarning -> "Save anyway"
                    else -> "Save Command"
                }
                RephrazPrimaryButton(
                    text = saveLabel,
                    onClick = onSave,
                    enabled = !form.isSaving && form.triggerError == null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("add_command_save_button")
                )
            }
        }
    }
}

@Composable
private fun EditCommandDialog(
    form: CommandsViewModel.CommandFormState,
    triggerPrefix: String,
    onTriggerChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val hasSimilarityWarning = form.triggerError == null && !form.triggerWarning.isNullOrBlank()

    Dialog(onDismissRequest = { if (!form.isSaving) onDismiss() }) {
        RephrazCard(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalSpacing = RephrazSpacing.GutterMd
        ) {
            Text(
                text = "Edit Command",
                style = RephrazTextStyles.TitleMd,
                color = RephrazColors.OnSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                RephrazTextField(
                    value = form.trigger,
                    onValueChange = onTriggerChange,
                    label = "Command name",
                    placeholder = "${triggerPrefix}tldr",
                    errorText = form.triggerError,
                    monospace = true,
                    singleLine = true,
                    enabled = !form.isSaving
                )
                if (hasSimilarityWarning) {
                    TriggerWarningInlineRow(message = form.triggerWarning.orEmpty())
                }
            }

            RephrazTextField(
                value = form.body,
                onValueChange = onBodyChange,
                label = "What should it do?",
                placeholder = "Summarize into two short bullet points",
                errorText = form.bodyError,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                enabled = !form.isSaving
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RephrazSecondaryButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !form.isSaving
                )
                val saveLabel = when {
                    form.isSaving -> "Saving…"
                    hasSimilarityWarning -> "Save anyway"
                    else -> "Save"
                }
                RephrazPrimaryButton(
                    text = saveLabel,
                    onClick = onSave,
                    enabled = !form.isSaving && form.triggerError == null,
                    contentPadding = PaddingValues(
                        horizontal = RephrazSpacing.GutterXl,
                        vertical = RephrazSpacing.GutterSm
                    )
                )
            }
        }
    }
}

@Composable
private fun RestoreDefaultsRow(
    onRestore: () -> Unit
) {
    val text = buildAnnotatedString {
        append("Deleted a command by mistake? ")
        withStyle(
            SpanStyle(
                color = RephrazColors.OnSurface,
                textDecoration = TextDecoration.Underline
            )
        ) {
            append("Restore default commands")
        }
    }

    Text(
        text = text,
        style = RephrazTextStyles.BodySm,
        color = RephrazColors.OnSurfaceMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .clickable(onClick = onRestore)
            .padding(vertical = RephrazSpacing.GutterSm, horizontal = RephrazSpacing.GutterMd)
    )
}
