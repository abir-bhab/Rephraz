// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HistoryScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.ui.components.FixPopEmptyState
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.HistoryViewModel

/**
 * History timeline screen slot — owned by `ui-settings-rest`.
 */
@Composable
fun HistoryScreen(
    viewModel: HistoryViewModel,
    onNavigateBack: () -> Unit,
    onReRunInPlayground: (trigger: String, originalText: String) -> Unit,
    onTryPlayground: () -> Unit
) {
    val entries by viewModel.entries.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = FixPopSpacing.PageMargin,
            vertical = FixPopSpacing.GutterXl
        ),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.CardGap)
    ) {
        item {
            FixPopScreenHeader(
                title = "History",
                onBack = onNavigateBack
            )
        }
        if (entries.isEmpty()) {
            item {
                FixPopEmptyState(
                    message = "Nothing here yet — the texts you fix will live here.",
                    actionLabel = "Try Playground",
                    onAction = onTryPlayground
                )
            }
        }
    }
}
