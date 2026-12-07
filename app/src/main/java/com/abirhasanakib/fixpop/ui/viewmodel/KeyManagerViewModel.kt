// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/KeyManagerViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.network.AiProviderClient
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.ModelCatalog
import com.abirhasanakib.fixpop.engine.ModelDescriptor
import com.abirhasanakib.fixpop.engine.ModelPreferences
import com.abirhasanakib.fixpop.engine.ModelQuotaInfo
import com.abirhasanakib.fixpop.engine.QuotaTracker
import com.abirhasanakib.fixpop.engine.SpeedMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * ViewModel for the API Keys & Models screen.
 *
 * Manages API key CRUD, active provider selection, Speed Mode (Fast/Balanced/Quality),
 * model selection/pinning, live Google/provider model list fetching, model search filtering,
 * per-key unavailability state, and today's quota counts.
 */
class KeyManagerViewModel(
    private val keyManager: KeyManager,
    private val modelPreferences: ModelPreferences,
    private val quotaTracker: QuotaTracker,
    private val aiProviderClient: AiProviderClient
) : ViewModel() {

    data class KeyFormState(
        val newKeyText: String = "",
        val selectedProvider: Provider = Provider.GEMINI,
        val customBaseUrl: String = "",
        val error: String? = null
    )

    // ── Reactive State from Engine Singletons ──

    val keysState: StateFlow<Map<Provider, List<String>>> = keyManager.keysState
    val activeProvider: StateFlow<Provider> = keyManager.activeProvider
    val speedMode: StateFlow<SpeedMode> = modelPreferences.speedModeFlow
    val pinnedModels: StateFlow<Map<Provider, String?>> = modelPreferences.pinnedModelsFlow
    val availableModels: StateFlow<Map<Provider, List<ModelDescriptor>>> = modelPreferences.availableModelsFlow
    val quotaState: StateFlow<Map<String, ModelQuotaInfo>> = quotaTracker.quotaState
    val unavailableState: StateFlow<Map<String, Set<String>>> = quotaTracker.unavailableState

    private val _modelSearchQuery = MutableStateFlow("")
    val modelSearchQuery: StateFlow<String> = _modelSearchQuery.asStateFlow()

    private val _isFetchingModels = MutableStateFlow(false)
    val isFetchingModels: StateFlow<Boolean> = _isFetchingModels.asStateFlow()

    // ── Form State ──

    private val _formState = MutableStateFlow(
        KeyFormState(
            selectedProvider = keyManager.getActiveProvider(),
            customBaseUrl = keyManager.getOpenAiBaseUrl()
        )
    )
    val formState: StateFlow<KeyFormState> = _formState.asStateFlow()

    // ── Toast ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
    }

    // ── Model Search Filter ──

    fun updateModelSearchQuery(query: String) {
        _modelSearchQuery.value = query
    }

    fun clearModelSearchQuery() {
        _modelSearchQuery.value = ""
    }

    /**
     * Filter [models] case-insensitively by model `id` or `displayName`.
     * Returns ALL matching models with no truncation cap.
     */
    fun filterModels(
        models: List<ModelDescriptor>,
        query: String = _modelSearchQuery.value
    ): List<ModelDescriptor> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return models
        return models.filter { desc ->
            desc.id.contains(trimmed, ignoreCase = true) ||
                desc.displayName.contains(trimmed, ignoreCase = true)
        }
    }

    /**
     * Return all available models for [provider] matching [query] (case-insensitive on id/displayName).
     */
    fun filteredModelsFor(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        query: String = _modelSearchQuery.value
    ): List<ModelDescriptor> = filterModels(modelsByProvider[provider].orEmpty(), query)

    /**
     * Return the set of normalized model IDs marked unavailable for [provider]'s active key.
     */
    fun unavailableModelsFor(
        provider: Provider,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Set<String> {
        val fingerprint = keyManager.getActiveKeyFingerprint(provider) ?: return emptySet()
        return unavailableByKey[fingerprint].orEmpty()
    }

    /**
     * Returns true iff [modelId] is marked unavailable for [provider]'s active key.
     */
    fun isModelUnavailable(
        provider: Provider,
        modelId: String,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Boolean {
        val normalized = ModelCatalog.normalizeModelId(modelId)
        return normalized in unavailableModelsFor(provider, unavailableByKey)
    }

    // ── Form Actions ──

    fun updateNewKeyText(text: String) {
        _formState.value = _formState.value.copy(newKeyText = text, error = null)
    }

    fun updateSelectedProvider(provider: Provider) {
        _formState.value = _formState.value.copy(selectedProvider = provider, error = null)
    }

    fun updateCustomBaseUrl(url: String) {
        _formState.value = _formState.value.copy(customBaseUrl = url)
    }

    // ── Key Operations ──

    fun addKey() {
        val current = _formState.value
        val key = current.newKeyText.trim()

        if (key.isEmpty()) {
            _formState.value = current.copy(error = "API key cannot be empty")
            return
        }

        if (key.length < 8) {
            _formState.value = current.copy(error = "API key seems too short")
            return
        }

        keyManager.addKey(current.selectedProvider, key)
        _formState.value = current.copy(newKeyText = "", error = null)
        _toastMessage.value = "Key added to ${current.selectedProvider.displayName}"
    }

    fun removeKey(provider: Provider, apiKey: String) {
        keyManager.removeKey(provider, apiKey)
        _toastMessage.value = "Key removed from ${provider.displayName}"
    }

    fun setActiveProvider(provider: Provider) {
        if (keyManager.getActiveProvider() != provider) {
            _modelSearchQuery.value = ""
        }
        keyManager.setActiveProvider(provider)
        _toastMessage.value = "${provider.displayName} set as active"
    }

    fun saveCustomBaseUrl() {
        val url = _formState.value.customBaseUrl.trim()
        if (url.isNotEmpty()) {
            keyManager.setOpenAiBaseUrl(url)
            _toastMessage.value = "Base URL saved"
        }
    }

    // ── Model & Speed Mode Operations (P2) ──

    fun setSpeedMode(mode: SpeedMode) {
        modelPreferences.setSpeedMode(mode)
        _toastMessage.value = "Speed mode: ${mode.displayName}"
    }

    fun selectModel(provider: Provider, modelId: String?) {
        modelPreferences.setPinnedModel(provider, modelId)
        _toastMessage.value = if (modelId == null) {
            "Model set to Auto (${modelPreferences.getEffectiveModel(provider)})"
        } else {
            "Pinned model: $modelId"
        }
    }

    fun effectiveModelFor(provider: Provider): String =
        modelPreferences.getEffectiveModel(provider)

    fun fetchModelsForActiveProvider() {
        val provider = keyManager.getActiveProvider()
        if (!keyManager.hasKeys(provider)) {
            _toastMessage.value = "Add a ${provider.displayName} key first to fetch live models"
            return
        }
        if (_isFetchingModels.value) return
        _isFetchingModels.value = true
        viewModelScope.launch {
            try {
                val models = aiProviderClient.fetchAvailableModels(provider)
                _toastMessage.value = "Loaded ${models.size} models for ${provider.displayName}"
            } finally {
                _isFetchingModels.value = false
            }
        }
    }

    /**
     * Mask an API key for display showing only the last 4 characters.
     */
    fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.length <= 4) return "••••"
        return "••••••••…${trimmed.takeLast(4)}"
    }
}
