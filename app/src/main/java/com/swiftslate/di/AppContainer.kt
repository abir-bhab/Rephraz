// app/src/main/java/com/swiftslate/di/AppContainer.kt
package com.swiftslate.di

import android.content.Context
import com.swiftslate.data.local.AppDatabase
import com.swiftslate.data.local.repository.BlacklistRepository
import com.swiftslate.data.local.repository.SnippetRepository
import com.swiftslate.data.network.AiProviderClient
import com.swiftslate.data.secure.KeyManager

/**
 * Lightweight manual Dependency Injection container.
 *
 * All singletons are lazy-initialized to avoid blocking Application.onCreate().
 * The [appContext] is the Application context — safe for the entire process lifetime.
 */
class AppContainer(val appContext: Context) {

    // ──────────────────────────────────────────────
    // Database
    // ──────────────────────────────────────────────

    /**
     * Singleton Room database instance.
     * Lazy so the DB file isn't created until first actual access.
     */
    val database: AppDatabase by lazy {
        AppDatabase.getInstance(appContext)
    }

    // ──────────────────────────────────────────────
    // Repositories
    // ──────────────────────────────────────────────

    /**
     * Snippet repository — manages trigger-to-text mappings.
     */
    val snippetRepository: SnippetRepository by lazy {
        SnippetRepository(database.snippetDao())
    }

    /**
     * Blacklist repository — manages disabled-app package names.
     */
    val blacklistRepository: BlacklistRepository by lazy {
        BlacklistRepository(database.blacklistDao())
    }

    // ──────────────────────────────────────────────
    // Security
    // ──────────────────────────────────────────────

    /**
     * Encrypted key storage for LLM API keys.
     * Lazy to defer Android Keystore initialization until needed.
     */
    val keyManager: KeyManager by lazy {
        KeyManager(appContext)
    }

    // ──────────────────────────────────────────────
    // Network
    // ──────────────────────────────────────────────

    /**
     * LLM API client with multi-key round-robin failover.
     * Depends on [keyManager] for API key retrieval and rotation.
     */
    val aiProviderClient: AiProviderClient by lazy {
        AiProviderClient(
            keyManager = keyManager,
            onDiagnostic = { tag, detail ->
                com.swiftslate.service.ServiceDiagnostics.log(tag, detail)
            }
        )
    }
}
