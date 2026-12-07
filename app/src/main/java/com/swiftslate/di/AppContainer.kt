// app/src/main/java/com/swiftslate/di/AppContainer.kt
package com.swiftslate.di

import android.content.Context
import com.swiftslate.data.local.AppDatabase
import com.swiftslate.data.local.repository.BlacklistRepository
import com.swiftslate.data.local.repository.SnippetRepository
import com.swiftslate.data.network.AiProviderClient
import com.swiftslate.data.secure.KeyManager
import com.swiftslate.engine.EngineStateRepository
import com.swiftslate.engine.ModelPreferences
import com.swiftslate.engine.QuotaTracker
import com.swiftslate.engine.SetupManager
import com.swiftslate.service.ServiceDiagnostics

/**
 * Lightweight manual Dependency Injection container.
 *
 * All singletons are lazy-initialized to avoid blocking Application.onCreate().
 * Guarantees ONE [KeyManager], ONE [QuotaTracker], ONE [ModelPreferences], ONE [SetupManager],
 * and ONE [EngineStateRepository] shared across the AccessibilityService, Activities, and ViewModels (P3/P6).
 */
class AppContainer(val appContext: Context) {

    // ──────────────────────────────────────────────
    // Database
    // ──────────────────────────────────────────────

    val database: AppDatabase by lazy {
        AppDatabase.getInstance(appContext)
    }

    // ──────────────────────────────────────────────
    // Repositories
    // ──────────────────────────────────────────────

    val snippetRepository: SnippetRepository by lazy {
        SnippetRepository(database.snippetDao())
    }

    val blacklistRepository: BlacklistRepository by lazy {
        BlacklistRepository(database.blacklistDao())
    }

    // ──────────────────────────────────────────────
    // Security & Engine Singletons
    // ──────────────────────────────────────────────

    /**
     * Single encrypted key store read by both the UI and the AccessibilityService (P3).
     */
    val keyManager: KeyManager by lazy {
        KeyManager(appContext)
    }

    /**
     * Local persisted per-model daily quota & Pacific-midnight exhaustion tracker (P1).
     */
    val quotaTracker: QuotaTracker by lazy {
        QuotaTracker(appContext)
    }

    /**
     * Persisted speed mode, pinned model selector, fetched model list cache, and Rule A overrides (P2).
     */
    val modelPreferences: ModelPreferences by lazy {
        ModelPreferences(appContext)
    }

    /**
     * Adaptive 2-step guided setup manager enforcing Rule B (P9).
     */
    val setupManager: SetupManager by lazy {
        SetupManager(appContext)
    }

    /**
     * Single reactive state snapshot for the future UI & Home Systems Check (P6).
     */
    val engineStateRepository: EngineStateRepository by lazy {
        EngineStateRepository(
            context = appContext,
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            setupManager = setupManager
        )
    }

    // ──────────────────────────────────────────────
    // Network
    // ──────────────────────────────────────────────

    val aiProviderClient: AiProviderClient by lazy {
        AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            onKeyValidationResult = { provider, isValid ->
                engineStateRepository.recordKeyValidationResult(provider, isValid)
            },
            onDiagnostic = { tag, detail ->
                ServiceDiagnostics.log(tag, detail)
            }
        )
    }
}
