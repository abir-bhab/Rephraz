// app/src/main/java/com/abirhasanakib/rephraz/ui/screen/SnippetsSection.kt
package com.abirhasanakib.rephraz.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.ui.components.BadgeTone
import com.abirhasanakib.rephraz.ui.components.RephrazCard
import com.abirhasanakib.rephraz.ui.components.RephrazDestructiveButton
import com.abirhasanakib.rephraz.ui.components.RephrazDivider
import com.abirhasanakib.rephraz.ui.components.RephrazEmptyState
import com.abirhasanakib.rephraz.ui.components.RephrazPillChip
import com.abirhasanakib.rephraz.ui.components.RephrazPrimaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazSecondaryButton
import com.abirhasanakib.rephraz.ui.components.RephrazStatusBadge
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazSpacing
import com.abirhasanakib.rephraz.ui.theme.RephrazTextStyles
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel

/**
 * Offline Snippets segment inside the Commands tab.
 *
 * Displays instant, non-AI text expansion shortcuts with category filter pills,
 * empty state handling, and navigation to Add / Edit Snippet.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SnippetsSection(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val selectedCategory by viewModel.selectedSnippetCategory.collectAsStateWithLifecycle()
    val allStaticSnippets by viewModel.allStaticSnippets.collectAsStateWithLifecycle()
    val filteredSnippets by viewModel.filteredStaticSnippets.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)
    ) {
        // 1. Instant Offline Banner Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = RephrazColors.Mint,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Works instantly · No AI · No Internet · No API Key",
                style = RephrazTextStyles.BodySm,
                color = RephrazColors.OnSurfaceMuted
            )
        }

        // 2. Category Filter Pills
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm)
        ) {
            CommandsViewModel.SNIPPET_CATEGORIES.forEach { category ->
                RephrazPillChip(
                    text = category,
                    selected = category == selectedCategory,
                    onClick = { viewModel.selectSnippetCategory(category) }
                )
            }
        }

        // 3. Snippets List OR Snippets — Empty State
        if (filteredSnippets.isEmpty()) {
            val emptyMessage = if (allStaticSnippets.isEmpty()) {
                "No snippets yet. Save a line you type often — like your signature."
            } else {
                "No snippets in $selectedCategory yet."
            }
            RephrazEmptyState(
                message = emptyMessage
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(RephrazSpacing.CardGap)
            ) {
                filteredSnippets.forEach { snippet ->
                    key(snippet.id) {
                        SnippetItemCard(
                            snippet = snippet,
                            showCategoryBadge = selectedCategory == "All" && snippet.label.isNotBlank(),
                            onEdit = { onNavigateToAddSnippet(snippet.id) },
                            onDelete = { viewModel.deleteCommand(snippet) }
                        )
                    }
                }
            }
        }

        // 4. Bottom Primary CTA
        RephrazPrimaryButton(
            text = "Add Snippet",
            leadingIcon = Icons.Rounded.Add,
            onClick = { onNavigateToAddSnippet(null) },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SnippetItemCard(
    snippet: SnippetEntity,
    showCategoryBadge: Boolean,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    RephrazCard(verticalSpacing = RephrazSpacing.GutterMd) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterXs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(RephrazSpacing.GutterSm),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = snippet.trigger,
                        style = RephrazTextStyles.MonoMd,
                        color = RephrazColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "expands to",
                        style = RephrazTextStyles.BodySm,
                        color = RephrazColors.OnSurfaceMuted,
                        maxLines = 1
                    )
                }

                if (showCategoryBadge) {
                    RephrazStatusBadge(
                        text = snippet.label,
                        tone = BadgeTone.NEUTRAL
                    )
                }
            }

            Text(
                text = snippet.body,
                style = RephrazTextStyles.BodyMd,
                color = RephrazColors.OnSurface,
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
