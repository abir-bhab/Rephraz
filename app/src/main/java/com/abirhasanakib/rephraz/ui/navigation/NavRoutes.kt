// app/src/main/java/com/abirhasanakib/rephraz/ui/navigation/NavRoutes.kt
package com.abirhasanakib.rephraz.ui.navigation

/**
 * Navigation destinations for Rephraz.
 *
 * Primary 4 bottom-nav tabs: Home, Commands, Keys, Settings.
 * Full-screen contextual routes (bottom bar hidden): Onboarding, OnboardingStep2, History, AddSnippet.
 */
sealed class NavRoutes(val route: String) {
    data object Home : NavRoutes("home")
    data object Commands : NavRoutes("commands")
    data object Keys : NavRoutes("keys")
    data object Settings : NavRoutes("settings")

    data object Onboarding : NavRoutes("onboarding")
    data object OnboardingStep2 : NavRoutes("onboarding_step2")
    data object History : NavRoutes("history")
    data object SetupPermissions : NavRoutes("setup_permissions")

    data object AddSnippet : NavRoutes("add_snippet?snippetId={snippetId}") {
        const val ARG_SNIPPET_ID = "snippetId"

        fun createRoute(snippetId: Long? = null): String {
            return if (snippetId != null && snippetId > 0L) {
                "add_snippet?snippetId=$snippetId"
            } else {
                "add_snippet?snippetId=-1"
            }
        }
    }

    companion object {
        val bottomBarRoutes: Set<String> by lazy {
            setOf(
                Home.route,
                Commands.route,
                Keys.route,
                Settings.route
            )
        }
    }
}
