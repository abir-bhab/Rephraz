// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/SettingsScreen.kt
package com.abirhasanakib.fixpop.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.abirhasanakib.fixpop.ui.components.FixPopScreenHeader
import com.abirhasanakib.fixpop.ui.theme.FixPopSpacing
import com.abirhasanakib.fixpop.ui.viewmodel.SettingsViewModel

/**
 * Settings screen slot (D4-compliant) — owned by `ui-settings-rest`.
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onNavigateToOnboarding: () -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            horizontal = FixPopSpacing.PageMargin,
            vertical = FixPopSpacing.GutterXl
        ),
        verticalArrangement = Arrangement.spacedBy(FixPopSpacing.SectionGap)
    ) {
        item {
            FixPopScreenHeader(title = "Settings")
        }
    }
}
