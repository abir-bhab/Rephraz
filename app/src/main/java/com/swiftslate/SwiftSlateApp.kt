// app/src/main/java/com/swiftslate/SwiftSlateApp.kt
package com.swiftslate

import android.app.Application
import com.swiftslate.di.AppContainer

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
    }
}
