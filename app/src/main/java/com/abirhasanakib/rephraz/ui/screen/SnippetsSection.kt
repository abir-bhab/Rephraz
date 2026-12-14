// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/SnippetsSection.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDividedCard
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazUndoBar
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel

/**
 * Offline Snippets segment matching final Screens 12 (Empty) and 13 (List).
 *
 * - Empty state: centered bolt hero, example card (disappears forever after first real snippet),
 *   full-width "+ Add Snippet" white pill, offline caption below.
 * - List state: one divided panel with compact rows (mint trigger + muted text left, Edit | Delete right),
 *   Undo bar above "+ Add Snippet" on delete, full-width "+ Add Snippet" pill, offline caption below.
 */
@Composable
fun SnippetsSection(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val snippets by viewModel.allStaticSnippets.collectAsStateWithLifecycle()
    val hasEverCreatedSnippet by viewModel.hasEverCreatedSnippet.collectAsStateWithLifecycle()
    val triggerPrefix by viewModel.triggerPrefix.collectAsStateWithLifecycle()
    val pendingUndo by viewModel.pendingUndo.collectAsStateWithLifecycle()

    val showSnippetUndo = pendingUndo?.forAiCommands == false

    if (snippets.isEmpty()) {
        // ── Screen 12: Snippets Empty ──
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = RephrazSpacing.GutterLg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterMd)
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(RephrazColors.MintContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Bolt,
                        contentDescription = null,
                        tint = RephrazColors.OnMintContainer,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Text(
                    text = "No snippets yet",
                    style = RephrazTextStyles.TitleMd,
                    color = RephrazColors.OnSurface,
                    textAlign = TextAlign.Center
                )

                Text(
                    text = "Save text you type often, like your address or phone number, and insert it with a trigger.",
                    style = RephrazTextStyles.BodyMd,
                    color = RephrazColors.OnSurfaceMuted,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = 320.dp)
                )
            }

            // Example card disappears forever after first real snippet
            if (!hasEverCreatedSnippet) {
                RephrazCard(
                    contentPadding = PaddingValues(RephrazSpacing.GutterLg),
                    verticalSpacing = 0.dp
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
                        ) {
                            Text(
                                text = "${triggerPrefix}addr",
                                style = RephrazTextStyles.MonoMd,
                                color = RephrazColors.Mint
                            )
                            Text(
                                text = "742 Maple Street, Austin, TX",
                                style = RephrazTextStyles.BodySm,
                                color = RephrazColors.OnSurfaceMuted,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))
                        Text(
                            text = "Example",
                            style = RephrazTextStyles.LabelSm,
                            color = RephrazColors.OnSurfaceMuted
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = showSnippetUndo,
                enter = fadeIn(tween(RephrazMotion.StateChangeMs)) + expandVertically(tween(RephrazMotion.StateChangeMs)),
                exit = fadeOut(tween(RephrazMotion.StateChangeMs)) + shrinkVertically(tween(RephrazMotion.StateChangeMs))
            ) {
                pendingUndo?.takeIf { !it.forAiCommands }?.let { undo ->
                    RephrazUndoBar(
                        message = undo.message,
                        onUndo = viewModel::undoLastDelete
                    )
                }
            }

            RephrazPrimaryButton(
                text = "+ Add Snippet",
                onClick = { onNavigateToAddSnippet(null) },
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Works instantly · No AI · No Internet · No API Key",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                textAlign = TextAlign.Center
            )
        }
    } else {
        // ── Screen 13: Snippets List ──
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterLg)
        ) {
            RephrazDividedCard {
                snippets.forEachIndexed { index, snippet ->
                    key(snippet.id) {
                        SnippetCompactRow(
                            snippet = snippet,
                            onEdit = { onNavigateToAddSnippet(snippet.id) },
                            onDelete = { viewModel.deleteCommand(snippet) }
                        )
                    }
                    if (index < snippets.lastIndex) {
                        RephrazDivider()
                    }
                }
            }

            AnimatedVisibility(
                visible = showSnippetUndo,
                enter = fadeIn(tween(RephrazMotion.StateChangeMs)) + expandVertically(tween(RephrazMotion.StateChangeMs)),
                exit = fadeOut(tween(RephrazMotion.StateChangeMs)) + shrinkVertically(tween(RephrazMotion.StateChangeMs))
            ) {
                pendingUndo?.takeIf { !it.forAiCommands }?.let { undo ->
                    RephrazUndoBar(
                        message = undo.message,
                        onUndo = viewModel::undoLastDelete
                    )
                }
            }

            RephrazPrimaryButton(
                text = "+ Add Snippet",
                onClick = { onNavigateToAddSnippet(null) },
                modifier = Modifier.fillMaxWidth()
            )

            Text(
                text = "Works instantly · No AI · No Internet · No API Key",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun SnippetCompactRow(
    snippet: SnippetEntity,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = RephrazSpacing.GutterLg, vertical = RephrazSpacing.GutterMd),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = snippet.trigger,
                style = RephrazTextStyles.MonoMd,
                color = RephrazColors.Mint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = snippet.body,
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Spacer(modifier = Modifier.width(RephrazSpacing.GutterMd))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Text(
                text = "Edit",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.OnSurface,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onEdit)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
            Text(
                text = "|",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.BorderSubtle
            )
            Text(
                text = "Delete",
                style = RephrazTextStyles.LabelMd,
                color = RephrazColors.Danger,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onDelete)
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            )
        }
    }
}
