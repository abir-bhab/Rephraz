// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SnippetsSection.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.ui.components.FixPopEmptyState
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel

/**
 * Offline Snippets section slot — owned by `ui-commands`.
 */
@Composable
fun SnippetsSection(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val snippets by viewModel.filteredStaticSnippets.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        if (snippets.isEmpty()) {
            FixPopEmptyState(
                message = "No snippets yet. Save a line you type often — like your signature.",
                actionLabel = "Add Snippet",
                onAction = { onNavigateToAddSnippet(null) },
                usePrimaryButton = false
            )
        }
    }
}
