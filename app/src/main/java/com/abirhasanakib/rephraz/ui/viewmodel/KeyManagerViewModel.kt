// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/KeyManagerViewModel.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.engine.EngineStateRepository
import com.abirhasanakib.rephraz.engine.KeyStatus
import com.abirhasanakib.rephraz.engine.ModelCatalog
import com.abirhasanakib.rephraz.engine.ModelDescriptor
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.engine.ModelQuotaInfo
import com.abirhasanakib.rephraz.engine.QuotaTracker
import com.abirhasanakib.rephraz.engine.SpeedMode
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

    private val _isValidatingKey = MutableStateFlow(false)
    val isValidatingKey: StateFlow<Boolean> = _isValidatingKey.asStateFlow()

    private val _replaceError = MutableStateFlow<String?>(null)
    val replaceError: StateFlow<String?> = _replaceError.asStateFlow()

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

    fun clearReplaceError() {
        _replaceError.value = null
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
                ModelCatalog.isTextGenerationModel(desc.id, provider, desc.displayName) &&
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

    /**
     * Validate the candidate key live against the provider before saving.
     * Invalid keys, no-credit keys, and offline failures are NEVER saved.
     */
    fun addKey() {
        if (_isValidatingKey.value) return
        val current = _formState.value
        val key = current.newKeyText.trim()

        if (key.isEmpty()) {
            _formState.value = current.copy(error = "Paste an API key first.")
            return
        }

        if (key.length < 8) {
            _formState.value = current.copy(error = "This key is invalid. Check it and try again.")
            return
        }

        val provider = current.selectedProvider
        val baseUrl = current.customBaseUrl.trim().ifEmpty { keyManager.getOpenAiBaseUrl() }

        _isValidatingKey.value = true
        _formState.value = current.copy(error = null)

        viewModelScope.launch {
            try {
                when (val outcome = aiProviderClient.validateCandidateKey(provider, key, baseUrl)) {
                    is AiProviderClient.KeyValidationOutcome.Valid -> {
                        if (provider == Provider.OPENAI && current.customBaseUrl.isNotBlank()) {
                            keyManager.setOpenAiBaseUrl(current.customBaseUrl.trim())
                        }
                        val activeHadNoKeys = !keyManager.hasKeys(keyManager.getActiveProvider())
                        keyManager.addKey(provider, key)
                        if (activeHadNoKeys) {
                            keyManager.setActiveProvider(provider)
                        }
                        if (outcome.models.isNotEmpty()) {
                            modelPreferences.updateFetchedModels(provider, outcome.models)
                        }
                        engineStateRepository?.recordKeyValidationResult(provider, true)
                        engineStateRepository?.refresh()
                        refreshKeyStatuses()
                        _formState.value = _formState.value.copy(newKeyText = "", error = null)
                        _toastMessage.value = "Key added for ${provider.displayName}"
                    }
                    is AiProviderClient.KeyValidationOutcome.InvalidKey -> {
                        _formState.value = _formState.value.copy(
                            error = "This key is invalid. Check it and try again."
                        )
                    }
                    is AiProviderClient.KeyValidationOutcome.NoCredits -> {
                        _formState.value = _formState.value.copy(
                            error = "This key is valid, but your account has no credits left."
                        )
                    }
                    is AiProviderClient.KeyValidationOutcome.NoConnection -> {
                        _formState.value = _formState.value.copy(
                            error = "No connection. Check your internet and try again."
                        )
                    }
                    is AiProviderClient.KeyValidationOutcome.OtherError -> {
                        _formState.value = _formState.value.copy(
                            error = outcome.message.ifBlank { "This key is invalid. Check it and try again." }
                        )
                    }
                }
            } finally {
                _isValidatingKey.value = false
            }
        }
    }

    /**
     * Validate a replacement key live before swapping out [oldKey].
     * If validation fails, the existing saved key stays intact.
     */
    fun replaceKey(
        provider: Provider,
        oldKey: String,
        newKey: String,
        customBaseUrl: String?,
        onSuccess: () -> Unit
    ) {
        if (_isValidatingKey.value) return
        val trimmed = newKey.trim()
        if (trimmed.isEmpty()) {
            _replaceError.value = "Paste a new API key first."
            return
        }
        if (trimmed.length < 8) {
            _replaceError.value = "This key is invalid. Check it and try again."
            return
        }
        val cleanBaseUrl = customBaseUrl?.trim().orEmpty().ifEmpty { keyManager.getOpenAiBaseUrl() }

        _isValidatingKey.value = true
        _replaceError.value = null

        viewModelScope.launch {
            try {
                when (val outcome = aiProviderClient.validateCandidateKey(provider, trimmed, cleanBaseUrl)) {
                    is AiProviderClient.KeyValidationOutcome.Valid -> {
                        if (provider == Provider.OPENAI && !customBaseUrl.isNullOrBlank()) {
                            keyManager.setOpenAiBaseUrl(cleanBaseUrl)
                            _formState.value = _formState.value.copy(customBaseUrl = cleanBaseUrl)
                        }
                        if (trimmed != oldKey.trim()) {
                            keyManager.removeKey(provider, oldKey)
                            keyManager.addKey(provider, trimmed)
                        }
                        if (outcome.models.isNotEmpty()) {
                            modelPreferences.updateFetchedModels(provider, outcome.models)
                        }
                        engineStateRepository?.recordKeyValidationResult(provider, true)
                        engineStateRepository?.refresh()
                        refreshKeyStatuses()
                        _replaceError.value = null
                        _toastMessage.value = "Key replaced"
                        onSuccess()
                    }
                    is AiProviderClient.KeyValidationOutcome.InvalidKey -> {
                        _replaceError.value = "This key is invalid. Check it and try again."
                    }
                    is AiProviderClient.KeyValidationOutcome.NoCredits -> {
                        _replaceError.value = "This key is valid, but your account has no credits left."
                    }
                    is AiProviderClient.KeyValidationOutcome.NoConnection -> {
                        _replaceError.value = "No connection. Check your internet and try again."
                    }
                    is AiProviderClient.KeyValidationOutcome.OtherError -> {
                        _replaceError.value = outcome.message.ifBlank {
                            "This key is invalid. Check it and try again."
                        }
                    }
                }
            } finally {
                _isValidatingKey.value = false
            }
        }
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

    fun selectModel(provider: Provider, modelId: String) {
        modelPreferences.setSelectedModel(provider, modelId)
        engineStateRepository?.refresh()
        _toastMessage.value = "Model set to $modelId"
    }

    fun effectiveModelFor(provider: Provider): String {
        return modelPreferences.getSelectedModel(
            provider = provider,
            openAiBaseUrl = keyManager.getOpenAiBaseUrl()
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
     * Mask an API key for display (e.g. `AIza••••••••39Kf` or `gsk_••••••••82Lm`).
     */
    fun maskKey(key: String): String {
        val trimmed = key.trim()
        if (trimmed.length <= 4) return "••••"
        if (trimmed.length >= 12) {
            return "${trimmed.take(4)}••••••••${trimmed.takeLast(4)}"
        }
        return "••••••••${trimmed.takeLast(4)}"
    }

    fun providerKeyPortalUrl(provider: Provider): String = when (provider) {
        Provider.GEMINI -> "https://aistudio.google.com/apikey"
        Provider.GROQ -> "https://console.groq.com/keys"
        Provider.OPENAI -> "https://platform.openai.com/api-keys"
    }
}
