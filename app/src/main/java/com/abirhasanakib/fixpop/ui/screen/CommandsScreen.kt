// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/CommandsScreen.kt
package com.abirhasanakib.fixpop.ui.screen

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
import com.abirhasanakib.fixpop.data.local.CommandsTransferCodec
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDestructiveButton
import com.abirhasanakib.fixpop.ui.components.FixPopDividedCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopEmptyState
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSearchField
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopSectionHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSegmentedControl
import com.abirhasanakib.fixpop.ui.components.FixPopTextField
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopMotion
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.BuiltInCommandInfo
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsSegment
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel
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
            .padding(horizontal = FixPopSpacing.PageMargin),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        Spacer(modifier = Modifier.height(FixPopSpacing.GutterSm))

        // Header + 3-Tab Segmented Control
        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterLg)) {
            FixPopScreenHeader(title = "Commands")
            FixPopSegmentedControl(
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
                        durationMillis = FixPopMotion.SurfaceEnterMs,
                        easing = FixPopMotion.EnterEasing
                    )
                ) togetherWith fadeOut(
                    animationSpec = tween(
                        durationMillis = FixPopMotion.SurfaceExitMs,
                        easing = FixPopMotion.ExitEasing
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

        Spacer(modifier = Modifier.height(FixPopSpacing.GutterXl))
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

    // SAF Export: creates fixpop-commands.json (commands & snippets ONLY — never keys)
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

    // SAF Import: strictly validates FixPop commands JSON schema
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
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        // 1. Search Bar
        FixPopSearchField(
            value = searchQuery,
            onValueChange = viewModel::updateSearchQuery,
            placeholder = "Search commands..."
        )

        // 2. Built-in Section (ONLY ?fix, ?cut, ?undo, ?redo — NO Edit, NO Delete)
        if (builtInCommands.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
                FixPopSectionHeader(title = "Built-in")
                FixPopDividedCard {
                    builtInCommands.forEachIndexed { index, cmd ->
                        BuiltInCommandRow(
                            command = cmd,
                            onTest = { viewModel.openPlayground(trigger = cmd.trigger) }
                        )
                        if (index < builtInCommands.lastIndex) {
                            FixPopDivider()
                        }
                    }
                }
            }
        }

        // 3. Your Commands Section (Export/Import + Import Error + Flat List)
        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
            FixPopSectionHeader(
                title = "Your Commands",
                subtitle = CommandsTransferCodec.HELPER_TEXT
            )

            // Export & Import side-by-side pills
            Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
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
                    style = FixPopTextStyles.LabelSm,
                    color = FixPopColors.OnSurfaceMuted,
                    modifier = Modifier.padding(horizontal = FixPopSpacing.GutterXs)
                )
            }

            // Commands — Import Error state card
            AnimatedVisibility(
                visible = importError != null,
                enter = fadeIn(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)) +
                    expandVertically(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)),
                exit = fadeOut(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing)) +
                    shrinkVertically(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing))
            ) {
                ImportErrorCard(
                    message = importError ?: CommandsTransferCodec.INVALID_FILE_ERROR,
                    onDismiss = viewModel::dismissImportError
                )
            }

            // Commands — Import Summary card (skipped duplicates + similarity warnings, Item 3 rule 7)
            AnimatedVisibility(
                visible = importSummary != null,
                enter = fadeIn(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)) +
                    expandVertically(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)),
                exit = fadeOut(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing)) +
                    shrinkVertically(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing))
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
                FixPopEmptyState(message = emptyMessage)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)) {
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
            .padding(FixPopSpacing.CardPad),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
        ) {
            Text(
                text = command.trigger,
                style = FixPopTextStyles.MonoMd,
                color = FixPopColors.OnSurface
            )
            Text(
                text = command.description,
                style = FixPopTextStyles.BodySm,
                color = FixPopColors.OnSurfaceMuted
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            Text(
                text = "Built-in",
                style = FixPopTextStyles.LabelSm,
                color = FixPopColors.OnSurfaceMuted
            )
            if (command.isTestableInPlayground) {
                FixPopSecondaryButton(
                    text = "Test",
                    onClick = onTest,
                    contentPadding = PaddingValues(
                        horizontal = FixPopSpacing.GutterMd,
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
        color = FixPopColors.SurfaceCard,
        contentColor = FixPopColors.OnSurface,
        border = BorderStroke(1.dp, FixPopColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FixPopSpacing.GutterMd, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(FixPopSpacing.GutterXs))
            Text(
                text = label,
                style = FixPopTextStyles.LabelMd,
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
    FixPopCard(verticalSpacing = FixPopSpacing.GutterLg) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = FixPopColors.Danger,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(22.dp)
            )
            Text(
                text = message,
                style = FixPopTextStyles.BodyLg,
                color = FixPopColors.OnSurface,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            FixPopPrimaryButton(
                text = "OK",
                onClick = onDismiss,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterXl,
                    vertical = FixPopSpacing.GutterSm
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
    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        Text(
            text = if (summary.addedCount > 0) {
                "Imported ${summary.addedCount} command(s)"
            } else {
                "No new commands imported"
            },
            style = FixPopTextStyles.TitleSm,
            color = FixPopColors.OnSurface
        )

        if (summary.skippedDuplicates.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ErrorOutline,
                    contentDescription = null,
                    tint = FixPopColors.Danger,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp)
                )
                Text(
                    text = "Skipped duplicates: ${summary.skippedDuplicates.joinToString(", ")}",
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.Danger,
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
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = FixPopColors.Warning,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(18.dp)
                )
                Text(
                    text = "Imported with similarity warnings: $formattedWarnings",
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.Warning,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            FixPopPrimaryButton(
                text = "OK",
                onClick = onDismiss,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterXl,
                    vertical = FixPopSpacing.GutterSm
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
        horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
    ) {
        Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = "Warning",
            tint = FixPopColors.Warning,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp)
        )
        Text(
            text = message,
            style = FixPopTextStyles.BodySm,
            color = FixPopColors.Warning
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
    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
            Text(
                text = command.trigger,
                style = FixPopTextStyles.MonoMd,
                color = FixPopColors.OnSurface
            )
            Text(
                text = command.body,
                style = FixPopTextStyles.BodySm,
                color = FixPopColors.OnSurfaceMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }

        FixPopDivider()

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FixPopSecondaryButton(
                text = "Test",
                onClick = onTest,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterMd,
                    vertical = 6.dp
                )
            )
            FixPopSecondaryButton(
                text = "Edit",
                onClick = onEdit,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterMd,
                    vertical = 6.dp
                )
            )
            FixPopDestructiveButton(
                text = "Delete",
                onClick = onDelete,
                contentPadding = PaddingValues(
                    horizontal = FixPopSpacing.GutterMd,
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
        animationSpec = tween(durationMillis = FixPopMotion.StateChangeMs),
        label = "addCommandChevron"
    )
    val hasSimilarityWarning = form.triggerError == null && !form.triggerWarning.isNullOrBlank()

    FixPopCard(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        verticalSpacing = FixPopSpacing.GutterMd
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
                style = FixPopTextStyles.TitleMd,
                color = FixPopColors.OnSurface
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (form.isAddExpanded) "Collapse" else "Expand",
                tint = FixPopColors.OnSurfaceMuted,
                modifier = Modifier
                    .size(22.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(
            visible = form.isAddExpanded,
            enter = fadeIn(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)) +
                expandVertically(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)),
            exit = fadeOut(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing)) +
                shrinkVertically(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing))
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)) {
                FixPopDivider()

                Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
                    FixPopTextField(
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

                FixPopTextField(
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
                FixPopPrimaryButton(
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
        FixPopCard(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalSpacing = FixPopSpacing.GutterMd
        ) {
            Text(
                text = "Edit Command",
                style = FixPopTextStyles.TitleMd,
                color = FixPopColors.OnSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)) {
                FixPopTextField(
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

            FixPopTextField(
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
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FixPopSecondaryButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !form.isSaving
                )
                val saveLabel = when {
                    form.isSaving -> "Saving…"
                    hasSimilarityWarning -> "Save anyway"
                    else -> "Save"
                }
                FixPopPrimaryButton(
                    text = saveLabel,
                    onClick = onSave,
                    enabled = !form.isSaving && form.triggerError == null,
                    contentPadding = PaddingValues(
                        horizontal = FixPopSpacing.GutterXl,
                        vertical = FixPopSpacing.GutterSm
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
                color = FixPopColors.OnSurface,
                textDecoration = TextDecoration.Underline
            )
        ) {
            append("Restore default commands")
        }
    }

    Text(
        text = text,
        style = FixPopTextStyles.BodySm,
        color = FixPopColors.OnSurfaceMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .clickable(onClick = onRestore)
            .padding(vertical = FixPopSpacing.GutterSm, horizontal = FixPopSpacing.GutterMd)
    )
}
