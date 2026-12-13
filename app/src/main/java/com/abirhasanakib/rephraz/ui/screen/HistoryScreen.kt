// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/HistoryScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.ReplacementHistoryEntry
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.HistoryViewModel
import kotlinx.coroutines.delay

/**
 * Calm Dark History timeline screen matching final HTML Screens 20 (List) and 21 (Empty).
 *
 * - Header: Back button + "History" title. Bottom nav stays visible with Home active.
 * - Empty state (Screen 21): Centered muted text directly on #0B0B0E (no card, no icon).
 * - List cards (Screen 20): Mint trigger chip left + "$appDisplayName · $relativeTime" muted right,
 *   Original + Copy (muted) + ~2.6-line preview (or italic "Original not saved"), divider,
 *   Result (mint) + Copy (mint) + ~2.6-line preview. Tapping a card expands/collapses full text;
 *   Copy always copies the full stored text.
 */
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onNavigateBack: () -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onReRunInPlayground: (trigger: String, originalText: String) -> Unit,
    @Suppress("UNUSED_PARAMETER")
    onTryPlayground: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val entries by viewModel.entries.collectAsStateWithLifecycle()

    var copiedTargetKey by remember { mutableStateOf<String?>(null) }
    var expandedEntryKeys by remember { mutableStateOf<Set<String>>(emptySet()) }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refresh()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(copiedTargetKey) {
        if (copiedTargetKey != null) {
            delay(1_500L)
            copiedTargetKey = null
        }
    }

    if (entries.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    horizontal = RephrazSpacing.PageMargin,
                    vertical = RephrazSpacing.GutterLg
                ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
        ) {
            RephrazScreenHeader(
                title = "History",
                onBack = onNavigateBack
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = RephrazSpacing.GutterLg),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "No history yet. Your fixes will appear here.",
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurfaceMuted,
                    textAlign = TextAlign.Center
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = RephrazSpacing.PageMargin,
                end = RephrazSpacing.PageMargin,
                top = RephrazSpacing.GutterLg,
                bottom = 24.dp
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
        ) {
            item(key = "history_header") {
                Box(modifier = Modifier.padding(bottom = RephrazSpacing.GutterXs)) {
                    RephrazScreenHeader(
                        title = "History",
                        onBack = onNavigateBack
                    )
                }
            }

            itemsIndexed(
                items = entries,
                key = { index, entry -> "${entry.timestampMs}_${entry.trigger}_$index" }
            ) { index, entry ->
                val entryKey = "${entry.timestampMs}_${entry.trigger}_$index"
                val originalCopyKey = "${entryKey}:original"
                val resultCopyKey = "${entryKey}:result"
                val isExpanded = entryKey in expandedEntryKeys
                val appDisplayName = remember(entry.packageName) {
                    viewModel.resolveAppDisplayName(entry.packageName)
                }
                val relativeTime = viewModel.formatRelativeTime(entry.timestampMs)

                HistoryEntryCard(
                    entry = entry,
                    appDisplayName = appDisplayName,
                    relativeTime = relativeTime,
                    isExpanded = isExpanded,
                    isOriginalCopied = copiedTargetKey == originalCopyKey,
                    isResultCopied = copiedTargetKey == resultCopyKey,
                    onToggleExpand = {
                        expandedEntryKeys = if (isExpanded) {
                            expandedEntryKeys - entryKey
                        } else {
                            expandedEntryKeys + entryKey
                        }
                    },
                    onCopyOriginal = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("Rephraz Original", entry.originalPreview)
                        )
                        copiedTargetKey = originalCopyKey
                    },
                    onCopyResult = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("Rephraz Result", entry.resultPreview)
                        )
                        copiedTargetKey = resultCopyKey
                    }
                )
            }
        }
    }
}

@Composable
private fun HistoryEntryCard(
    entry: ReplacementHistoryEntry,
    appDisplayName: String,
    relativeTime: String,
    isExpanded: Boolean,
    isOriginalCopied: Boolean,
    isResultCopied: Boolean,
    onToggleExpand: () -> Unit,
    onCopyOriginal: () -> Unit,
    onCopyResult: () -> Unit
) {
    RephrazCard(
        verticalSpacing = RephrazSpacing.GutterSm,
        onClick = onToggleExpand
    ) {
        // Header row: mint trigger pill left, "$appDisplayName · $relativeTime" muted right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                shape = CircleShape,
                color = RephrazColors.MintContainer,
                contentColor = RephrazColors.OnMintContainer,
                shadowElevation = 0.dp,
                tonalElevation = 0.dp
            ) {
                Text(
                    text = entry.trigger,
                    style = RephrazTextStyles.MonoSm,
                    color = RephrazColors.OnMintContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp)
                )
            }

            Text(
                text = "$appDisplayName · $relativeTime",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Original section
        HistoryTextSection(
            label = "Original",
            labelColor = RephrazColors.OnSurfaceMuted,
            copyColor = RephrazColors.OnSurfaceMuted,
            text = entry.originalPreview,
            textStyle = RephrazTextStyles.BodySm,
            textColor = RephrazColors.OnSurfaceMuted,
            emptyPlaceholder = "Original not saved",
            copyContentDescription = "Copy original",
            isExpanded = isExpanded,
            isCopied = isOriginalCopied,
            onCopy = onCopyOriginal
        )

        RephrazDivider()

        // Result section
        HistoryTextSection(
            label = "Result",
            labelColor = RephrazColors.Mint,
            copyColor = RephrazColors.Mint,
            text = entry.resultPreview,
            textStyle = RephrazTextStyles.BodyMd,
            textColor = RephrazColors.OnSurface,
            emptyPlaceholder = "Cleared",
            copyContentDescription = "Copy result",
            isExpanded = isExpanded,
            isCopied = isResultCopied,
            onCopy = onCopyResult
        )
    }
}

