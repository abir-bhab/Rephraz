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
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.local.CommandsTransferCodec
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSearchField
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSegmentedControl
import com.abirhasanakib.rephraz.ui.components.RephrazUndoBar
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.BuiltInCommandInfo
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsSegment
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MAX_IMPORT_FILE_BYTES = 1_048_576

/**
 * Commands tab screen matching final Screens 06-15, 27, 29:
 * 3 equal-width tabs: `Commands` | `Snippets` | `Playground`.
 */
@Composable
fun CommandsScreen(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val selectedSegment by viewModel.selectedSegment.collectAsStateWithLifecycle()
    val toastMessage by viewModel.toastMessage.collectAsStateWithLifecycle()
    val commandsScrollState = rememberScrollState()
    val snippetsScrollState = rememberScrollState()
    val playgroundScrollState = rememberScrollState()
    var overflowExpanded by remember { mutableStateOf(false) }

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

    LaunchedEffect(toastMessage) {
        toastMessage?.let { message ->
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            viewModel.clearToast()
        }
    }

    LaunchedEffect(selectedSegment) {
        overflowExpanded = false
        when (selectedSegment) {
            CommandsSegment.COMMANDS -> commandsScrollState.scrollTo(0)
            CommandsSegment.SNIPPETS -> snippetsScrollState.scrollTo(0)
            CommandsSegment.PLAYGROUND -> playgroundScrollState.scrollTo(0)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = RephrazSpacing.GutterMd
            ),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        // Header + Overflow menu (Screen 09, shown on Commands segment)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Commands",
                style = RephrazTextStyles.HeadlineLg,
                color = RephrazColors.OnSurface
            )

            if (selectedSegment == CommandsSegment.COMMANDS) {
                Box {
                    Surface(
                        onClick = { overflowExpanded = !overflowExpanded },
                        modifier = Modifier.size(36.dp),
                        shape = CircleShape,
                        color = if (overflowExpanded) RephrazColors.SurfaceCard else RephrazColors.Surface,
                        contentColor = if (overflowExpanded) RephrazColors.OnSurface else RephrazColors.OnSurfaceMuted,
                        border = if (overflowExpanded) BorderStroke(1.dp, RephrazColors.BorderSubtle) else null,
                        shadowElevation = 0.dp,
                        tonalElevation = 0.dp
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "Commands menu",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        containerColor = RephrazColors.SurfaceElevated,
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp,
                        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                        shape = RoundedCornerShape(RephrazRadius.Md),
                        modifier = Modifier.widthIn(min = 224.dp)
                    ) {
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Export commands (.json)",
                                    style = RephrazTextStyles.BodyMd,
                                    color = RephrazColors.OnSurface
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                exportLauncher.launch(CommandsTransferCodec.EXPORT_FILENAME)
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Import commands (.json)",
                                    style = RephrazTextStyles.BodyMd,
                                    color = RephrazColors.OnSurface
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                            }
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = "Restore Defaults",
                                    style = RephrazTextStyles.BodyMd,
                                    color = RephrazColors.OnSurface
                                )
                            },
                            onClick = {
                                overflowExpanded = false
                                viewModel.restoreDefaultCommands()
                            }
                        )
                    }
                }
            }
        }

        // Full-Width 3-Tab Segmented Control: Commands | Snippets | Playground (taller, Item 23)
        RephrazSegmentedControl(
            options = CommandsSegment.entries.map { it.label },
            selectedIndex = selectedSegment.ordinal,
            onSelect = { idx -> viewModel.selectSegment(CommandsSegment.entries[idx]) }
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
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
                    CommandsSegment.COMMANDS -> CommandsTabContent(
                        viewModel = viewModel,
                        scrollState = commandsScrollState
                    )
                    CommandsSegment.SNIPPETS -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(snippetsScrollState)
                            .padding(bottom = RephrazSpacing.GutterXl)
                    ) {
                        SnippetsSection(
                            viewModel = viewModel,
                            onNavigateToAddSnippet = onNavigateToAddSnippet
                        )
                    }
                    CommandsSegment.PLAYGROUND -> Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(playgroundScrollState)
                            .padding(bottom = RephrazSpacing.GutterXl)
                    ) {
                        PlaygroundPanel(viewModel = viewModel)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun CommandsTabContent(
    viewModel: CommandsViewModel,
    scrollState: ScrollState
) {
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()
    val builtInCommands by viewModel.filteredBuiltInCommands.collectAsStateWithLifecycle()
    val aiCommands by viewModel.filteredAiCommands.collectAsStateWithLifecycle()
    val usageCounts by viewModel.commandUsageCounts.collectAsStateWithLifecycle()
    val commandForm by viewModel.commandForm.collectAsStateWithLifecycle()
    val importError by viewModel.importError.collectAsStateWithLifecycle()
    val importSummary by viewModel.importSummary.collectAsStateWithLifecycle()
    val migrationCollisions by viewModel.migrationCollisions.collectAsStateWithLifecycle()
    val pendingUndo by viewModel.pendingUndo.collectAsStateWithLifecycle()

    var expandedRowIds by rememberSaveable { mutableStateOf<List<Long>>(emptyList()) }
    val allExpanded = aiCommands.isNotEmpty() && aiCommands.all { it.id in expandedRowIds }
    val masterChevronRotation by animateFloatAsState(
        targetValue = if (allExpanded) 180f else 0f,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "masterExpandChevron"
    )

    val isEmptySearch = searchQuery.isNotBlank() && builtInCommands.isEmpty() && aiCommands.isEmpty()

    // Item 6: Only the command list scrolls; "+ Add Custom Command" stays pinned fixed at the bottom above the tab bar
    Column(
        modifier = Modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true }
    ) {
        // Scrollable region: slim Search bar + Built-in (7) + AI Commands (33), consistent 16dp section gaps
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Slim Search Field (stays under the tabs) + Calm Inline Import Error / Collision Warning
            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                RephrazSearchField(
                    value = searchQuery,
                    onValueChange = viewModel::updateSearchQuery,
                    placeholder = "Search commands"
                )

                AnimatedVisibility(
                    visible = migrationCollisions.isNotEmpty(),
                    enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs)) + expandVertically(tween(RephrazMotion.SurfaceEnterMs)),
                    exit = fadeOut(tween(RephrazMotion.SurfaceExitMs)) + shrinkVertically(tween(RephrazMotion.SurfaceExitMs))
                ) {
                    val summaryText = migrationCollisions.joinToString("; ") { it.formatSummary() }
                    Surface(
                        onClick = viewModel::dismissMigrationCollisions,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(RephrazRadius.Card),
                        color = RephrazColors.SurfaceCard,
                        border = BorderStroke(1.dp, RephrazColors.Warning.copy(alpha = 0.5f)),
                        shadowElevation = 0.dp,
                        tonalElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = RephrazSpacing.GutterLg, vertical = 10.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WarningAmber,
                                contentDescription = "Migration collision",
                                tint = RephrazColors.Warning,
                                modifier = Modifier
                                    .padding(top = 1.dp)
                                    .size(18.dp)
                            )
                            Text(
                                text = "Some triggers kept to protect your custom commands: $summaryText",
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.Warning,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                AnimatedVisibility(
                    visible = importError != null,
                    enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs)) + expandVertically(tween(RephrazMotion.SurfaceEnterMs)),
                    exit = fadeOut(tween(RephrazMotion.SurfaceExitMs)) + shrinkVertically(tween(RephrazMotion.SurfaceExitMs))
                ) {
                    ImportErrorInlineBanner(
                        message = importError ?: "This isn't a Rephraz commands file.",
                        onDismiss = viewModel::dismissImportError
                    )
                }

                AnimatedVisibility(
                    visible = importSummary != null,
                    enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs)) + expandVertically(tween(RephrazMotion.SurfaceEnterMs)),
                    exit = fadeOut(tween(RephrazMotion.SurfaceExitMs)) + shrinkVertically(tween(RephrazMotion.SurfaceExitMs))
                ) {
                    importSummary?.let { summary ->
                        ImportSummaryCard(
                            summary = summary,
                            onDismiss = viewModel::dismissImportSummary
                        )
                    }
                }
            }

            if (isEmptySearch) {
                // ── Screen 29: Empty Search State ──
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SearchOff,
                        contentDescription = null,
                        tint = RephrazColors.OnSurfaceMuted,
                        modifier = Modifier.size(28.dp)
                    )
                    Text(
                        text = "No commands match ${searchQuery.trim()}",
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    RephrazSecondaryButton(
                        text = "Clear search",
                        onClick = { viewModel.updateSearchQuery("") },
                        contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm)
                    )
                }
            } else {
                // 2. Built-in Section (all 7 real built-ins, plain non-mint triggers, compact rows)
                if (builtInCommands.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            Text(
                                text = "Built-in",
                                style = CommandsScreenStyles.SectionHeading,
                                color = RephrazColors.OnSurface
                            )
                            CountPillBadge(count = builtInCommands.size)
                        }

                        RephrazDividedCard {
                            builtInCommands.forEachIndexed { index, cmd ->
                                BuiltInCommandRow(command = cmd)
                                if (index < builtInCommands.lastIndex) {
                                    RephrazDivider()
                                }
                            }
                        }
                    }
                }

                // 3. AI Commands Section (ONE panel, compact rows, calm typography hierarchy, Item 12)
                Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                        ) {
                            Text(
                                text = "AI Commands",
                                style = CommandsScreenStyles.SectionHeading,
                                color = RephrazColors.OnSurface
                            )
                            CountPillBadge(count = aiCommands.size)
                        }

                        if (aiCommands.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        expandedRowIds = if (allExpanded) {
                                            emptyList()
                                        } else {
                                            aiCommands.map { it.id }
                                        }
                                    }
                                    .padding(4.dp)
                                    .semantics {
                                        contentDescription = if (allExpanded) {
                                            "Collapse all AI commands"
                                        } else {
                                            "Expand all AI commands"
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.KeyboardArrowDown,
                                    contentDescription = null,
                                    tint = RephrazColors.OnSurfaceMuted,
                                    modifier = Modifier
                                        .size(20.dp)
                                        .rotate(masterChevronRotation)
                                )
                            }
                        }
                    }

                    if (aiCommands.isEmpty()) {
                        RephrazCard {
                            Text(
                                text = "No AI commands yet. Add a custom command below or restore defaults.",
                                style = RephrazTextStyles.BodyMd,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        }
                    } else {
                        RephrazDividedCard {
                            aiCommands.forEachIndexed { index, command ->
                                key(command.id) {
                                    val isExpanded = command.id in expandedRowIds
                                    val displayName = CommandsViewModel.displayNameForCommand(command, triggerPrefix)
                                    val usedCount = viewModel.usageCountFor(command.trigger, usageCounts)
                                    AiCommandRow(
                                        command = command,
                                        displayName = displayName,
                                        usedCount = usedCount,
                                        isExpanded = isExpanded,
                                        onToggleExpand = {
                                            expandedRowIds = if (isExpanded) {
                                                expandedRowIds - command.id
                                            } else {
                                                expandedRowIds + command.id
                                            }
                                        },
                                        onEdit = { viewModel.openEditCommand(command) },
                                        onDelete = { viewModel.deleteCommand(command) }
                                    )
                                }
                                if (index < aiCommands.lastIndex) {
                                    RephrazDivider()
                                }
                            }
                        }
                    }
                }
            }
        }

        // Fixed bottom footer pinned above bottom tab bar (slightly less tall primary button, Item 12)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (commandForm.isAddExpanded) {
                        Modifier.verticalScroll(rememberScrollState())
                    } else {
                        Modifier
                    }
                )
                .background(RephrazColors.Surface)
                .padding(top = RephrazSpacing.GutterSm, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            AnimatedVisibility(
                visible = pendingUndo?.forAiCommands == true,
                enter = fadeIn(tween(RephrazMotion.StateChangeMs)) + expandVertically(tween(RephrazMotion.StateChangeMs)),
                exit = fadeOut(tween(RephrazMotion.StateChangeMs)) + shrinkVertically(tween(RephrazMotion.StateChangeMs))
            ) {
                pendingUndo?.takeIf { it.forAiCommands }?.let { undo ->
                    RephrazUndoBar(
                        message = undo.message,
                        onUndo = viewModel::undoLastDelete
                    )
                }
            }

            if (commandForm.isAddExpanded) {
                AddCustomCommandExpandedForm(
                    form = commandForm,
                    triggerPrefix = triggerPrefix,
                    onCollapse = viewModel::toggleAddCommandExpanded,
                    onTriggerChange = viewModel::updateCommandTrigger,
                    onNameChange = viewModel::updateCommandName,
                    onBodyChange = viewModel::updateCommandBody,
                    onSave = viewModel::saveCustomCommand
                )
            } else {
                RephrazPrimaryButton(
                    text = "+ Add Custom Command",
                    onClick = viewModel::toggleAddCommandExpanded,
                    contentPadding = PaddingValues(
                        horizontal = RephrazSpacing.GutterXl,
                        vertical = 9.dp
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(42.dp)
                        .testTag("add_custom_command_button")
                )
            }
        }
    }

    // Edit Command Dialog
    if (commandForm.isEditDialogOpen) {
        EditCommandDialog(
            form = commandForm,
            triggerPrefix = triggerPrefix,
            onTriggerChange = viewModel::updateCommandTrigger,
            onNameChange = viewModel::updateCommandName,
            onBodyChange = viewModel::updateCommandBody,
            onDismiss = viewModel::dismissEditCommand,
            onSave = viewModel::saveCustomCommand
        )
    }
}

