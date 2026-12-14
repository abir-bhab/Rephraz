// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/SettingsViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.di.AppContainer
import com.abirhasanakib.rephraz.engine.EngineStateSnapshot
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelDescriptor
import com.abirhasanakib.rephraz.engine.ModelPickerOrderer
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.SpeedMode
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TextReplaceService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * ViewModel for the Settings screen (engine-backed controls only).
 *
 * Sections:
 * - Model: Provider, optional OpenAI/Ollama Base URL, Model picker (name-only rows ordered best-first), Refresh models
 * - Writing: Speed (Fast / Balanced / Quality), Trigger Symbol (?, !, /, Custom), Show fixing indicator toggle
 * - Privacy: Save History toggle (default ON) + Clear History — NO Excluded Apps
 * - About: Rephraz, Version 1.0, credit, Guided Setup, Check for updates, Copy & Reset Diagnostics
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        const val APP_NAME = "Rephraz"
        const val VERSION_LABEL = "Rephraz 1.0"
        const val LEGAL_ATTRIBUTION = "Made to rephrase your words • by Abir Hasan Akib"
        const val GITHUB_RELEASES_URL = "https://github.com/abir-bhab/TextFix/releases"
    }

    val engineState: StateFlow<EngineStateSnapshot> = container.engineStateRepository.state
    val activeProvider: StateFlow<Provider> = container.keyManager.activeProvider
    val keysState: StateFlow<Map<Provider, List<String>>> = container.keyManager.keysState
    val speedMode: StateFlow<SpeedMode> = container.modelPreferences.speedModeFlow
    val triggerPrefix: StateFlow<String> = container.modelPreferences.triggerPrefixFlow
    val showFixingIndicator: StateFlow<Boolean> = container.modelPreferences.showFixingIndicatorFlow
    val pinnedModels: StateFlow<Map<Provider, String?>> = container.modelPreferences.pinnedModelsFlow
    val availableModels: StateFlow<Map<Provider, List<ModelDescriptor>>> = container.modelPreferences.availableModelsFlow
    val quotaState: StateFlow<Map<String, ModelQuotaInfo>> = container.quotaTracker.quotaState
    val unavailableState: StateFlow<Map<String, Set<String>>> = container.quotaTracker.unavailableState

    val saveHistoryEnabled: StateFlow<Boolean> = engineState
        .map { it.saveHistoryEnabled }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = container.engineStateRepository.isSaveHistoryEnabled()
        )

    private val _openAiBaseUrl = MutableStateFlow(container.keyManager.getOpenAiBaseUrl())
    val openAiBaseUrl: StateFlow<String> = _openAiBaseUrl.asStateFlow()

    private val _modelSearchQuery = MutableStateFlow("")
    val modelSearchQuery: StateFlow<String> = _modelSearchQuery.asStateFlow()

    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
    }

    fun setActiveProvider(provider: Provider) {
        if (container.keyManager.getActiveProvider() != provider) {
            _modelSearchQuery.value = ""
        }
        container.keyManager.setActiveProvider(provider)
        container.engineStateRepository.refresh()
        _toastMessage.value = "${provider.displayName} selected"
    }

    fun updateOpenAiBaseUrl(url: String) {
        _openAiBaseUrl.value = url
    }

    fun saveOpenAiBaseUrl() {
        val url = _openAiBaseUrl.value.trim()
        if (url.isNotEmpty()) {
            container.keyManager.setOpenAiBaseUrl(url)
            container.engineStateRepository.refresh()
            _toastMessage.value = "Server URL saved"
        }
    }

    fun selectModel(modelId: String) {
        val provider = container.keyManager.getActiveProvider()
        container.modelPreferences.setSelectedModel(provider, modelId)
        container.engineStateRepository.refresh()
        _toastMessage.value = "Model set to $modelId"
    }

    fun setSpeedMode(mode: SpeedMode) {
        container.modelPreferences.setSpeedMode(mode)
        container.engineStateRepository.refresh()
        _toastMessage.value = "Speed set to ${mode.displayName}"
    }

    fun effectiveModelFor(provider: Provider): String {
        return container.modelPreferences.getSelectedModel(
            provider = provider,
            openAiBaseUrl = container.keyManager.getOpenAiBaseUrl()
        )
    }

    fun updateModelSearchQuery(query: String) {
        _modelSearchQuery.value = query
    }

    fun clearModelSearchQuery() {
        _modelSearchQuery.value = ""
    }

    fun unavailableModelsFor(
        provider: Provider,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Set<String> {
        val fp = container.keyManager.getActiveKeyFingerprint(provider) ?: return emptySet()
        return unavailableByKey[fp] ?: container.quotaTracker.getUnavailableModelsForKey(fp)
    }

    /**
     * Return all text-generation models for [provider] ordered best-first for the active key (Item 14):
     * 1. Currently selected model first
     * 2. Healthy provider starter default second (omitted for custom OpenAI-compatible endpoints)
     * 3. Proven-working models for this key
     * 4. Untested / neutral models
     * 5. Dead (404/retired) or today's quota-exhausted models at the bottom
     *
     * Nothing is hidden or removed; within each tier original provider order is preserved.
     */
    fun visibleAvailableModels(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value,
        quotas: Map<String, ModelQuotaInfo> = quotaState.value
    ): List<ModelDescriptor> {
        val openAiUrl = container.keyManager.getOpenAiBaseUrl()
        val source = if (provider == Provider.OPENAI && modelsByProvider[provider].isNullOrEmpty()) {
            container.modelPreferences.getAvailableModels(provider, openAiUrl)
        } else {
            modelsByProvider[provider].orEmpty()
        }
        val textModels = source
            .filter { desc ->
                ModelCatalog.isTextGenerationModel(desc.id, provider, desc.displayName)
            }
            .distinctBy { it.id }

        val activeFp = container.keyManager.getActiveKeyFingerprint(provider)
        val unavailable = unavailableModelsFor(provider, unavailableByKey)
        val healthByModel = container.quotaTracker.getModelHealthSnapshot(activeFp)

        return ModelPickerOrderer.orderModels(
            models = textModels,
            selectedModelId = effectiveModelFor(provider),
            starterDefaultId = ModelCatalog.starterDefaultFor(provider, openAiUrl),
            quotaByModel = quotas,
            unavailableModelsForKey = unavailable,
            healthByModel = healthByModel
        )
    }

    fun filteredAvailableModels(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        query: String = _modelSearchQuery.value,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value,
        quotas: Map<String, ModelQuotaInfo> = quotaState.value
    ): List<ModelDescriptor> {
        val visible = visibleAvailableModels(provider, modelsByProvider, unavailableByKey, quotas)
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return visible
        return visible.filter { desc ->
            desc.id.contains(trimmed, ignoreCase = true) ||
                desc.displayName.contains(trimmed, ignoreCase = true)
        }
    }

    fun isModelUnavailable(
        provider: Provider,
        modelId: String,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Boolean {
        val normalized = ModelCatalog.normalizeModelId(modelId)
        return normalized in unavailableModelsFor(provider, unavailableByKey)
    }

    fun refreshModels() {
        val provider = container.keyManager.getActiveProvider()
        if (!container.keyManager.hasKeys(provider)) {
            _toastMessage.value = "Add a ${provider.displayName} key first to load models"
            return
        }
        if (_isRefreshingModels.value) return
        _isRefreshingModels.value = true
        viewModelScope.launch {
            try {
                val models = container.aiProviderClient.fetchAvailableModels(provider)
                container.engineStateRepository.refresh()
                _toastMessage.value = "Loaded ${models.size} models"
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    // ── Trigger Symbol Preference (Item 10) ──

    fun validateTriggerPrefix(raw: String): String? {
        return if (ModelPreferences.sanitizeTriggerPrefix(raw) != null) {
            null
        } else {
            "Use 1 or 2 symbol characters (no letters, numbers, or spaces)"
        }
    }

    /**
     * Returns `(usedToday, isLimitReached)` for [modelId] from the live [QuotaTracker] map.
     * Used by the Choose Model picker (13 Dec 2026 update).
     */
    fun modelUsageFor(
        modelId: String,
        quotas: Map<String, ModelQuotaInfo> = quotaState.value
    ): Pair<Int, Boolean> {
        val normalized = ModelCatalog.normalizeModelId(modelId)
        val info = quotas[normalized] ?: quotas[modelId]
        val used = if (info != null) maxOf(info.successCount, info.todayCount) else 0
        val limitReached = info != null && (
            info.isExhausted ||
                (info.dailyLimit != null && info.dailyLimit > 0 && used >= info.dailyLimit)
            )
        return used to limitReached
    }

    fun setTriggerPrefix(newPrefix: String): Boolean {
        val valid = ModelPreferences.sanitizeTriggerPrefix(newPrefix) ?: return false
        val oldPrefix = container.modelPreferences.getTriggerPrefix()
        if (valid == oldPrefix) {
            return true
        }
        container.modelPreferences.setTriggerPrefix(valid)
        viewModelScope.launch {
            runCatching {
                withContext(Dispatchers.IO) {
                    container.snippetRepository.migrateTriggerPrefix(oldPrefix, valid)
                }
            }
            container.engineStateRepository.migrateTriggerPrefix(oldPrefix, valid)
            TextReplaceService.instance?.refreshCommands()
            container.engineStateRepository.refresh()
            _toastMessage.value = "Trigger symbol set to $valid"
        }
        return true
    }

    // ── Fixing Indicator Toggle (Item 1) ──

    fun setShowFixingIndicator(enabled: Boolean) {
        container.modelPreferences.setShowFixingIndicatorEnabled(enabled)
        _toastMessage.value = if (enabled) {
            "Fixing indicator turned on"
        } else {
            "Fixing indicator turned off"
        }
    }

    // ── Privacy (Item 18) ──

    fun setSaveHistoryEnabled(enabled: Boolean) {
        container.engineStateRepository.setSaveHistoryEnabled(enabled)
        _toastMessage.value = if (enabled) {
            "Save History turned on"
        } else {
            "Save History paused"
        }
    }

    fun clearHistory() {
        container.engineStateRepository.clearHistory()
        _toastMessage.value = "History cleared"
    }

    fun clearHistoryAndUsage() {
        container.engineStateRepository.clearHistoryAndUsage()
        _toastMessage.value = "History and usage cleared"
    }

    // ── Diagnostics (Item 5) ──

    fun resetDiagnostics() {
        ServiceDiagnostics.clear()
        _toastMessage.value = "Diagnostics reset"
    }

    fun exportDiagnosticsReport(): String = ServiceDiagnostics.exportReport()
}
