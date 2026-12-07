// app/src/main/java/com/abirhasanakib/fixpop/ui/screen/KeysScreen.kt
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
import com.abirhasanakib.fixpop.ui.viewmodel.KeyManagerViewModel

/**
 * API Keys screen slot — owned by `ui-home-keys`.
 * Note: Must use `LazyColumn(` and NEVER `.take(8)` or outer `verticalScroll(`.
 */
@Composable
fun KeysScreen(
    viewModel: KeyManagerViewModel
) {
    val keysState by viewModel.keysState.collectAsStateWithLifecycle()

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
                title = "API Keys",
                subtitle = "Your key stays only on your phone"
            )
        }
        item {
            val total = keysState.values.sumOf { it.size }
            if (total == 0) {
                // Placeholder replaced by ui-home-keys
            }
        }
    }
}
