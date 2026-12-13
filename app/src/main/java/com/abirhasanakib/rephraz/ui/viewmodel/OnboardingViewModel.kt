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
 * ViewModel for the 3-step Calm Dark Onboarding flow.
 *
 * Step 0: Add your API key
 * Step 1: Turn it on (Rule B adaptive 2-row vs 1-row guided setup from [AppContainer.setupManager])
 * Step 2: Try it (Before/After demo -> Get Started)
 */
class OnboardingViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        private const val UI_PREFS_NAME = "rephraz_ui_prefs"
        private const val KEY_ONBOARDING_COMPLETED = "onboarding_completed"
        const val STEP_API_KEY = 0
        const val STEP_ENABLE_SERVICE = 1
        const val STEP_TRY_IT = 2

        fun shouldShowOnboardingOnLaunch(container: AppContainer): Boolean = runCatching {
            val prefs = container.appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
            if (prefs.getBoolean(KEY_ONBOARDING_COMPLETED, false)) return@runCatching false
            val setupDone = container.setupManager.refresh().isSetupComplete
            val hasAnyKey = KeyManager.Provider.entries.any { container.keyManager.hasKeys(it) }
            // Skip auto-onboarding for existing upgrading users who already configured a key or enabled service
            !setupDone && !hasAnyKey
        }.getOrDefault(false)
    }

    private val prefs = runCatching {
        container.appContext.getSharedPreferences(UI_PREFS_NAME, Context.MODE_PRIVATE)
    }.getOrNull()

    private val _currentStep = MutableStateFlow(STEP_API_KEY)
    val currentStep: StateFlow<Int> = _currentStep.asStateFlow()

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
        _currentStep.value = step.coerceIn(STEP_API_KEY, STEP_TRY_IT)
    }

    fun nextStep(): Boolean {
        val current = _currentStep.value
        return if (current < STEP_TRY_IT) {
            _currentStep.value = current + 1
            false
        } else {
            completeOnboarding()
            true
        }
    }

    fun refreshSetup() {
        container.setupManager.refresh()
        container.engineStateRepository.refresh()
        _hasAnyKey.value = checkHasAnyKey()
    }

    fun markRestrictedSettingsOpened() {
        container.setupManager.markRestrictedSettingsOpened()
        container.engineStateRepository.refresh()
    }

    fun markRestrictedSettingsNotOnPhone() {
        container.setupManager.markRestrictedSettingsNotOnPhone()
        container.engineStateRepository.refresh()
    }

    fun completeOnboarding() {
        runCatching { prefs?.edit()?.putBoolean(KEY_ONBOARDING_COMPLETED, true)?.apply() }
    }

    fun skipOnboarding() {
        completeOnboarding()
    }

    private fun checkHasAnyKey(): Boolean =
        KeyManager.Provider.entries.any { container.keyManager.hasKeys(it) }
}
