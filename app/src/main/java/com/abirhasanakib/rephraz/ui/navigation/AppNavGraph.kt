// app/src/main/java/com/abirhasanakib/rephraz/ui/navigation/AppNavGraph.kt
package com.abirhasanakib.rephraz.ui.navigation

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.abirhasanakib.rephraz.RephrazApp
import com.abirhasanakib.rephraz.ui.components.RephrazBottomBar
import com.abirhasanakib.rephraz.ui.screen.AddSnippetScreen
import com.abirhasanakib.rephraz.ui.screen.CommandsScreen
import com.abirhasanakib.rephraz.ui.screen.HistoryScreen
import com.abirhasanakib.rephraz.ui.screen.HomeScreen
import com.abirhasanakib.rephraz.ui.screen.KeysScreen
import com.abirhasanakib.rephraz.ui.screen.OnboardingScreen
import com.abirhasanakib.rephraz.ui.screen.SettingsScreen
import com.abirhasanakib.rephraz.ui.screen.SetupPermissionsScreen
import com.abirhasanakib.rephraz.ui.theme.RephrazColors
import com.abirhasanakib.rephraz.ui.theme.RephrazMotion
import com.abirhasanakib.rephraz.ui.viewmodel.CommandsViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.DashboardViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.HistoryViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.KeyManagerViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.OnboardingViewModel
import com.abirhasanakib.rephraz.ui.viewmodel.SettingsViewModel

/**
 * Top-level Calm Dark application shell and navigation graph.
 *
 * Hosts the 4-tab bottom navigation bar (`Home`, `Commands`, `Keys`, `Settings` — also visible
 * on `History` with `Home` active) and full-screen contextual destinations
 * (`Onboarding`, `SetupPermissions`, `AddSnippet`).
 */
