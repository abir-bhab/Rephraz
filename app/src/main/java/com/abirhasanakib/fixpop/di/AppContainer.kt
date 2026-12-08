// app/src/main/java/com/abirhasanakib/fixpop/di/AppContainer.kt
package com.abirhasanakib.fixpop.di

import android.content.Context
import com.abirhasanakib.fixpop.data.local.AppDatabase
import com.abirhasanakib.fixpop.data.local.repository.BlacklistRepository
import com.abirhasanakib.fixpop.data.local.repository.SnippetRepository
import com.abirhasanakib.fixpop.data.network.AiProviderClient
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.engine.EngineStateRepository
import com.abirhasanakib.fixpop.engine.ModelPreferences
import com.abirhasanakib.fixpop.engine.QuotaTracker
import com.abirhasanakib.fixpop.engine.SetupManager
import com.abirhasanakib.fixpop.service.ServiceDiagnostics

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
            },
            onPinnedFallback = { fromModel, toModel ->
                engineStateRepository.recordPinnedFallback(fromModel, toModel)
            },
            onPinnedRecovered = {
                engineStateRepository.clearPinnedFallback()
            }
        )
    }
}
