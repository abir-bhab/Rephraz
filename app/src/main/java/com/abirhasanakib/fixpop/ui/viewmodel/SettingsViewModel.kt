// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/SettingsViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.di.AppContainer
import com.abirhasanakib.fixpop.engine.EngineStateSnapshot
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelPreferences
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import com.abirhasanakib.fixpop.service.TextReplaceService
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
 * - Model: Provider, optional OpenAI/Ollama Base URL, Model picker (Auto + full searchable text-model list), Refresh models
 * - Writing: Speed (Fast / Balanced / Quality) — applies to pinned or Auto model; NO Writing Modes
 * - Behaviour: Trigger Symbol (?, !, /, Custom) with automatic command/snippet prefix migration
 * - Privacy: Save History toggle (default ON) + Clear History — NO Excluded Apps
 * - About: FixPop, Version 1.0, credit, Guided Setup, Check for updates, Copy & Reset Diagnostics
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        const val APP_NAME = "FixPop"
        const val VERSION_LABEL = "Version 1.0"
        const val LEGAL_ATTRIBUTION = "Made to make your words pop — by Abir Hasan Akib"
        const val GITHUB_RELEASES_URL = "https://github.com/abir-bhab/TextFix/releases"
    }

    val engineState: StateFlow<EngineStateSnapshot> = container.engineStateRepository.state
    val activeProvider: StateFlow<Provider> = container.keyManager.activeProvider
    val keysState: StateFlow<Map<Provider, List<String>>> = container.keyManager.keysState
    val speedMode: StateFlow<SpeedMode> = container.modelPreferences.speedModeFlow
    val triggerPrefix: StateFlow<String> = container.modelPreferences.triggerPrefixFlow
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
        container.engineStateRepository.clearPinnedFallback()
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
            _toastMessage.value = "Server URL saved"
        }
    }

    fun selectModel(modelId: String?) {
        val provider = container.keyManager.getActiveProvider()
        container.modelPreferences.setPinnedModel(provider, modelId)
        container.engineStateRepository.clearPinnedFallback()
        container.engineStateRepository.refresh()
        _toastMessage.value = if (modelId == null) {
            "Using Auto (${autoModelFor(provider)})"
        } else {
            "Model set to $modelId"
        }
    }

    fun setSpeedMode(mode: SpeedMode) {
        container.modelPreferences.setSpeedMode(mode, clearManualPinForProvider = null)
        container.engineStateRepository.refresh()
        _toastMessage.value = "Speed set to ${mode.displayName}"
    }

    fun useAutoModel() {
        selectModel(null)
    }

    /**
     * Return the real model Auto mode will genuinely use right now for [provider] (Item 9).
     * Never returns the manually pinned model by shortcut, and scopes health ranking to the active key.
     */
    fun autoModelFor(
        provider: Provider,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): String {
        val activeKeyFp = container.keyManager.getActiveKeyFingerprint(provider)
        val unavailable = unavailableModelsFor(provider, unavailableByKey)
        return container.modelPreferences.getAutoModel(
            provider = provider,
            quotaTracker = container.quotaTracker,
            unavailableModels = unavailable,
            keyFingerprint = activeKeyFp
        )
    }

    fun effectiveModelFor(
        provider: Provider,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): String {
        val activeKeyFp = container.keyManager.getActiveKeyFingerprint(provider)
        val unavailable = unavailableModelsFor(provider, unavailableByKey)
        return container.modelPreferences.getEffectiveModel(
            provider = provider,
            quotaTracker = container.quotaTracker,
            unavailableModels = unavailable,
            keyFingerprint = activeKeyFp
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
     * Return clean text-generation models for [provider], hiding models proven 404-unavailable
     * for the current key while keeping daily-quota-exhausted models visible (Item 12).
     */
    fun visibleAvailableModels(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): List<ModelDescriptor> {
        val unavailable = unavailableModelsFor(provider, unavailableByKey)
        return modelsByProvider[provider].orEmpty()
            .filter { desc ->
                ModelCatalog.isTextGenerationModel(desc.id, provider) &&
                    ModelCatalog.normalizeModelId(desc.id) !in unavailable
            }
            .distinctBy { it.id }
    }

    fun filteredAvailableModels(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        query: String = _modelSearchQuery.value,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): List<ModelDescriptor> {
        val visible = visibleAvailableModels(provider, modelsByProvider, unavailableByKey)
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
            "Use 1–2 symbol characters (no letters, numbers, or spaces)"
        }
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
            TextReplaceService.instance?.refreshCommands()
            container.engineStateRepository.refresh()
            _toastMessage.value = "Trigger symbol set to $valid"
        }
        return true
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

    // ── Diagnostics (Item 5) ──

    fun resetDiagnostics() {
        ServiceDiagnostics.clear()
        _toastMessage.value = "Diagnostics reset"
    }

    fun exportDiagnosticsReport(): String = ServiceDiagnostics.exportReport()
}
