// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/CommandsScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.components.FixPopSegmentedControl
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsSegment
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel

/**
 * Commands screen slot (Commands / Playground / Snippets) — owned by `ui-commands`.
 */
@Composable
fun CommandsScreen(
    viewModel: CommandsViewModel,
    onNavigateToAddSnippet: (Long?) -> Unit
) {
    val selectedSegment by viewModel.selectedSegment.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = FixPopSpacing.PageMargin, vertical = FixPopSpacing.GutterXl),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        FixPopScreenHeader(title = "Commands")
        FixPopSegmentedControl(
            options = CommandsSegment.entries.map { it.label },
            selectedIndex = selectedSegment.ordinal,
            onSelect = { idx -> viewModel.selectSegment(CommandsSegment.entries[idx]) }
        )
        when (selectedSegment) {
            CommandsSegment.COMMANDS -> Unit
            CommandsSegment.PLAYGROUND -> PlaygroundPanel(viewModel = viewModel)
            CommandsSegment.SNIPPETS -> SnippetsSection(
                viewModel = viewModel,
                onNavigateToAddSnippet = onNavigateToAddSnippet
            )
        }
    }
}
