// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/PlaygroundPanel.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.ui.components.BadgeTone
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazStatusBadge
import com.abirhasanakib.rephraz.ui.components.RephrazTextField
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.delay

/**
 * Restored Playground segment inside the Commands tab (Item 11):
 * Command dropdown + Speed dropdown side by side, prompt preview, Before card,
 * full-width white Run Test pill, After + Copy Result. No chips, no "More", no segmented bar.
 */
@Composable
fun PlaygroundPanel(
    viewModel: CommandsViewModel
) {
    val state by viewModel.playgroundState.collectAsStateWithLifecycle()
    val commands by viewModel.allAiCommandsForPlayground.collectAsStateWithLifecycle()
    val speedMode by viewModel.speedMode.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()

    val clipboardManager = LocalClipboardManager.current
    var commandMenuExpanded by remember { mutableStateOf(false) }
    var speedMenuExpanded by remember { mutableStateOf(false) }
    var copied by remember(state.resultText) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }

    val selectedCommand = remember(commands, state.selectedTrigger) {
        commands.find {
            it.trigger.equals(state.selectedTrigger, ignoreCase = true) ||
                it.alias.orEmpty().equals(state.selectedTrigger, ignoreCase = true)
        }
    }
    val selectedDisplayTrigger = selectedCommand?.displayTrigger ?: state.selectedTrigger

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)
    ) {
        // 1. Setup Card: Command + Speed dropdowns side by side + prompt preview
        RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                // Command Dropdown
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Text(
                        text = "Command",
                        style = RephrazTextStyles.LabelSm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    Box {
                        DropdownTriggerField(
                            value = selectedDisplayTrigger,
                            monospace = true,
                            expanded = commandMenuExpanded,
                            enabled = !state.isRunning,
                            onClick = { commandMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = commandMenuExpanded,
                            onDismissRequest = { commandMenuExpanded = false },
                            modifier = Modifier.background(RephrazColors.SurfaceElevated)
                        ) {
                            if (commands.isEmpty()) {
                                val fallback = "${triggerPrefix}fix"
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = fallback,
                                            style = RephrazTextStyles.MonoSm,
                                            color = RephrazColors.Mint
                                        )
                                    },
                                    onClick = {
                                        viewModel.selectPlaygroundTrigger(fallback)
                                        commandMenuExpanded = false
                                    }
                                )
                            } else {
                                commands.forEach { cmd ->
                                    val isSelected = cmd.trigger.equals(state.selectedTrigger, ignoreCase = true)
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = cmd.displayTrigger,
                                                style = RephrazTextStyles.MonoSm,
                                                color = if (isSelected) RephrazColors.Mint else RephrazColors.OnSurface
                                            )
                                        },
                                        trailingIcon = if (isSelected) {
                                            {
                                                Icon(
                                                    imageVector = Icons.Rounded.Check,
                                                    contentDescription = null,
                                                    tint = RephrazColors.Mint,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        } else {
                                            null
                                        },
                                        onClick = {
                                            viewModel.selectPlaygroundTrigger(cmd.trigger)
                                            commandMenuExpanded = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                // Speed Dropdown
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                ) {
                    Text(
                        text = "Speed",
                        style = RephrazTextStyles.LabelSm,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    Box {
                        DropdownTriggerField(
                            value = speedMode.displayName,
                            monospace = false,
                            expanded = speedMenuExpanded,
                            enabled = !state.isRunning,
                            onClick = { speedMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = speedMenuExpanded,
                            onDismissRequest = { speedMenuExpanded = false },
                            modifier = Modifier.background(RephrazColors.SurfaceElevated)
                        ) {
                            SpeedMode.entries.forEach { mode ->
                                val isSelected = mode == speedMode
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = mode.displayName,
                                            style = RephrazTextStyles.BodyMd,
                                            color = if (isSelected) RephrazColors.Mint else RephrazColors.OnSurface
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = RephrazColors.Mint,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        viewModel.setSpeedMode(mode)
                                        speedMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }
            }

            if (selectedCommand != null && selectedCommand.body.isNotBlank()) {
                Text(
                    text = selectedCommand.body,
                    style = RephrazTextStyles.BodySm,
                    color = RephrazColors.OnSurfaceMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 2. Before Card
        RephrazCard(verticalSpacing = RephrazSpacing.GutterSm) {
            RephrazTextField(
                value = state.inputText,
                onValueChange = viewModel::updatePlaygroundInput,
                label = "Before",
                placeholder = CommandsViewModel.DEFAULT_PLAYGROUND_SAMPLE,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                enabled = !state.isRunning
            )
        }

        // 3. Single Primary CTA
        RephrazPrimaryButton(
            text = if (state.isRunning) "Running…" else "Run Test",
            onClick = viewModel::runPlaygroundTest,
            enabled = !state.isRunning,
            modifier = Modifier.fillMaxWidth()
        )

        // 4. Calm Loading State (never shows elapsed time)
        AnimatedVisibility(
            visible = state.isRunning,
            enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing)),
            exit = fadeOut(tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing))
        ) {
            RephrazCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = RephrazColors.Mint,
                        trackColor = RephrazColors.SurfaceElevated
                    )
                    Text(
                        text = "Running $selectedDisplayTrigger…",
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }
        }

        // 5. After Card (Result or Truthful Error / No-Key Message)
        AnimatedVisibility(
            visible = !state.isRunning && state.hasResult,
            enter = fadeIn(
                animationSpec = tween(
                    durationMillis = RephrazMotion.SurfaceEnterMs,
                    easing = RephrazMotion.EnterEasing
                )
            ) + slideInVertically(
                animationSpec = tween(
                    durationMillis = RephrazMotion.SurfaceEnterMs,
                    easing = RephrazMotion.EnterEasing
                ),
                initialOffsetY = { 18 }
            ),
            exit = fadeOut(
                animationSpec = tween(
                    durationMillis = RephrazMotion.SurfaceExitMs,
                    easing = RephrazMotion.ExitEasing
                )
            )
        ) {
            val isError = state.errorMessage != null
            val resultText = state.resultText

            RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "After",
                        style = RephrazTextStyles.LabelMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                    RephrazStatusBadge(
                        text = if (isError) "Notice" else "Done",
                        tone = if (isError) BadgeTone.DANGER else BadgeTone.MINT
                    )
                }

                if (isError) {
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
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Text(
                            text = state.errorMessage.orEmpty(),
                            style = RephrazTextStyles.BodyMd,
                            color = RephrazColors.OnSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else if (resultText != null) {
                    Text(
                        text = resultText,
                        style = RephrazTextStyles.BodyLg,
                        color = RephrazColors.OnSurface
                    )
                    if (!state.noticeMessage.isNullOrBlank()) {
                        Text(
                            text = state.noticeMessage.orEmpty(),
                            style = RephrazTextStyles.BodySm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }

                    RephrazDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        RephrazSecondaryButton(
                            text = if (copied) "Copied" else "Copy Result",
                            leadingIcon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            onClick = {
                                clipboardManager.setText(AnnotatedString(resultText))
                                copied = true
                            },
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
}

@Composable
private fun DropdownTriggerField(
    value: String,
    monospace: Boolean,
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(RephrazRadius.Md),
        color = RephrazColors.SurfaceElevated,
        contentColor = RephrazColors.OnSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) RephrazColors.Mint else RephrazColors.BorderSubtle
        ),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = RephrazSpacing.GutterMd, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = value,
                style = if (monospace) RephrazTextStyles.MonoSm else RephrazTextStyles.BodySm,
                color = if (enabled) RephrazColors.OnSurface else RephrazColors.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = RephrazColors.OnSurfaceMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
