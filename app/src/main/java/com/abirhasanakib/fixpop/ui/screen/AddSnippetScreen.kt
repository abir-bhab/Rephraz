// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/AddSnippetScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel

/**
 * Contextual Add / Edit Snippet screen slot — owned by `ui-commands`.
 */
@Composable
fun AddSnippetScreen(
    viewModel: CommandsViewModel,
    snippetId: Long?,
    onNavigateBack: () -> Unit
) {
    LaunchedEffect(snippetId) {
        if (snippetId != null && snippetId > 0L) {
            viewModel.prepareEditSnippet(snippetId)
        } else {
            viewModel.prepareCreateSnippet()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = FixPopSpacing.PageMargin, vertical = FixPopSpacing.GutterXl),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        FixPopScreenHeader(
            title = if (snippetId != null && snippetId > 0L) "Edit Snippet" else "Add Snippet",
            onBack = onNavigateBack
        )
    }
}
