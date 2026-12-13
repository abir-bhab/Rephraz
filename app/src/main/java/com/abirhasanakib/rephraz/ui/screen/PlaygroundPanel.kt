// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/PlaygroundPanel.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazRadius
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import kotlinx.coroutines.delay

private const val DEFAULT_VISIBLE_PLAYGROUND_CHIPS = 6

/**
 * Interactive Playground segment matching final Screen 15:
 * Command chips (no dropdown), Speed segmented control (mint active fill), Before input,
 * Run Test white pill, After + Done + Copy Result.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlaygroundPanel(
    viewModel: CommandsViewModel
) {
    val state by viewModel.playgroundState.collectAsStateWithLifecycle()
    val commands by viewModel.allAiCommandsForPlayground.collectAsStateWithLifecycle()
    val speedMode by viewModel.speedMode.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()

    val clipboardManager = LocalClipboardManager.current
    var copied by remember(state.resultText) { mutableStateOf(false) }
    var showAllChips by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_500L)
            copied = false
        }
    }

    val allTriggers = remember(commands, triggerPrefix) {
        commands.map { it.trigger }.ifEmpty { listOf("${triggerPrefix}fix") }
    }
    val visibleTriggers = remember(allTriggers, state.selectedTrigger, showAllChips) {
        if (showAllChips || allTriggers.size <= DEFAULT_VISIBLE_PLAYGROUND_CHIPS) {
            allTriggers
        } else {
            val base = allTriggers.take(DEFAULT_VISIBLE_PLAYGROUND_CHIPS).toMutableList()
            if (base.none { it.equals(state.selectedTrigger, ignoreCase = true) } &&
                allTriggers.any { it.equals(state.selectedTrigger, ignoreCase = true) }
            ) {
                base[base.lastIndex] = state.selectedTrigger
            }
            base
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
    ) {
        // 1. Command Chips (original chip design, no dropdown)
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "Command",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                visibleTriggers.forEach { trigger ->
                    val isSelected = trigger.equals(state.selectedTrigger, ignoreCase = true)
                    PlaygroundCommandChip(
                        trigger = trigger,
                        selected = isSelected,
                        enabled = !state.isRunning,
                        onClick = { viewModel.selectPlaygroundTrigger(trigger) }
                    )
                }
                if (allTriggers.size > DEFAULT_VISIBLE_PLAYGROUND_CHIPS) {
                    Surface(
                        onClick = { showAllChips = !showAllChips },
                        enabled = !state.isRunning,
                        shape = CircleShape,
                        color = RephrazColors.SurfaceCard,
                        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                        shadowElevation = 0.dp,
                        tonalElevation = 0.dp
                    ) {
                        Text(
                            text = if (showAllChips) "Less" else "More",
                            style = RephrazTextStyles.LabelSm,
                            color = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // 2. Speed Segmented Control (solid mint selected pill matching Screen 15)
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "Speed",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )
            PlaygroundSpeedControl(
                selectedMode = speedMode,
                enabled = !state.isRunning,
                onSelect = viewModel::setSpeedMode
            )
        }

        // 3. Before Input
        Column(verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)) {
            Text(
                text = "Before",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurfaceMuted
            )
            OutlinedTextField(
                value = state.inputText,
                onValueChange = viewModel::updatePlaygroundInput,
                modifier = Modifier.fillMaxWidth(),
                enabled = !state.isRunning,
                singleLine = false,
                minLines = 3,
                maxLines = 6,
                textStyle = RephrazTextStyles.BodyMd.copy(color = RephrazColors.OnSurface),
                placeholder = {
                    Text(
                        text = CommandsViewModel.DEFAULT_PLAYGROUND_SAMPLE,
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                },
                shape = RoundedCornerShape(RephrazRadius.Card),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = RephrazColors.SurfaceCard,
                    unfocusedContainerColor = RephrazColors.SurfaceCard,
                    disabledContainerColor = RephrazColors.SurfaceCard.copy(alpha = 0.7f),
                    focusedBorderColor = RephrazColors.Mint,
                    unfocusedBorderColor = RephrazColors.BorderSubtle,
                    cursorColor = RephrazColors.Mint
                )
            )
        }

        // 4. Run Test White Pill
        RephrazPrimaryButton(
            text = if (state.isRunning) "Running..." else "Run Test",
            onClick = viewModel::runPlaygroundTest,
            enabled = !state.isRunning,
            modifier = Modifier.fillMaxWidth()
        )

        // 5. Calm Loading Indicator
        AnimatedVisibility(
            visible = state.isRunning,
            enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs)),
            exit = fadeOut(tween(RephrazMotion.SurfaceExitMs))
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(RephrazRadius.Card),
                color = RephrazColors.SurfaceCard,
                border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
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
                        text = "Running ${state.selectedTrigger}...",
                        style = RephrazTextStyles.BodyMd,
                        color = RephrazColors.OnSurfaceMuted
                    )
                }
            }
        }

        // 6. After Result + Done + Copy Result
        AnimatedVisibility(
            visible = !state.isRunning && state.hasResult,
            enter = fadeIn(tween(RephrazMotion.SurfaceEnterMs)) +
                slideInVertically(tween(RephrazMotion.SurfaceEnterMs)) { 14 },
            exit = fadeOut(tween(RephrazMotion.SurfaceExitMs))
        ) {
            val isError = state.errorMessage != null
            val resultText = state.resultText

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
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
                    Text(
                        text = if (isError) "Error" else "Done",
                        style = RephrazTextStyles.LabelSm,
                        color = if (isError) RephrazColors.Danger else RephrazColors.Mint
                    )
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(RephrazRadius.Card),
                    color = RephrazColors.SurfaceCard,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isError) RephrazColors.Danger.copy(alpha = 0.5f) else RephrazColors.BorderSubtle
                    ),
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Text(
                        text = if (isError) state.errorMessage.orEmpty() else resultText.orEmpty(),
                        style = RephrazTextStyles.BodyMd,
                        color = if (isError) RephrazColors.Danger else RephrazColors.OnSurface,
                        modifier = Modifier.padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd)
                    )
                }

                if (!isError && !resultText.isNullOrEmpty()) {
                    Surface(
                        onClick = {
                            clipboardManager.setText(AnnotatedString(resultText))
                            copied = true
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = CircleShape,
                        color = RephrazColors.SurfaceCard,
                        contentColor = RephrazColors.OnSurface,
                        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
                        shadowElevation = 0.dp,
                        tonalElevation = 0.dp
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (copied) "Copied" else "Copy Result",
                                style = RephrazTextStyles.LabelMd,
                                color = if (copied) RephrazColors.Mint else RephrazColors.OnSurface
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaygroundCommandChip(
    trigger: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bgColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.MintContainer else RephrazColors.SurfaceCard,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pgChipBg"
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.Mint.copy(alpha = 0.4f) else RephrazColors.BorderSubtle,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pgChipBorder"
    )
    val textColor by animateColorAsState(
        targetValue = if (selected) RephrazColors.OnMintContainer else RephrazColors.OnSurfaceMuted,
        animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
        label = "pgChipText"
    )

    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        color = bgColor,
        contentColor = textColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Text(
            text = trigger,
            style = RephrazTextStyles.MonoSm,
            color = textColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PlaygroundSpeedControl(
    selectedMode: SpeedMode,
    enabled: Boolean,
    onSelect: (SpeedMode) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CircleShape,
        color = RephrazColors.SurfaceCard,
        border = BorderStroke(1.dp, RephrazColors.BorderSubtle),
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(RephrazSpacing.GutterXs),
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            SpeedMode.entries.forEach { mode ->
                val isSelected = mode == selectedMode
                val bgColor by animateColorAsState(
                    targetValue = if (isSelected) RephrazColors.Mint else Color.Transparent,
                    animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                    label = "pgSpeedBg"
                )
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) RephrazColors.OnMint else RephrazColors.OnSurfaceMuted,
                    animationSpec = tween(durationMillis = RephrazMotion.StateChangeMs),
                    label = "pgSpeedText"
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(bgColor)
                        .clickable(enabled = enabled) { onSelect(mode) }
                        .padding(vertical = 6.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = mode.displayName,
                        style = RephrazTextStyles.LabelMd,
                        color = textColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