/**
 * Calm Commands screen typography hierarchy (Item 12):
 * Screen title (28sp SemiBold) > Section headings (15sp Medium) > Command name (14sp SemiBold)
 * > Trigger chip mono (12sp Medium) > Built-in description (12sp Regular muted) / Used count (11sp muted).
 */
internal object CommandsScreenStyles {
    val SectionHeading: TextStyle
        get() = RephrazTextStyles.BodyMd.copy(
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Medium
        )

    val CommandName: TextStyle
        get() = RephrazTextStyles.BodyMd.copy(
            fontSize = 14.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.SemiBold
        )

    val TriggerChipMono: TextStyle
        get() = RephrazTextStyles.MonoSm.copy(
            fontSize = 12.sp,
            lineHeight = 16.sp
        )

    val BuiltInDescription: TextStyle
        get() = RephrazTextStyles.BodySm.copy(
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Normal
        )

    val UsedCount: TextStyle
        get() = RephrazTextStyles.LabelSm.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Normal,
            fontFeatureSettings = "tnum"
        )

    val CountBadge: TextStyle
        get() = RephrazTextStyles.LabelSm.copy(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Medium,
            fontFeatureSettings = "tnum"
        )
}

@Composable
private fun CountPillBadge(count: Int) {
    Surface(
        shape = CircleShape,
        color = RephrazColors.SurfaceElevated,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Text(
            text = count.toString(),
            style = CommandsScreenStyles.CountBadge,
            color = RephrazColors.OnSurfaceMuted,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.dp)
        )
    }
}

