// app/src/main/java/com/abirhasanakib/fixpop/ui/MainActivity.kt
package com.abirhasanakib.fixpop.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import com.abirhasanakib.fixpop.FixPopApp
import com.abirhasanakib.fixpop.ui.navigation.AppNavGraph
import com.abirhasanakib.fixpop.ui.theme.FixPopTheme

/**
 * Main entry point Activity hosting the Compose Calm Dark UI.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT)
        )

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
