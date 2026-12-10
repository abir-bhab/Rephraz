// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HistoryScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.engine.ReplacementHistoryEntry
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopEmptyState
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.theme.SourceCodeProFontFamily
import com.abirhasanakib.fixpop.ui.viewmodel.HistoryViewModel
import kotlinx.coroutines.delay

/**
 * Calm Dark History timeline screen (contextual route, no bottom bar).
 *
 * - Header: Back button + "History" title only (no Undo/Redo buttons).
 * - Entry badges (D1): `?cmd · Speed` when `entry.speedMode != null`, or `?cmd` only when null.
 * - Entry body: Both "Original" (before transformation, or "Original not saved" for legacy entries
 *   without a stored original) and "Result" (after transformation), each with its own exact Copy button.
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
                    horizontal = FixPopSpacing.PageMargin,
                    vertical = FixPopSpacing.GutterXl
                ),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
        ) {
            FixPopScreenHeader(
                title = "History",
                onBack = onNavigateBack
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center
            ) {
                FixPopEmptyState(
                    message = "Nothing here yet — the texts you fix will live here.",
                    icon = Icons.Rounded.Schedule
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                horizontal = FixPopSpacing.PageMargin,
                vertical = FixPopSpacing.GutterXl
            ),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
        ) {
            item(key = "history_header") {
                Box(modifier = Modifier.padding(bottom = FixPopSpacing.GutterMd)) {
                    FixPopScreenHeader(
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
                val appDisplayName = remember(entry.packageName) {
                    viewModel.resolveAppDisplayName(entry.packageName)
                }
                val relativeTime = viewModel.formatRelativeTime(entry.timestampMs)

                HistoryEntryCard(
                    entry = entry,
                    appDisplayName = appDisplayName,
                    relativeTime = relativeTime,
                    isOriginalCopied = copiedTargetKey == originalCopyKey,
                    isResultCopied = copiedTargetKey == resultCopyKey,
                    onCopyOriginal = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("FixPop Original", entry.originalPreview)
                        )
                        copiedTargetKey = originalCopyKey
                    },
                    onCopyResult = {
                        val clipboard = context.getSystemService(ClipboardManager::class.java)
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText("FixPop Result", entry.resultPreview)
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
    isOriginalCopied: Boolean,
    isResultCopied: Boolean,
    onCopyOriginal: () -> Unit,
    onCopyResult: () -> Unit
) {
    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        // Card header: App icon + name/time on left, D1 trigger/speed pill badge on right
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
            ) {
                Surface(
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    color = FixPopColors.SurfaceElevated,
                    contentColor = FixPopColors.OnSurfaceMuted,
                    shadowElevation = 0.dp,
                    tonalElevation = 0.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = iconForPackage(entry.packageName),
                            contentDescription = null,
                            tint = FixPopColors.OnSurfaceMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = appDisplayName,
                        style = FixPopTextStyles.TitleSm,
                        color = FixPopColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = relativeTime,
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // D1 meta pill: `?cmd · Speed` when speedMode != null, `?cmd` only when null
            HistoryCommandBadge(entry = entry)
        }

        FixPopDivider()

        // Original (text before transformation)
        HistoryTextSection(
            label = "Original",
            text = entry.originalPreview,
            emptyPlaceholder = "Original not saved",
            copyContentDescription = "Copy original",
            isCopied = isOriginalCopied,
            isPrimaryText = false,
            onCopy = onCopyOriginal
        )

        FixPopDivider()

        // Result (text after transformation)
        HistoryTextSection(
            label = "Result",
            text = entry.resultPreview,
            emptyPlaceholder = "Cleared",
            copyContentDescription = "Copy result",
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
    isCopied: Boolean,
    isPrimaryText: Boolean,
    onCopy: () -> Unit
) {
    val hasText = text.isNotEmpty()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = label,
                style = FixPopTextStyles.LabelSm,
                color = FixPopColors.OnSurfaceMuted
            )
            if (hasText) {
                FixPopSecondaryButton(
                    text = if (isCopied) "Copied" else "Copy",
                    onClick = onCopy,
                    leadingIcon = if (isCopied) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                    mintStyle = isCopied,
                    contentPadding = PaddingValues(horizontal = FixPopSpacing.GutterMd, vertical = 6.dp),
                    modifier = Modifier.semantics {
                        contentDescription = copyContentDescription
                    }
                )
            }
        }
        if (hasText) {
            Text(
                text = text,
                style = if (isPrimaryText) FixPopTextStyles.BodyLg else FixPopTextStyles.BodyMd,
                color = FixPopColors.OnSurface
            )
        } else {
            Text(
                text = emptyPlaceholder,
                style = FixPopTextStyles.BodySm.copy(fontStyle = FontStyle.Italic),
                color = FixPopColors.OnSurfaceMuted
            )
        }
    }
}

@Composable
private fun HistoryCommandBadge(entry: ReplacementHistoryEntry) {
    val speed = entry.speedMode
    Surface(
        shape = CircleShape,
        color = FixPopColors.MintContainer,
        contentColor = FixPopColors.OnMintContainer,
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
            style = FixPopTextStyles.LabelSm,
            color = FixPopColors.OnMintContainer,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = FixPopSpacing.GutterMd, vertical = FixPopSpacing.GutterXs)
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
