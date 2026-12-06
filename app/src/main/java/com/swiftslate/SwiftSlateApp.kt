// app/src/main/java/com/swiftslate/SwiftSlateApp.kt
package com.swiftslate

import android.app.Application
import android.util.Log
import com.swiftslate.data.local.DatabaseSeeder
import com.swiftslate.di.AppContainer
import com.swiftslate.service.TextReplaceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application class that initializes the lightweight manual DI container.
 * Serves as the single source of truth for shared dependencies across
 * the Service, Activities, and ViewModels.
 */
class SwiftSlateApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Ensure database is seeded/repaired once on startup, then refresh the active service if bound.
        appScope.launch {
            try {
                DatabaseSeeder.seedCommandsIfNeeded(this@SwiftSlateApp, container.database.snippetDao())
                TextReplaceService.instance?.refreshCommands()
            } catch (e: Exception) {
                Log.e("SwiftSlateApp", "Failed to seed database on app startup", e)
            }
        }
    }
}
