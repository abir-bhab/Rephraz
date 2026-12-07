// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/HomeScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.DashboardViewModel

/**
 * Home (Dashboard) screen slot — owned by `ui-home-keys`.
 */
@Composable
fun HomeScreen(
    viewModel: DashboardViewModel,
    onNavigateToKeys: () -> Unit,
    onNavigateToSettings: () -> Unit,
    onNavigateToHistory: () -> Unit,
    onNavigateToOnboardingStep2: () -> Unit
) {
    val state by viewModel.state.collectAsStateWithLifecycle()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = FixPopSpacing.PageMargin,
            vertical = FixPopSpacing.GutterXl
        ),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        item {
            FixPopScreenHeader(
                title = "Dashboard",
                subtitle = if (state.isServiceConnected) {
                    "Your writing assistant is ready"
                } else {
                    "Turn on FixPop to use commands in any app"
                }
            )
        }
    }
}
