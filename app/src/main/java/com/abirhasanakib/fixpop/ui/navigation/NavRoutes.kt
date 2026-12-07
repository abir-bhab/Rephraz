// app/src/main/java/com/abirhasanakib/fixpop/ui/navigation/NavRoutes.kt
package com.abirhasanakib.fixpop.ui.navigation

/**
 * Sealed class defining all navigation routes in the app.
 * Each route has a unique [route] string used by the NavHost.
 */
sealed class NavRoutes(val route: String) {
    data object Dashboard : NavRoutes("dashboard")
    data object SnippetManager : NavRoutes("snippet_manager")
    data object KeyManager : NavRoutes("key_manager")
    data object Blacklist : NavRoutes("blacklist")
}
