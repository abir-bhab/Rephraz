// app/src/main/java/com/abirhasanakib/fixpop/ui/viewmodel/KeyManagerViewModel.kt
package com.abirhasanakib.fixpop.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.fixpop.data.network.AiProviderClient
import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import com.abirhasanakib.fixpop.engine.EngineStateRepository
import com.abirhasanakib.fixpop.engine.KeyStatus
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
 * ViewModel for the API Keys screen (and model/quota helpers).
 *
 * Manages encrypted API key CRUD via [KeyManager], live key validation via
 * [AiProviderClient.fetchAvailableModels], active provider switching, and model filtering.
 */
class KeyManagerViewModel(
    private val keyManager: KeyManager,
    private val modelPreferences: ModelPreferences,
    private val quotaTracker: QuotaTracker,
    private val aiProviderClient: AiProviderClient,
    private val engineStateRepository: EngineStateRepository? = null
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

    private val _providerKeyStatuses = MutableStateFlow<Map<Provider, KeyStatus>>(emptyMap())
    val providerKeyStatuses: StateFlow<Map<Provider, KeyStatus>> = _providerKeyStatuses.asStateFlow()

    private val _testingProvider = MutableStateFlow<Provider?>(null)
    val testingProvider: StateFlow<Provider?> = _testingProvider.asStateFlow()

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

    init {
        refreshKeyStatuses()
        engineStateRepository?.let { repo ->
            viewModelScope.launch {
                repo.state.collect { snap ->
                    val current = _providerKeyStatuses.value.toMutableMap()
                    current[snap.activeProvider] = snap.keyStatus
                    for (provider in Provider.entries) {
                        if (!keyManager.hasKeys(provider)) {
                            current[provider] = KeyStatus.NONE
                        } else if (provider != snap.activeProvider && current[provider] == null) {
                            current[provider] = KeyStatus.UNVERIFIED
                        }
                    }
                    _providerKeyStatuses.value = current
                }
            }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun keyStatusFor(provider: Provider): KeyStatus {
        if (!keyManager.hasKeys(provider)) return KeyStatus.NONE
        val snap = engineStateRepository?.state?.value
        if (snap != null && snap.activeProvider == provider) {
            return snap.keyStatus
        }
        return _providerKeyStatuses.value[provider] ?: KeyStatus.UNVERIFIED
    }

    private fun refreshKeyStatuses() {
        val snap = engineStateRepository?.snapshot()
        val map = Provider.entries.associateWith { provider ->
            when {
                !keyManager.hasKeys(provider) -> KeyStatus.NONE
                snap != null && snap.activeProvider == provider -> snap.keyStatus
                else -> _providerKeyStatuses.value[provider] ?: KeyStatus.UNVERIFIED
            }
        }
        _providerKeyStatuses.value = map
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
     * Return all available text-generation models for [provider] matching [query],
     * hiding models proven 404-unavailable for the active key while keeping daily-exhausted models visible (Item 12).
     */
    fun filteredModelsFor(
        provider: Provider,
        modelsByProvider: Map<Provider, List<ModelDescriptor>> = availableModels.value,
        query: String = _modelSearchQuery.value,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): List<ModelDescriptor> {
        val unavailable = unavailableModelsFor(provider, unavailableByKey)
        val cleanTextModels = modelsByProvider[provider].orEmpty()
            .filter { desc ->
                ModelCatalog.isTextGenerationModel(desc.id, provider) &&
                    ModelCatalog.normalizeModelId(desc.id) !in unavailable
            }
            .distinctBy { it.id }
        return filterModels(cleanTextModels, query)
    }

    /**
     * Return the set of normalized model IDs marked unavailable for [provider]'s active key.
     */
    fun unavailableModelsFor(
        provider: Provider,
        unavailableByKey: Map<String, Set<String>> = unavailableState.value
    ): Set<String> {
        val fingerprint = keyManager.getActiveKeyFingerprint(provider) ?: return emptySet()
        return unavailableByKey[fingerprint] ?: quotaTracker.getUnavailableModelsForKey(fingerprint)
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
            _formState.value = current.copy(error = "Paste an API key first")
            return
        }

        if (key.length < 8) {
            _formState.value = current.copy(error = "API key looks too short")
            return
        }

        if (current.selectedProvider == Provider.OPENAI && current.customBaseUrl.isNotBlank()) {
            keyManager.setOpenAiBaseUrl(current.customBaseUrl.trim())
        }

        val activeHadNoKeys = !keyManager.hasKeys(keyManager.getActiveProvider())
        keyManager.addKey(current.selectedProvider, key)
        if (activeHadNoKeys) {
            keyManager.setActiveProvider(current.selectedProvider)
        }
        _formState.value = current.copy(newKeyText = "", error = null)
        engineStateRepository?.refresh()
        refreshKeyStatuses()
        _toastMessage.value = "Key added for ${current.selectedProvider.displayName}"
    }

    fun removeKey(provider: Provider, apiKey: String) {
        keyManager.removeKey(provider, apiKey)
        engineStateRepository?.refresh()
        refreshKeyStatuses()
        _toastMessage.value = "Key removed"
    }

    fun setActiveProvider(provider: Provider) {
        if (keyManager.getActiveProvider() != provider) {
            _modelSearchQuery.value = ""
        }
        keyManager.setActiveProvider(provider)
        engineStateRepository?.refresh()
        refreshKeyStatuses()
        _toastMessage.value = "${provider.displayName} set as active"
    }

    fun saveCustomBaseUrl() {
        val url = _formState.value.customBaseUrl.trim()
        if (url.isNotEmpty()) {
            keyManager.setOpenAiBaseUrl(url)
            _toastMessage.value = "Server URL saved"
        }
    }

    /**
     * Validate the configured key for [provider] against the provider's live `/models` endpoint.
     * Never exposes the raw key; updates [EngineStateRepository] key status (Working / Invalid).
     */
    fun testKey(provider: Provider) {
        if (!keyManager.hasKeys(provider)) {
            _toastMessage.value = "Add a ${provider.displayName} key first"
            return
        }
        if (_testingProvider.value != null) return
        _testingProvider.value = provider
        viewModelScope.launch {
            try {
                aiProviderClient.fetchAvailableModels(provider)
                val snap = engineStateRepository?.refresh()
                val status = if (snap != null && snap.activeProvider == provider) {
                    snap.keyStatus
                } else {
                    _providerKeyStatuses.value[provider] ?: KeyStatus.UNVERIFIED
                }
                _providerKeyStatuses.value = _providerKeyStatuses.value.toMutableMap().apply {
                    put(provider, status)
                }
                _toastMessage.value = when (status) {
                    KeyStatus.WORKING -> "${provider.displayName} key is working"
                    KeyStatus.INVALID -> "${provider.displayName} key was rejected"
                    else -> "Finished checking ${provider.displayName} key"
                }
            } finally {
                _testingProvider.value = null
            }
        }
    }

    // ── Model & Speed Mode Operations (P2) ──

    fun setSpeedMode(mode: SpeedMode) {
        modelPreferences.setSpeedMode(mode)
        engineStateRepository?.refresh()
        _toastMessage.value = "Speed: ${mode.displayName}"
    }

    fun selectModel(provider: Provider, modelId: String?) {
        modelPreferences.setPinnedModel(provider, modelId)
        engineStateRepository?.clearPinnedFallback()
        engineStateRepository?.refresh()
        _toastMessage.value = if (modelId == null) {
            "Model set to Auto (${autoModelFor(provider)})"
        } else {
            "Model set to $modelId"
        }
    }

    fun autoModelFor(provider: Provider): String {
        val activeKeyFp = keyManager.getActiveKeyFingerprint(provider)
        return modelPreferences.getAutoModel(
            provider = provider,
            quotaTracker = quotaTracker,
            unavailableModels = unavailableModelsFor(provider),
            keyFingerprint = activeKeyFp
        )
    }

    fun effectiveModelFor(provider: Provider): String {
        val activeKeyFp = keyManager.getActiveKeyFingerprint(provider)
        return modelPreferences.getEffectiveModel(
            provider = provider,
            quotaTracker = quotaTracker,
            unavailableModels = unavailableModelsFor(provider),
            keyFingerprint = activeKeyFp
        )
    }

    fun fetchModelsForActiveProvider() {
        val provider = keyManager.getActiveProvider()
        if (!keyManager.hasKeys(provider)) {
            _toastMessage.value = "Add a ${provider.displayName} key first to load models"
            return
        }
        if (_isFetchingModels.value) return
        _isFetchingModels.value = true
        viewModelScope.launch {
            try {
                val models = aiProviderClient.fetchAvailableModels(provider)
                engineStateRepository?.refresh()
                refreshKeyStatuses()
                _toastMessage.value = "Loaded ${models.size} models for ${provider.displayName}"
            } finally {
                _isFetchingModels.value = false
            }
        }
    }

    /**
     * Mask an API key showing ONLY the last 4 characters.
     */
    fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.length <= 4) return "••••"
        return "•••••••• ${trimmed.takeLast(4)}"
    }

    fun providerKeyPortalUrl(provider: Provider): String = when (provider) {
        Provider.GEMINI -> "https://aistudio.google.com/apikey"
        Provider.GROQ -> "https://console.groq.com/keys"
        Provider.OPENAI -> "https://platform.openai.com/api-keys"
    }
}
