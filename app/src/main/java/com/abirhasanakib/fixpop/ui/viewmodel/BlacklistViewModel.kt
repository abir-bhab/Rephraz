// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/BlacklistViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.local.repository.BlacklistRepository
import com.abirhasanakib.fixpop.service.TextReplaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel for the App Blacklist screen.
 *
 * Loads all installed applications asynchronously via PackageManager,
 * combines them with the Room blacklist for reactive toggle state,
 * and provides search/filter functionality.
 */
class BlacklistViewModel(
    private val appContext: Context,
    private val repository: BlacklistRepository
) : ViewModel() {

    /**
     * Represents an installed app with its blacklist toggle state.
     */
    data class AppItem(
        val packageName: String,
        val appLabel: String,
        val isBlacklisted: Boolean
    )

    // ── Installed Apps (loaded once) ──

    private val _installedApps = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    private val _isLoading = MutableStateFlow(true)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    // ── Search ──

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    /**
     * Reactive list combining installed apps with blacklist state.
     * Automatically updates when:
     * - Blacklist changes in Room
     * - Search query changes
     * - Installed apps are loaded
     */
    val appList: StateFlow<List<AppItem>> = combine(
        _installedApps,
        repository.allBlacklisted,
        _searchQuery
    ) { installed, blacklisted, query ->
        val blacklistedSet = blacklisted.map { it.packageName }.toSet()

        installed
            .map { (pkg, label) ->
                AppItem(
                    packageName = pkg,
                    appLabel = label,
                    isBlacklisted = pkg in blacklistedSet
                )
            }
            .filter { app ->
                if (query.isBlank()) true
                else app.appLabel.contains(query, ignoreCase = true) ||
                     app.packageName.contains(query, ignoreCase = true)
            }
            .sortedWith(
                compareByDescending<AppItem> { it.isBlacklisted }
                    .thenBy { it.appLabel.lowercase() }
            )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // ── Toast ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
    }

    init {
        loadInstalledApps()
    }

    // ── Actions ──

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    /**
     * Toggle the blacklist state of an app.
     * Adds to blacklist if currently allowed, removes if currently blacklisted.
     * Also notifies the running TextReplaceService to refresh its in-memory set.
     */
    fun toggleBlacklist(app: AppItem) {
        viewModelScope.launch {
            try {
                if (app.isBlacklisted) {
                    repository.remove(app.packageName)
                    _toastMessage.value = "${app.appLabel} removed from blacklist"
                } else {
                    repository.add(app.packageName, app.appLabel)
                    _toastMessage.value = "${app.appLabel} blacklisted"
                }

                // Notify running service to refresh its in-memory blacklist
                TextReplaceService.instance?.refreshBlacklist()
            } catch (e: Exception) {
                _toastMessage.value = "Error: ${e.message}"
            }
        }
    }

    /**
     * Load all installed applications from PackageManager on a background thread.
     *
     * Filters out:
     * - Our own app
     * - System apps without a launcher intent (services, providers, etc.)
     *
     * Sorts alphabetically by display label.
     */
    private fun loadInstalledApps() {
        viewModelScope.launch {
            _isLoading.value = true
            val apps = withContext(Dispatchers.IO) {
                try {
                    val pm = appContext.packageManager
                    val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getInstalledApplications(
                            PackageManager.ApplicationInfoFlags.of(0)
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getInstalledApplications(0)
                    }

                    installedApps
                        .filter { appInfo ->
                            // Include apps that have a launcher activity (user-visible apps)
                            // or are not purely system framework packages
                            val hasLauncher = pm.getLaunchIntentForPackage(appInfo.packageName) != null
                            val isUpdatedSystem = appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
                            (hasLauncher || isUpdatedSystem) &&
                                appInfo.packageName != appContext.packageName
                        }
                        .map { appInfo ->
                            val label = appInfo.loadLabel(pm).toString()
                            Pair(appInfo.packageName, label)
                        }
                        .sortedBy { it.second.lowercase() }
                } catch (e: Exception) {
                    emptyList()
                }
            }
            _installedApps.value = apps
            _isLoading.value = false
        }
    }
}
