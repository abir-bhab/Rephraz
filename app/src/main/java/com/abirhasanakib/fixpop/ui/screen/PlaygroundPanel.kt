// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/PlaygroundPanel.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.ui.theme.FixPopColors
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.theme.FixPopTextStyles
import com.abirhasanakib.fixpop.ui.viewmodel.CommandsViewModel

/**
 * Playground panel slot — owned by `ui-commands`.
 */
@Composable
fun PlaygroundPanel(
    viewModel: CommandsViewModel
) {
    val state by viewModel.playgroundState.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        Text(
            text = state.selectedTrigger,
            style = FixPopTextStyles.MonoMd,
            color = FixPopColors.OnSurface
        )
    }
}
