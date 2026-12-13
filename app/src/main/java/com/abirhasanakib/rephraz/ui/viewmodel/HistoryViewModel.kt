// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/HistoryViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.engine.ReplacementHistoryEntry
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * ViewModel for the History screen.
 *
 * Exposes newest-first [ReplacementHistoryEntry] records from [AppContainer.engineStateRepository],
 * formatting `trigger · speed` when `entry.speedMode != null` and `trigger` alone for legacy/static entries (D1).
 */
class HistoryViewModel(private val container: AppContainer) : ViewModel() {

    val entries: StateFlow<List<ReplacementHistoryEntry>> = container.engineStateRepository.state
        .map { it.historyEntries }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = container.engineStateRepository.state.value.historyEntries
        )

    fun refresh() {
        container.engineStateRepository.refresh()
    }

    fun clearHistory() {
        container.engineStateRepository.clearHistory()
    }

    fun resolveAppDisplayName(packageName: String): String =
        UiFormatters.resolveAppDisplayName(container.appContext, packageName)

    fun formatRelativeTime(timestampMs: Long): String =
        UiFormatters.formatRelativeTime(timestampMs)

    /**
     * D1 badge format: `command · speed` when speedMode is present, `command` only when null.
     */
    fun formatEntryBadge(entry: ReplacementHistoryEntry): String {
        val speed = entry.speedMode
        return if (speed != null) {
            "${entry.trigger} · ${speed.displayName}"
        } else {
            entry.trigger
        }
    }
}