@Composable
private fun BuiltInCommandRow(command: BuiltInCommandInfo) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RephrazSpacing.GutterLg, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
    ) {
        Text(
            text = command.trigger,
            style = CommandsScreenStyles.TriggerChipMono,
            color = RephrazColors.OnSurface,
            maxLines = 1,
            modifier = Modifier.width(106.dp)
        )
        Text(
            text = command.description,
            style = CommandsScreenStyles.BuiltInDescription,
            color = RephrazColors.OnSurfaceMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun AiCommandRow(
    command: SnippetEntity,
    displayName: String,
    usedCount: Int,
    isExpanded: Boolean,
    onToggleExpand: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggleExpand)
            .padding(
                horizontal = RephrazSpacing.GutterLg,
                vertical = if (isExpanded) 10.dp else 7.dp
            ),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Surface(
                    shape = CircleShape,
                    color = RephrazColors.MintContainer,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Text(
                        text = command.trigger,
                        style = CommandsScreenStyles.TriggerChipMono,
                        color = RephrazColors.OnMintContainer,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = displayName,
                    style = CommandsScreenStyles.CommandName,
                    color = RephrazColors.OnSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (usedCount > 0) {
                    Text(
                        text = "$usedCount used",
                        style = CommandsScreenStyles.UsedCount,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1
                    )
                }
            }

            Spacer(modifier = Modifier.width(RephrazSpacing.GutterSm))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    onClick = onEdit,
                    modifier = Modifier.size(24.dp),
                    shape = CircleShape,
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.OnSurfaceMuted,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Edit,
                            contentDescription = "Edit $displayName",
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
                Surface(
                    onClick = onDelete,
                    modifier = Modifier.size(24.dp),
                    shape = CircleShape,
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.Danger,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Delete,
                            contentDescription = "Delete $displayName",
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = isExpanded,
            enter = fadeIn(tween(RephrazMotion.StateChangeMs)) + expandVertically(tween(RephrazMotion.StateChangeMs)),
            exit = fadeOut(tween(RephrazMotion.StateChangeMs)) + shrinkVertically(tween(RephrazMotion.StateChangeMs))
        ) {
            Text(
                text = command.body,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }
    }
}

@Composable
private fun ImportErrorInlineBanner(
    message: String,
    onDismiss: () -> Unit
) {
    Surface(
        onClick = onDismiss,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Card),
        color = RephrazColors.DangerContainer,
        contentColor = RephrazColors.OnDangerContainer,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterLg, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Icon(
                imageVector = Icons.Rounded.Error,
                contentDescription = null,
                tint = RephrazColors.Danger,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = message,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnDangerContainer,
                modifier = Modifier.weight(1f)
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
                contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterXl, vertical = RephrazSpacing.GutterSm)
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
private fun AddCustomCommandExpandedForm(
    form: CommandsViewModel.CommandFormState,
    triggerPrefix: String,
    onCollapse: () -> Unit,
    onTriggerChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSave: () -> Unit
) {
    val hasSimilarityWarning = form.triggerError == null && !form.triggerWarning.isNullOrBlank()

    RephrazCard(
        contentPadding = PaddingValues(RephrazSpacing.GutterLg),
        verticalSpacing = RephrazSpacing.GutterMd
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "Add Custom Command",
                style = RephrazTextStyles.TitleSm,
                color = RephrazColors.OnSurface
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onCollapse)
                    .padding(4.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowUp,
                    contentDescription = "Collapse form",
                    tint = RephrazColors.OnSurfaceMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        // Split top row: Trigger narrower + Command name side by side
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Column(
                    modifier = Modifier.weight(0.42f),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Text(
                        text = "Trigger",
                        style = RephrazTextStyles.LabelMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    OutlinedTextField(
                        value = form.trigger,
                        onValueChange = onTriggerChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_command_trigger_input"),
                        enabled = !form.isSaving,
                        singleLine = true,
                        isError = form.triggerError != null,
                        textStyle = RephrazTextStyles.MonoMd.copy(color = RephrazColors.Mint),
                        placeholder = {
                            Text(
                                text = "${triggerPrefix}email",
                                style = RephrazTextStyles.MonoMd,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        },
                        shape = RoundedCornerShape(RephrazRadius.Md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = RephrazColors.SurfaceElevated,
                            unfocusedContainerColor = RephrazColors.SurfaceElevated,
                            errorContainerColor = RephrazColors.SurfaceElevated,
                            focusedBorderColor = RephrazColors.Mint,
                            unfocusedBorderColor = RephrazColors.BorderSubtle,
                            errorBorderColor = RephrazColors.Danger,
                            cursorColor = RephrazColors.Mint
                        )
                    )
                }

                Column(
                    modifier = Modifier.weight(0.58f),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Text(
                        text = "Command name",
                        style = RephrazTextStyles.LabelMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    OutlinedTextField(
                        value = form.name,
                        onValueChange = onNameChange,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("add_command_name_input"),
                        enabled = !form.isSaving,
                        singleLine = true,
                        textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                        placeholder = {
                            Text(
                                text = "Email Draft",
                                style = RephrazTextStyles.BodyMd,
                                color = RephrazColors.OnSurfaceMuted
                            )
                        },
                        shape = RoundedCornerShape(RephrazRadius.Md),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = RephrazColors.SurfaceElevated,
                            unfocusedContainerColor = RephrazColors.SurfaceElevated,
                            focusedBorderColor = RephrazColors.Mint,
                            unfocusedBorderColor = RephrazColors.BorderSubtle,
                            cursorColor = RephrazColors.Mint
                        )
                    )
                }
            }

            if (form.triggerError != null) {
                Text(
                    text = form.triggerError,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.Danger
                )
            } else if (hasSimilarityWarning) {
                TriggerWarningInlineRow(message = form.triggerWarning.orEmpty())
            }
        }

        // Full width below: What should it do (grows to ~8 lines then scrolls inside)
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "What should it do",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )
            OutlinedTextField(
                value = form.body,
                onValueChange = onBodyChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("add_command_body_input"),
                enabled = !form.isSaving,
                singleLine = false,
                minLines = 3,
                maxLines = 8,
                isError = form.bodyError != null,
                textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                placeholder = {
                    Text(
                        text = "Turn rough notes into a clear, polite email.",
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                },
                shape = RoundedCornerShape(RephrazRadius.Md),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = RephrazColors.SurfaceElevated,
                    unfocusedContainerColor = RephrazColors.SurfaceElevated,
                    errorContainerColor = RephrazColors.SurfaceElevated,
                    focusedBorderColor = RephrazColors.Mint,
                    unfocusedBorderColor = RephrazColors.BorderSubtle,
                    errorBorderColor = RephrazColors.Danger,
                    cursorColor = RephrazColors.Mint
                )
            )
            if (form.bodyError != null) {
                Text(
                    text = form.bodyError,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.Danger
                )
            }
        }

        val saveLabel = when {
            form.isSaving -> "Saving..."
            hasSimilarityWarning -> "Save anyway"
            else -> "Save Command"
        }
        key(saveLabel) {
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

@Composable
private fun EditCommandDialog(
    form: CommandsViewModel.CommandFormState,
    triggerPrefix: String,
    onTriggerChange: (String) -> Unit,
    onNameChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit
) {
    val hasSimilarityWarning = form.triggerError == null && !form.triggerWarning.isNullOrBlank()

    Dialog(onDismissRequest = { if (!form.isSaving) onDismiss() }) {
        RephrazCard(
            contentPadding = PaddingValues(RephrazSpacing.GutterLg),
            verticalSpacing = RephrazSpacing.GutterMd
        ) {
            Text(
                text = "Edit Command",
                style = RephrazTextStyles.TitleMd,
                color = RephrazColors.OnSurface
            )

            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
                ) {
                    Column(
                        modifier = Modifier.weight(0.42f),
                        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                    ) {
                        Text(
                            text = "Trigger",
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                        OutlinedTextField(
                            value = form.trigger,
                            onValueChange = onTriggerChange,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !form.isSaving,
                            singleLine = true,
                            isError = form.triggerError != null,
                            textStyle = RephrazTextStyles.MonoMd.copy(color = RephrazColors.Mint),
                            placeholder = {
                                Text(
                                    text = "${triggerPrefix}email",
                                    style = RephrazTextStyles.MonoMd,
                                    color = RephrazColors.OnSurfaceMuted
                                )
                            },
                            shape = RoundedCornerShape(RephrazRadius.Md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = RephrazColors.SurfaceElevated,
                                unfocusedContainerColor = RephrazColors.SurfaceElevated,
                                errorContainerColor = RephrazColors.SurfaceElevated,
                                focusedBorderColor = RephrazColors.Mint,
                                unfocusedBorderColor = RephrazColors.BorderSubtle,
                                errorBorderColor = RephrazColors.Danger,
                                cursorColor = RephrazColors.Mint
                            )
                        )
                    }
                    Column(
                        modifier = Modifier.weight(0.58f),
                        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                    ) {
                        Text(
                            text = "Command name",
                            style = RephrazTextStyles.LabelMd,
                            color = RephrazColors.OnSurfaceMuted
                        )
                        OutlinedTextField(
                            value = form.name,
                            onValueChange = onNameChange,
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !form.isSaving,
                            singleLine = true,
                            textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                            placeholder = {
                                Text(
                                    text = "Email Draft",
                                    style = RephrazTextStyles.BodyMd,
                                    color = RephrazColors.OnSurfaceMuted
                                )
                            },
                            shape = RoundedCornerShape(RephrazRadius.Md),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = RephrazColors.SurfaceElevated,
                                unfocusedContainerColor = RephrazColors.SurfaceElevated,
                                focusedBorderColor = RephrazColors.Mint,
                                unfocusedBorderColor = RephrazColors.BorderSubtle,
                                cursorColor = RephrazColors.Mint
                            )
                        )
                    }
                }

                if (form.triggerError != null) {
                    Text(
                        text = form.triggerError,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.Danger
                    )
                } else if (hasSimilarityWarning) {
                    TriggerWarningInlineRow(message = form.triggerWarning.orEmpty())
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
                Text(
                    text = "What should it do",
                    style = RephrazTextStyles.LabelMd,
                    color = RephrazColors.OnSurfaceMuted
                )
                OutlinedTextField(
                    value = form.body,
                    onValueChange = onBodyChange,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !form.isSaving,
                    singleLine = false,
                    minLines = 3,
                    maxLines = 8,
                    isError = form.bodyError != null,
                    textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                    shape = RoundedCornerShape(RephrazRadius.Md),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = RephrazColors.SurfaceElevated,
                        unfocusedContainerColor = RephrazColors.SurfaceElevated,
                        errorContainerColor = RephrazColors.SurfaceElevated,
                        focusedBorderColor = RephrazColors.Mint,
                        unfocusedBorderColor = RephrazColors.BorderSubtle,
                        errorBorderColor = RephrazColors.Danger,
                        cursorColor = RephrazColors.Mint
                    )
                )
                if (form.bodyError != null) {
                    Text(
                        text = form.bodyError,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.Danger
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm, Alignment.End)
            ) {
                RephrazSecondaryButton(
                    text = "Cancel",
                    onClick = onDismiss,
                    enabled = !form.isSaving
                )
                RephrazPrimaryButton(
                    text = when {
                        form.isSaving -> "Saving..."
                        hasSimilarityWarning -> "Save anyway"
                        else -> "Save"
                    },
                    onClick = onSave,
                    enabled = !form.isSaving && form.triggerError == null,
                    contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterSm)
                )
            }
        }
    }
}
