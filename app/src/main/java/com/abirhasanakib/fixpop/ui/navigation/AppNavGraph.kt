// app/src/main/java/com/abirhasanakib/fixpop/ui/navigation/AppNavGraph.kt
package com.abirhasanakib.fixpop.ui.navigation

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.ui.screen.BlacklistScreen
import com.abirhasanakib.fixpop.ui.screen.DashboardScreen
import com.abirhasanakib.fixpop.ui.screen.KeyManagerScreen
import com.abirhasanakib.fixpop.ui.screen.SnippetManagerScreen
import com.abirhasanakib.fixpop.ui.viewmodel.BlacklistViewModel
import com.abirhasanakib.fixpop.ui.viewmodel.DashboardViewModel
import com.abirhasanakib.fixpop.ui.viewmodel.KeyManagerViewModel
import com.abirhasanakib.fixpop.ui.viewmodel.SnippetViewModel

/**
 * Top-level navigation graph for the FixPop app.
 *
 * Each screen receives its ViewModel created here with manual DI.
 * ViewModels are scoped to the NavBackStackEntry so they survive
 * configuration changes but are cleaned up when the screen is popped.
 *
 * NOTE: We use remember {} for ViewModel creation because we're doing
 * manual DI (no Hilt). Each ViewModel is a plain class, not an
 * AndroidViewModel, so we construct them directly with their dependencies.
 */
@Composable
fun AppNavGraph(
    navController: NavHostController,
    application: FixPopApp
) {
    val container = application.container

    NavHost(
        navController = navController,
        startDestination = NavRoutes.Dashboard.route
    ) {
        // ── Dashboard ──
        composable(NavRoutes.Dashboard.route) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<DashboardViewModel>(
                factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return DashboardViewModel(container) as T
                    }
                }
            )
            DashboardScreen(
                viewModel = viewModel,
                onNavigateToSnippets = {
                    navController.navigate(NavRoutes.SnippetManager.route)
                },
                onNavigateToKeys = {
                    navController.navigate(NavRoutes.KeyManager.route)
                },
                onNavigateToBlacklist = {
                    navController.navigate(NavRoutes.Blacklist.route)
                }
            )
        }

        // ── Snippet Manager ──
        composable(NavRoutes.SnippetManager.route) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<SnippetViewModel>(
                factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return SnippetViewModel(container.snippetRepository) as T
                    }
                }
            )
            SnippetManagerScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        // ── Key Manager ──
        composable(NavRoutes.KeyManager.route) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<KeyManagerViewModel>(
                factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return KeyManagerViewModel(
                            keyManager = container.keyManager,
                            modelPreferences = container.modelPreferences,
                            quotaTracker = container.quotaTracker,
                            aiProviderClient = container.aiProviderClient
                        ) as T
                    }
                }
            )
            KeyManagerScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        // ── App Blacklist ──
        composable(NavRoutes.Blacklist.route) {
            val viewModel = androidx.lifecycle.viewmodel.compose.viewModel<BlacklistViewModel>(
                factory = object : androidx.lifecycle.ViewModelProvider.Factory {
                    @Suppress("UNCHECKED_CAST")
                    override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                        return BlacklistViewModel(
                            container.appContext,
                            container.blacklistRepository
                        ) as T
                    }
                }
            )
            BlacklistScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }
    }
}
