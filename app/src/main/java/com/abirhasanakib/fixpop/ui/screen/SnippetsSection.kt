// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SnippetsSection.kt
package com.abirhasanakib.fixpop.ui.screen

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
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.ui.components.BadgeTone
import com.abirhasanakib.fixpop.ui.components.FixPopCard
import com.abirhasanakib.fixpop.ui.components.FixPopDestructiveButton
import com.abirhasanakib.fixpop.ui.components.FixPopDivider
import com.abirhasanakib.fixpop.ui.components.FixPopEmptyState
import com.abirhasanakib.fixpop.ui.components.FixPopPillChip
import com.abirhasanakib.fixpop.ui.components.FixPopPrimaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopSecondaryButton
import com.abirhasanakib.fixpop.ui.components.FixPopStatusBadge
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel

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
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        // 1. Instant Offline Banner Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            Icon(
                imageVector = Icons.Rounded.Bolt,
                contentDescription = null,
                tint = FixPopColors.Mint,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Works instantly · No AI · No Internet · No API Key",
                style = FixPopTextStyles.BodySm,
                color = FixPopColors.OnSurfaceMuted
            )
        }

        // 2. Category Filter Pills
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm)
        ) {
            CommandsViewModel.SNIPPET_CATEGORIES.forEach { category ->
                FixPopPillChip(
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
            FixPopEmptyState(
                message = emptyMessage,
                actionLabel = "Add Snippet",
                onAction = { onNavigateToAddSnippet(null) },
                usePrimaryButton = false
            )
        } else {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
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
        FixPopPrimaryButton(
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
    FixPopCard(verticalSpacing = FixPopSpacing.GutterMd) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterXs)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(FixPopSpacing.GutterSm),
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = snippet.trigger,
                        style = FixPopTextStyles.MonoMd,
                        color = FixPopColors.OnSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "expands to",
                        style = FixPopTextStyles.BodySm,
                        color = FixPopColors.OnSurfaceMuted,
                        maxLines = 1
                    )
                }

                if (showCategoryBadge) {
                    FixPopStatusBadge(
                        text = snippet.label,
                        tone = BadgeTone.NEUTRAL
                    )
                }
            }

            Text(
                text = snippet.body,
                style = FixPopTextStyles.BodyMd,
                color = FixPopColors.OnSurface,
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