@Composable
fun AppNavGraph(
    navController: NavHostController,
    application: RephrazApp
) {
    val container = application.container

    val startDestination = remember(container) {
        if (OnboardingViewModel.shouldShowOnboardingOnLaunch(container)) {
            NavRoutes.Onboarding.route
        } else {
            NavRoutes.Home.route
        }
    }

    val dashboardViewModel: DashboardViewModel = viewModel(
        factory = singleVmFactory { DashboardViewModel(container) }
    )
    val commandsViewModel: CommandsViewModel = viewModel(
        factory = singleVmFactory { CommandsViewModel(container) }
    )
    val keyManagerViewModel: KeyManagerViewModel = viewModel(
        factory = singleVmFactory {
            KeyManagerViewModel(
                keyManager = container.keyManager,
                modelPreferences = container.modelPreferences,
                quotaTracker = container.quotaTracker,
                aiProviderClient = container.aiProviderClient,
                engineStateRepository = container.engineStateRepository
            )
        }
    )
    val settingsViewModel: SettingsViewModel = viewModel(
        factory = singleVmFactory { SettingsViewModel(container) }
    )
    val historyViewModel: HistoryViewModel = viewModel(
        factory = singleVmFactory { HistoryViewModel(container) }
    )

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route
    val showBottomBar = currentRoute in NavRoutes.bottomBarRoutes ||
        currentRoute == NavRoutes.History.route

    fun navigateToTab(route: String) {
        if (currentRoute == route) return
        navController.navigate(route) {
            popUpTo(NavRoutes.Home.route) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = RephrazColors.Surface,
        contentColor = RephrazColors.OnSurface,
        bottomBar = {
            if (showBottomBar) {
                RephrazBottomBar(
                    currentRoute = currentRoute,
                    onSelectTab = { tab -> navigateToTab(tab.route) }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            enterTransition = {
                fadeIn(animationSpec = tween(RephrazMotion.SurfaceEnterMs, easing = RephrazMotion.EnterEasing))
            },
            exitTransition = {
                fadeOut(animationSpec = tween(RephrazMotion.SurfaceExitMs, easing = RephrazMotion.ExitEasing))
            },
            popEnterTransition = { EnterTransition.None },
            popExitTransition = { ExitTransition.None }
        ) {
            // ── Tab 1: Home (Dashboard) ──
            composable(NavRoutes.Home.route) {
                HomeScreen(
                    viewModel = dashboardViewModel,
                    onNavigateToKeys = { navigateToTab(NavRoutes.Keys.route) },
                    onNavigateToSettings = { navigateToTab(NavRoutes.Settings.route) },
                    onNavigateToHistory = {
                        historyViewModel.refresh()
                        navController.navigate(NavRoutes.History.route) {
                            launchSingleTop = true
                        }
                    },
                    onNavigateToSetupPermissions = {
                        navController.navigate(NavRoutes.SetupPermissions.route) {
                            launchSingleTop = true
                        }
                    },
                    onNavigateToOnboardingStep2 = {
                        navController.navigate(NavRoutes.OnboardingStep2.route) {
                            launchSingleTop = true
                        }
                    }
                )
            }

            // ── Tab 2: Commands (Commands / Snippets / Playground) ──
            composable(NavRoutes.Commands.route) {
                CommandsScreen(
                    viewModel = commandsViewModel,
                    onNavigateToAddSnippet = { snippetId ->
                        navController.navigate(NavRoutes.AddSnippet.createRoute(snippetId)) {
                            launchSingleTop = true
                        }
                    }
                )
            }

            // ── Tab 3: Keys ──
            composable(NavRoutes.Keys.route) {
                KeysScreen(viewModel = keyManagerViewModel)
            }

            // ── Tab 4: Settings ──
            composable(NavRoutes.Settings.route) {
                SettingsScreen(
                    viewModel = settingsViewModel,
                    onNavigateToSetupPermissions = {
                        navController.navigate(NavRoutes.SetupPermissions.route) {
                            launchSingleTop = true
                        }
                    }
                )
            }

            // ── Contextual: Setup & Permissions (Screen 22) ──
            composable(NavRoutes.SetupPermissions.route) {
                SetupPermissionsScreen(
                    viewModel = dashboardViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToKeys = { navigateToTab(NavRoutes.Keys.route) }
                )
            }

            // ── Contextual: Onboarding (Step 1..3) ──
            composable(NavRoutes.Onboarding.route) {
                val onboardingViewModel: OnboardingViewModel = viewModel(
                    factory = singleVmFactory { OnboardingViewModel(container) }
                )
                OnboardingScreen(
                    viewModel = onboardingViewModel,
                    initialStep = OnboardingViewModel.STEP_SEE_IT_WORK,
                    onFinished = {
                        dashboardViewModel.refreshState()
                        navController.navigate(NavRoutes.Home.route) {
                            popUpTo(navController.graph.id) { inclusive = true }
                            launchSingleTop = true
                        }
                    }
                )
            }

            // ── Contextual: Onboarding Step 2 (Direct from Home Setup Incomplete) ──
            composable(NavRoutes.OnboardingStep2.route) {
                val onboardingViewModel: OnboardingViewModel = viewModel(
                    factory = singleVmFactory { OnboardingViewModel(container) }
                )
                OnboardingScreen(
                    viewModel = onboardingViewModel,
                    initialStep = OnboardingViewModel.STEP_TURN_ON,
                    onFinished = {
                        dashboardViewModel.refreshState()
                        if (!navController.popBackStack()) {
                            navController.navigate(NavRoutes.Home.route) {
                                popUpTo(navController.graph.id) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    }
                )
            }

            // ── Contextual: History ──
            composable(NavRoutes.History.route) {
                HistoryScreen(
                    viewModel = historyViewModel,
                    onNavigateBack = { navController.popBackStack() },
                    onReRunInPlayground = { trigger, originalText ->
                        commandsViewModel.openPlayground(
                            trigger = trigger,
                            inputText = originalText
                        )
                        navController.navigate(NavRoutes.Commands.route) {
                            popUpTo(NavRoutes.Home.route) { saveState = true }
                            launchSingleTop = true
                        }
                    },
                    onTryPlayground = {
                        commandsViewModel.openPlayground()
                        navController.navigate(NavRoutes.Commands.route) {
                            popUpTo(NavRoutes.Home.route) { saveState = true }
                            launchSingleTop = true
                        }
                    }
                )
            }

            // ── Contextual: Add / Edit Snippet ──
            composable(
                route = NavRoutes.AddSnippet.route,
                arguments = listOf(
                    navArgument(NavRoutes.AddSnippet.ARG_SNIPPET_ID) {
                        type = NavType.LongType
                        defaultValue = -1L
                    }
                )
            ) { entry ->
                val rawId = entry.arguments?.getLong(NavRoutes.AddSnippet.ARG_SNIPPET_ID) ?: -1L
                val snippetId = rawId.takeIf { it > 0L }
                AddSnippetScreen(
                    viewModel = commandsViewModel,
                    snippetId = snippetId,
                    onNavigateBack = { navController.popBackStack() }
                )
            }
        }
    }
}

private inline fun <reified VM : ViewModel> singleVmFactory(
    crossinline create: () -> VM
): ViewModelProvider.Factory = object : ViewModelProvider.Factory {
    @Suppress("UNCHECKED_CAST")
    override fun <T : ViewModel> create(modelClass: Class<T>): T = create() as T
}
