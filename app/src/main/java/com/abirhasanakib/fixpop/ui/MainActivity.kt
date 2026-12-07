// app/src/main/java/com/abirhasanakib/fixpop/ui/MainActivity.kt
package com.abirhasanakib.fixpop.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.ui.navigation.AppNavGraph
import com.abirhasanakib.fixpop.ui.theme.FixPopTheme

/**
 * Main entry point Activity hosting the Compose UI.
 *
 * This is a single-Activity architecture — all screens are Compose
 * destinations managed by the Navigation component. The Activity itself
 * is a thin shell that:
 * 1. Enables edge-to-edge display
 * 2. Applies the FixPop dark theme
 * 3. Hosts the NavGraph
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge()

        setContent {
            FixPopTheme {
                val navController = rememberNavController()
                AppNavGraph(
                    navController = navController,
                    application = application as FixPopApp
                )
            }
        }
    }
}
