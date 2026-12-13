// app/src/main/java/com/abirhasanakib/rephraz/ui/MainActivity.kt
package com.abirhasanakib.rephraz.ui

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.navigation.compose.rememberNavController
import com.abirhasanakib.rephraz.RephrazApp
import com.abirhasanakib.rephraz.ui.navigation.AppNavGraph
import com.abirhasanakib.rephraz.ui.theme.RephrazTheme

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
            RephrazTheme {
                val navController = rememberNavController()
                AppNavGraph(
                    navController = navController,
                    application = application as RephrazApp
                )
            }
        }
    }
}
