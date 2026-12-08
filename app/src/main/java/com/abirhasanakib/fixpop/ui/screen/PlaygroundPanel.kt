// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/PlaygroundPanel.kt
package com.abirhasanakib.fixpop.ui.screen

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
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.ui.components.BadgeTone
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopStatusBadge
import com.abirhasanakib.fixpop.ui.components.FixPopTextField
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopMotion
import com.abirhasanakib.fixpop.ui.theme.FixPopRadius
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.delay

/**
 * Interactive Playground segment inside the Commands tab.
 *
 * Allows testing any AI command with the active global Speed mode against sample text
 * through the real provider pipeline. Never displays latency timers or Writing Modes.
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
        commands.find { it.trigger.equals(state.selectedTrigger, ignoreCase = true) }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        // 1. Setup Card: Command + Speed (NO Writing Modes)
        FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
            ) {
                // Command Dropdown
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                ) {
                    Text(
                        text = "Command",
                        style = FixPopTextStyles.LabelSm,
                        color = FixPopColors.OnSurfaceMuted
                    )
                    Box {
                        DropdownTriggerField(
                            value = state.selectedTrigger,
                            monospace = true,
                            expanded = commandMenuExpanded,
                            enabled = !state.isRunning,
                            onClick = { commandMenuExpanded = true }
                        )
                        DropdownMenu(
                            expanded = commandMenuExpanded,
                            onDismissRequest = { commandMenuExpanded = false },
                            modifier = Modifier.background(FixPopColors.SurfaceElevated)
                        ) {
                            val items = commands.map { it.trigger }.ifEmpty { listOf("${triggerPrefix}fix") }
                            items.forEach { trigger ->
                                val isSelected = trigger.equals(state.selectedTrigger, ignoreCase = true)
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = trigger,
                                            style = FixPopTextStyles.MonoSm,
                                            color = if (isSelected) FixPopColors.Mint else FixPopColors.OnSurface
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = FixPopColors.Mint,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        viewModel.selectPlaygroundTrigger(trigger)
                                        commandMenuExpanded = false
                                    }
                                )
                            }
                        }
                    }
                }

                // Speed Dropdown
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
                ) {
                    Text(
                        text = "Speed",
                        style = FixPopTextStyles.LabelSm,
                        color = FixPopColors.OnSurfaceMuted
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
                            modifier = Modifier.background(FixPopColors.SurfaceElevated)
                        ) {
                            SpeedMode.entries.forEach { mode ->
                                val isSelected = mode == speedMode
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = mode.displayName,
                                            style = FixPopTextStyles.BodyMd,
                                            color = if (isSelected) FixPopColors.Mint else FixPopColors.OnSurface
                                        )
                                    },
                                    trailingIcon = if (isSelected) {
                                        {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = null,
                                                tint = FixPopColors.Mint,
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
                    style = FixPopTextStyles.BodySm,
                    color = FixPopColors.OnSurfaceMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 2. Before Card
        FixPopCard(verticalSpacing = FixPopSpacing.GutterSm) {
            FixPopTextField(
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
        FixPopPrimaryButton(
            text = if (state.isRunning) "Running…" else "Run Test",
            onClick = viewModel::runPlaygroundTest,
            enabled = !state.isRunning,
            modifier = Modifier.fillMaxWidth()
        )

        // 4. Calm Loading State (never shows elapsed time)
        AnimatedVisibility(
            visible = state.isRunning,
            enter = fadeIn(tween(FixPopMotion.SurfaceEnterMs, easing = FixPopMotion.EnterEasing)),
            exit = fadeOut(tween(FixPopMotion.SurfaceExitMs, easing = FixPopMotion.ExitEasing))
        ) {
            FixPopCard {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterMd)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = FixPopColors.Mint,
                        trackColor = FixPopColors.SurfaceElevated
                    )
                    Text(
                        text = "Running ${state.selectedTrigger}…",
                        style = FixPopTextStyles.BodyMd,
                        color = FixPopColors.OnSurfaceMuted
                    )
                }
            }
        }

        // 5. After Card (Result or Truthful Error / No-Key Message)
        AnimatedVisibility(
            visible = !state.isRunning && state.hasResult,
            enter = fadeIn(
                animationSpec = tween(
                    durationMillis = FixPopMotion.SurfaceEnterMs,
                    easing = FixPopMotion.EnterEasing
                )
            ) + slideInVertically(
                animationSpec = tween(
                    durationMillis = FixPopMotion.SurfaceEnterMs,
                    easing = FixPopMotion.EnterEasing
                ),
                initialOffsetY = { 18 }
            ),
            exit = fadeOut(
                animationSpec = tween(
                    durationMillis = FixPopMotion.SurfaceExitMs,
                    easing = FixPopMotion.ExitEasing
                )
            )
        ) {
            val isError = state.errorMessage != null
            val resultText = state.resultText

            FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "After",
                        style = FixPopTextStyles.LabelMd,
                        color = FixPopColors.OnSurfaceMuted
                    )
                    FixPopStatusBadge(
                        text = if (isError) "Notice" else "Done",
                        tone = if (isError) BadgeTone.DANGER else BadgeTone.MINT
                    )
                }

                if (isError) {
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
                                .padding(top = 2.dp)
                                .size(20.dp)
                        )
                        Text(
                            text = state.errorMessage.orEmpty(),
                            style = FixPopTextStyles.BodyMd,
                            color = FixPopColors.OnSurface,
                            modifier = Modifier.weight(1f)
                        )
                    }
                } else if (resultText != null) {
                    Text(
                        text = resultText,
                        style = FixPopTextStyles.BodyLg,
                        color = FixPopColors.OnSurface
                    )
                    if (!state.noticeMessage.isNullOrBlank()) {
                        Text(
                            text = state.noticeMessage.orEmpty(),
                            style = FixPopTextStyles.BodySm,
                            color = FixPopColors.OnSurfaceMuted
                        )
                    }

                    FixPopDivider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        FixPopSecondaryButton(
                            text = if (copied) "Copied" else "Copy Result",
                            leadingIcon = if (copied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                            onClick = {
                                clipboardManager.setText(AnnotatedString(resultText))
                                copied = true
                            },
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
        shape = RoundedCornerShape(FixPopRadius.Md),
        color = FixPopColors.SurfaceElevated,
        contentColor = FixPopColors.OnSurface,
        border = BorderStroke(
            width = 1.dp,
            color = if (expanded) FixPopColors.Mint else FixPopColors.BorderSubtle
        ),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = FixPopSpacing.GutterMd, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = value,
                style = if (monospace) FixPopTextStyles.MonoSm else FixPopTextStyles.BodySm,
                color = if (enabled) FixPopColors.OnSurface else FixPopColors.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = FixPopColors.OnSurfaceMuted,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