@Composable
private fun HistoryTextSection(
    label: String,
    labelColor: androidx.compose.ui.graphics.Color,
    copyColor: androidx.compose.ui.graphics.Color,
    text: String,
    textStyle: TextStyle,
    textColor: androidx.compose.ui.graphics.Color,
    emptyPlaceholder: String,
    copyContentDescription: String,
    isExpanded: Boolean,
    isCopied: Boolean,
    onCopy: () -> Unit
) {
    val hasText = text.isNotEmpty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = RephrazTextStyles.LabelSm,
                color = labelColor
            )
            if (hasText) {
                Text(
                    text = if (isCopied) "Copied" else "Copy",
                    style = RephrazTextStyles.LabelSm,
                    color = if (isCopied) RephrazColors.Mint else copyColor,
                    modifier = Modifier
                        .semantics { contentDescription = copyContentDescription }
                        .clickable(onClick = onCopy)
                        .padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
        if (hasText) {
            if (isExpanded) {
                Text(
                    text = text,
                    style = textStyle,
                    color = textColor
                )
            } else {
                HistoryPreviewText(
                    text = text,
                    style = textStyle,
                    color = textColor
                )
            }
        } else {
            Text(
                text = emptyPlaceholder,
                style = RephrazTextStyles.BodySm.copy(fontStyle = FontStyle.Italic),
                color = RephrazColors.OnSurfaceMuted
            )
        }
    }
}

@Composable
private fun HistoryPreviewText(
    text: String,
    style: TextStyle,
    color: androidx.compose.ui.graphics.Color
) {
    val textMeasurer = rememberTextMeasurer()
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val maxWidthPx = constraints.maxWidth
        val displayText = remember(text, style, maxWidthPx) {
            if (maxWidthPx <= 0) {
                text
            } else {
                computeHistoryPreviewText(
                    text = text,
                    style = style,
                    maxWidthPx = maxWidthPx,
                    textMeasurer = textMeasurer
                )
            }
        }
        Text(
            text = displayText,
            style = style,
            color = color,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun computeHistoryPreviewText(
    text: String,
    style: TextStyle,
    maxWidthPx: Int,
    textMeasurer: androidx.compose.ui.text.TextMeasurer
): String {
    val layoutConstraints = Constraints(maxWidth = maxWidthPx)
    val fullLayout = textMeasurer.measure(
        text = text,
        style = style,
        constraints = layoutConstraints
    )
    if (fullLayout.lineCount <= 2) return text

    val line3Width = fullLayout.getLineRight(2) - fullLayout.getLineLeft(2)
    val needsEarlyCut = fullLayout.lineCount > 3 ||
        line3Width > maxWidthPx * HistoryPreviewFormatter.THIRD_LINE_TRIGGER_FRACTION
    if (!needsEarlyCut) return text

    val ellipsisWidth = textMeasurer.measure(
        text = HistoryPreviewFormatter.PREVIEW_ELLIPSIS,
        style = style
    ).size.width.toFloat()

    val line3Start = fullLayout.getLineStart(2)
    val line3End = fullLayout.getLineEnd(2, visibleEnd = true)
    val targetLine3TextWidth = (maxWidthPx * HistoryPreviewFormatter.THIRD_LINE_TARGET_FRACTION - ellipsisWidth)
        .coerceAtLeast(0f)

    val probeOffset = fullLayout.getOffsetForPosition(
        Offset(
            x = (fullLayout.getLineLeft(2) + targetLine3TextWidth).coerceAtLeast(0f),
            y = fullLayout.getLineTop(2) + 1f
        )
    ).coerceIn(line3Start, line3End)

    var candidateEnd = probeOffset
    var candidate = HistoryPreviewFormatter.buildTruncatedPreview(
        text = text,
        proposedEnd = candidateEnd,
        line3Start = line3Start
    )

    repeat(16) {
        val measured = textMeasurer.measure(
            text = candidate,
            style = style,
            constraints = layoutConstraints
        )
        val fitsThreeLines = measured.lineCount <= 3
        val lastLineWidth = if (measured.lineCount >= 3) {
            measured.getLineRight(2) - measured.getLineLeft(2)
        } else {
            0f
        }
        val endsEarlyEnough = measured.lineCount < 3 ||
            lastLineWidth <= maxWidthPx * HistoryPreviewFormatter.THIRD_LINE_MAX_FRACTION
        if (fitsThreeLines && endsEarlyEnough) {
            return candidate
        }
        val steppedBack = HistoryPreviewFormatter.stepBackOneGrapheme(text, candidateEnd)
        if (steppedBack >= candidateEnd || steppedBack <= 0) {
            return candidate
        }
        candidateEnd = steppedBack
        val prefix = text.substring(0, candidateEnd).trimEnd()
        candidate = "$prefix${HistoryPreviewFormatter.PREVIEW_ELLIPSIS}"
    }
    return candidate
}
