// app/src/main/java/com/swiftslate/ui/MainActivity.kt
package com.swiftslate.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import com.swiftslate.SwiftSlateApp
import com.swiftslate.ui.navigation.AppNavGraph
import com.swiftslate.ui.theme.TextFixTheme

/**
 * Main entry point Activity hosting the Compose UI.
 *
 * This is a single-Activity architecture — all screens are Compose
 * destinations managed by the Navigation component. The Activity itself
 * is a thin shell that:
 * 1. Enables edge-to-edge display
 * 2. Applies the TextFix dark theme
 * 3. Hosts the NavGraph
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        setContent {
            TextFixTheme {
                val navController = rememberNavController()
                AppNavGraph(
                    navController = navController,
                    application = application as SwiftSlateApp
                )
            }
        }
    }
}
