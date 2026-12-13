// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/HistoryScreen.kt
package com.abirhasanakib.rephraz.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.engine.ReplacementHistoryEntry
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazEmptyState
import com.abirhasanakib.rephraz.ui.components.RephrazScreenHeader
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.rephraz.ui.viewmodel.HistoryViewModel
import kotlinx.coroutines.delay

/**
 * Calm Dark History timeline screen (contextual route, no bottom bar).
 *
 * - Header: Back button + "History" title only (no Undo/Redo buttons).
 * - Entry badges (D1): `?cmd · Speed` when `entry.speedMode != null`, or `?cmd` only when null.
 * - Entry body (Item 11): Shows a ~2.6-line preview of "Original" and "Result" by default
 *   (ending early on line 3 with "..." when longer). Tapping a card expands it in place to full
 *   text; tapping again collapses it. Copy buttons always copy the FULL stored text in both states.
 * - Empty state: Centered card with schedule icon and calm copy (no extra buttons).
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
                    vertical = RephrazSpacing.GutterXl
                ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.SectionGap)
        ) {
            RephrazScreenHeader(
                title = "History",
                onBack = onNavigateBack
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                RephrazEmptyState(
                    message = "Nothing here yet — the texts you fix will live here.",
                    icon = Icons.Rounded.Schedule
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = RephrazSpacing.PageMargin,
                vertical = RephrazSpacing.GutterXl
            ),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)
        ) {
            item(key = "history_header") {
                Box(modifier = Modifier.padding(bottom = RephrazSpacing.GutterMd)) {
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
        verticalSpacing = RephrazSpacing.GutterMd,
        onClick = onToggleExpand
    ) {
        // Card header: App icon + name/time on left, D1 trigger/speed pill badge on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
            ) {
                Surface(
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    color = RephrazColors.SurfaceElevated,
                    contentColor = RephrazColors.OnSurfaceMuted,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconForPackage(entry.packageName),
                            contentDescription = null,
                            tint = RephrazColors.OnSurfaceMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = appDisplayName,
                        style = RephrazTextStyles.TitleSm,
                        color = RephrazColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = relativeTime,
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // D1 meta pill: `?cmd · Speed` when speedMode != null, `?cmd` only when null
            HistoryCommandBadge(entry = entry)
        }

        RephrazDivider()

        // Original (text before transformation)
        HistoryTextSection(
            label = "Original",
            text = entry.originalPreview,
            emptyPlaceholder = "Original not saved",
            copyContentDescription = "Copy original",
            isExpanded = isExpanded,
            isCopied = isOriginalCopied,
            isPrimaryText = false,
            onCopy = onCopyOriginal
        )

        RephrazDivider()

        // Result (text after transformation)
        HistoryTextSection(
            label = "Result",
            text = entry.resultPreview,
            emptyPlaceholder = "Cleared",
            copyContentDescription = "Copy result",
            isExpanded = isExpanded,
            isCopied = isResultCopied,
            isPrimaryText = true,
            onCopy = onCopyResult
        )
    }
}

@Composable
private fun HistoryTextSection(
    label: String,
    text: String,
    emptyPlaceholder: String,
    copyContentDescription: String,
    isExpanded: Boolean,
    isCopied: Boolean,
    isPrimaryText: Boolean,
    onCopy: () -> Unit
) {
    val hasText = text.isNotEmpty()
    val textStyle = if (isPrimaryText) RephrazTextStyles.BodyLg else RephrazTextStyles.BodyMd
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = RephrazTextStyles.LabelSm,
                color = RephrazColors.OnSurfaceMuted
            )
            if (hasText) {
                RephrazSecondaryButton(
                    text = if (isCopied) "Copied" else "Copy",
                    onClick = onCopy,
                    leadingIcon = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    mintStyle = isCopied,
                    contentPadding = PaddingValues(horizontal = RephrazSpacing.GutterMd, vertical = 6.dp),
                    modifier = Modifier.semantics {
                        contentDescription = copyContentDescription
                    }
                )
            }
        }
        if (hasText) {
            if (isExpanded) {
                Text(
                    text = text,
                    style = textStyle,
                    color = RephrazColors.OnSurface
                )
            } else {
                HistoryPreviewText(
                    text = text,
                    style = textStyle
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
    style: TextStyle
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
            color = RephrazColors.OnSurface,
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

    // Verify visually that the candidate stays <= 3 lines and ends early on line 3.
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

@Composable
private fun HistoryCommandBadge(entry: ReplacementHistoryEntry) {
    val speed = entry.speedMode
    Surface(
        shape = CircleShape,
        color = RephrazColors.MintContainer,
        contentColor = RephrazColors.OnMintContainer,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp
    ) {
        Text(
            text = buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        fontFamily = SourceCodeProFontFamily,
                        fontWeight = FontWeight.Medium
                    )
                ) {
                    append(entry.trigger)
                }
                if (speed != null) {
                    append(" · ")
                    append(speed.displayName)
                }
            },
            style = RephrazTextStyles.LabelSm,
            color = RephrazColors.OnMintContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = RephrazSpacing.GutterMd, vertical = RephrazSpacing.GutterXs)
        )
    }
}

private fun iconForPackage(packageName: String): ImageVector {
    val lower = packageName.lowercase()
    return when {
        "whatsapp" in lower ||
            "telegram" in lower ||
            "messaging" in lower ||
            "mms" in lower ||
            "sms" in lower ||
            "slack" in lower ||
            "discord" in lower ||
            "messenger" in lower ||
            "orca" in lower ||
            "signal" in lower -> Icons.Outlined.ChatBubbleOutline

        "gmail" in lower ||
            "mail" in lower ||
            "outlook" in lower ||
            "gm" == lower.substringAfterLast('.') -> Icons.Outlined.MailOutline

        else -> Icons.Outlined.EditNote
    }
}
