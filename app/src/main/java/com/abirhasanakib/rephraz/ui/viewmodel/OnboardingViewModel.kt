// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/OnboardingViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.engine.SetupState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the 3-step Calm Dark Onboarding flow (Screens 23-26).
 *
 * - Step 0 (Screen 23): See It Work (WhatsApp before/after demo)
 * - Step 1 (Screens 24-25): Turn on Rephraz (Allow restricted settings + Turn on, with Escape mode)
 * - Step 2 (Screen 26): You're ready
 */
class OnboardingViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        const val UI_PREFS_NAME = "rephraz_ui_prefs"
        const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        const val KEY_SETUP_EVER_COMPLETED = "setup_ever_completed"
        const val KEY_SKIPPED_ONBOARDING_INCOMPLETE = "skipped_onboarding_incomplete"

        const val STEP_SEE_IT_WORK = 0
        const val STEP_TURN_ON = 1
        const val STEP_READY = 2

        // Compatibility aliases
        const val STEP_API_KEY = STEP_SEE_IT_WORK
        const val STEP_ENABLE_SERVICE = STEP_TURN_ON
        const val STEP_TRY_IT = STEP_READY

        fun shouldShowOnboardingOnLaunch(container: AppContainer): Boolean = runCatching {
            val prefs = container.appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)) return@runCatching false
            val setupDone = container.setupManager.refresh().isSetupComplete
            val hasAnyKey = KeyManager.Provider.entries.any { container.keyManager.hasKeys(it) }
            !setupDone && !hasAnyKey
        }.getOrDefault(false)

        fun markSetupEverCompleted(context: Context) {
            runCatching {
                context.applicationContext
                    .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putBoolean(KEY_SETUP_EVER_COMPLETED, true)
                    .putBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
                    .apply()
            }
        }

        fun isSetupEverCompleted(context: Context): Boolean = runCatching {
            context.applicationContext
                .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SETUP_EVER_COMPLETED, false)
        }.getOrDefault(false)

        fun isSkippedOnboardingIncomplete(context: Context): Boolean = runCatching {
            context.applicationContext
                .getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
        }.getOrDefault(false)
    }

    private val prefs = runCatching {
        container.appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    private val _currentStep = MutableStateFlow(STEP_SEE_IT_WORK)
    val currentStep: StateFlow<Int> = _currentStep.asStateFlow()

    private val _isEscapeMode = MutableStateFlow(false)
    val isEscapeMode: StateFlow<Boolean> = _isEscapeMode.asStateFlow()

    val setupState: StateFlow<SetupState> = container.setupManager.state
    val triggerPrefix: StateFlow<String> = container.modelPreferences.triggerPrefixFlow

    private val _hasAnyKey = MutableStateFlow(checkHasAnyKey())
    val hasAnyKey: StateFlow<Boolean> = _hasAnyKey.asStateFlow()

    init {
        refreshSetup()
        viewModelScope.launch {
            container.keyManager.keysState.collect { map ->
                _hasAnyKey.value = map.values.any { it.isNotEmpty() }
            }
        }
    }

    fun setStep(step: Int) {
        _currentStep.value = step.coerceIn(STEP_SEE_IT_WORK, STEP_READY)
        if (_currentStep.value != STEP_TURN_ON) {
            _isEscapeMode.value = false
        }
    }

    fun nextStep(): Boolean {
        val current = _currentStep.value
        return if (current < STEP_READY) {
            _isEscapeMode.value = false
            _currentStep.value = current + 1
            false
        } else {
            completeOnboarding()
            true
        }
    }

    fun enterEscapeMode() {
        container.setupManager.markRestrictedSettingsNotOnPhone()
        container.engineStateRepository.refresh()
        _isEscapeMode.value = true
    }

    fun exitEscapeMode() {
        _isEscapeMode.value = false
    }

    fun refreshSetup() {
        val state = container.setupManager.refresh()
        container.engineStateRepository.refresh()
        _hasAnyKey.value = checkHasAnyKey()
        if (state.isSetupComplete) {
            markSetupEverCompleted(container.appContext)
            if (_currentStep.value == STEP_TURN_ON && _isEscapeMode.value) {
                _isEscapeMode.value = false
                _currentStep.value = STEP_READY
            }
        }
    }

    fun markRestrictedSettingsOpened() {
        container.setupManager.markRestrictedSettingsOpened()
        container.engineStateRepository.refresh()
    }

    fun markRestrictedSettingsNotOnPhone() {
        enterEscapeMode()
    }

    fun completeOnboarding() {
        val allSetupDone = container.setupManager.refresh().isSetupComplete
        runCatching {
            prefs?.edit()?.apply {
                putBoolean(KEY_ONBOARDING_COMPLETED, true)
                if (allSetupDone) {
                    putBoolean(KEY_SETUP_EVER_COMPLETED, true)
                    putBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
                } else {
                    putBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, true)
                }
            }?.apply()
        }
    }

    fun skipOnboarding() {
        val allSetupDone = container.setupManager.refresh().isSetupComplete
        runCatching {
            prefs?.edit()?.apply {
                putBoolean(KEY_ONBOARDING_COMPLETED, true)
                if (allSetupDone) {
                    putBoolean(KEY_SETUP_EVER_COMPLETED, true)
                    putBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, false)
                } else {
                    putBoolean(KEY_SKIPPED_ONBOARDING_INCOMPLETE, true)
                }
            }?.apply()
        }
    }

    private fun checkHasAnyKey(): Boolean =
        KeyManager.Provider.entries.any { container.keyManager.hasKeys(it) }
}
