// app/src/main/java/com/swiftslate/SwiftSlateApp.kt
package com.swiftslate

import android.app.Application
import android.util.Log
import com.swiftslate.data.local.DatabaseSeeder
import com.swiftslate.di.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Application class that initializes the lightweight manual DI container.
 * Serves as the single source of truth for shared dependencies across
 * the Service, Activities, and ViewModels.
 */
class SwiftSlateApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Asynchronously ensure database is seeded with AI commands on first run
        CoroutineScope(Dispatchers.IO).launch {
            try {
                DatabaseSeeder.seedCommandsIfEmpty(this@SwiftSlateApp, container.database.snippetDao())
            } catch (e: Exception) {
                Log.e("SwiftSlateApp", "Failed to seed database on app startup", e)
            }
        }
    }
}
