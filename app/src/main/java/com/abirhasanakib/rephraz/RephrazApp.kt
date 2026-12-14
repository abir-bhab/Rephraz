// app/src/main/java/com/abirhasanakib/rephraz/RephrazApp.kt
package com.abirhasanakib.rephraz

import android.app.Application
import android.util.Log
import com.abirhasanakib.rephraz.data.local.DatabaseSeeder
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.service.TextReplaceService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Application class that initializes the lightweight manual DI container.
 * Serves as the single source of truth for shared dependencies across
 * the Service, Activities, and ViewModels.
 */
class RephrazApp : Application() {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)

        // Ensure database is seeded/repaired once on startup, then refresh the active service if bound.
        appScope.launch {
            try {
                DatabaseSeeder.seedCommandsIfNeeded(
                    context = this@RephrazApp,
                    snippetDao = container.database.snippetDao(),
                    onTriggerRenamesApplied = { renames ->
                        container.engineStateRepository.rekeyCommandTriggers(renames)
                        container.modelPreferences.rekeyCommandOverrides(renames)
                    }
                )
                TextReplaceService.instance?.refreshCommands()
            } catch (e: Exception) {
                Log.e("RephrazApp", "Failed to seed database on app startup", e)
            }
        }
    }
}
