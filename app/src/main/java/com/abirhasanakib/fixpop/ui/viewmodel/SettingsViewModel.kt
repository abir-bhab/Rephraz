// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/SettingsViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.di.AppContainer
import com.abirhasanakib.fixpop.engine.EngineStateSnapshot
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.SpeedMode
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the Settings screen (strictly D4-compliant: real engine-backed controls only).
 *
 * Sections:
 * - Model: Provider, optional OpenAI/Ollama Base URL, Model picker (Auto + full searchable list), Refresh models
 * - Writing: Speed (Fast / Balanced / Quality) — NO Writing Modes
 * - Privacy: Clear History — NO Save History fake toggle, NO Excluded Apps
 * - About: FixPop, Version 1.0, SwiftSlate MIT attribution, Guided Setup, Copy Diagnostics
 */
class SettingsViewModel(private val container: AppContainer) : ViewModel() {

    companion object {
        const val APP_NAME = "FixPop"
        const val VERSION_LABEL = "Version 1.0"
        const val LEGAL_ATTRIBUTION = "Includes code from SwiftSlate by Musheer Alam (MIT License)"
    }

    val engineState: StateFlow<EngineStateSnapshot> = container.engineStateRepository.state
    val activeProvider: StateFlow<Provider> = container.keyManager.activeProvider
    val speedMode: StateFlow<SpeedMode> = container.modelPreferences.speedModeFlow
    val pinnedModels: StateFlow<Map<Provider, String?>> = container.modelPreferences.pinnedModelsFlow
    val availableModels: StateFlow<Map<Provider, List<ModelDescriptor>>> = container.modelPreferences.availableModelsFlow
    val quotaState: StateFlow<Map<String, ModelQuotaInfo>> = container.quotaTracker.quotaState
    val unavailableState: StateFlow<Map<String, Set<String>>> = container.quotaTracker.unavailableState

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
            _toastMessage.value = "Server URL saved"
        }
    }

    fun selectModel(modelId: String?) {
        val provider = container.keyManager.getActiveProvider()
        container.modelPreferences.setPinnedModel(provider, modelId)
        container.engineStateRepository.refresh()
        _toastMessage.value = if (modelId == null) {
            "Using Auto (${container.modelPreferences.getEffectiveModel(provider)})"
        } else {
            "Model set to $modelId"
        }
    }

    fun setSpeedMode(mode: SpeedMode) {
        val provider = container.keyManager.getActiveProvider()
        // Changing Speed Mode while in Auto keeps Auto; if pinned, user still sees pin banner or can switch to Auto
        container.modelPreferences.setSpeedMode(mode, clearManualPinForProvider = null)
        container.engineStateRepository.refresh()
        _toastMessage.value = "Speed set to ${mode.displayName}"
        // Refresh effective model snapshot for active provider
        container.modelPreferences.getEffectiveModel(provider)
    }

    fun useAutoModel() {
        selectModel(null)
    }

    fun effectiveModelFor(provider: Provider): String =
        container.modelPreferences.getEffectiveModel(provider)

    fun updateModelSearchQuery(query: String) {
        _modelSearchQuery.value = query
    }

    fun clearModelSearchQuery() {
        _modelSearchQuery.value = ""
    }

    fun filteredAvailableModels(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        query: String = _modelSearchQuery.value
    ): List<ModelDescriptor> {
        val all = modelsByProvider[provider].orEmpty()
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return all
        return all.filter { desc ->
            desc.id.contains(trimmed, ignoreCase = true) ||
                desc.displayName.contains(trimmed, ignoreCase = true)
        }
    }

    fun isModelUnavailable(
        provider: Provider,
        modelId: String,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Boolean {
        val fp = container.keyManager.getActiveKeyFingerprint(provider) ?: return false
        val normalized = ModelCatalog.normalizeModelId(modelId)
        return normalized in unavailableByKey[fp].orEmpty()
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

    fun clearHistory() {
        container.engineStateRepository.clearHistory()
        _toastMessage.value = "History cleared"
    }

    fun exportDiagnosticsReport(): String = ServiceDiagnostics.exportReport()
}
