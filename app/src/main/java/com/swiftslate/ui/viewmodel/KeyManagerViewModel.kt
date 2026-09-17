// app/src/main/java/com/swiftslate/ui/viewmodel/KeyManagerViewModel.kt
package com.swiftslate.ui.viewmodel

import androidx.lifecycle.ViewModel
import com.swiftslate.data.secure.KeyManager
import com.swiftslate.data.secure.KeyManager.Provider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * ViewModel for the Key Manager screen.
 *
 * Manages the UI state for API key CRUD and provider selection.
 * Keys are persisted to EncryptedSharedPreferences immediately on each
 * add/remove operation — no separate "save" step.
 */
class KeyManagerViewModel(private val keyManager: KeyManager) : ViewModel() {

    data class KeyFormState(
        val newKeyText: String = "",
        val selectedProvider: Provider = Provider.GEMINI,
        val customBaseUrl: String = "",
        val error: String? = null
    )

    // ── Reactive State from KeyManager ──

    /** Map of provider → list of stored API keys (masked for display) */
    val keysState: StateFlow<Map<Provider, List<String>>> = keyManager.keysState

    /** Currently active provider */
    val activeProvider: StateFlow<Provider> = keyManager.activeProvider

    // ── Form State ──

    private val _formState = MutableStateFlow(KeyFormState(
        customBaseUrl = keyManager.getOpenAiBaseUrl()
    ))
    val formState: StateFlow<KeyFormState> = _formState.asStateFlow()

    // ── Toast ──

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    fun clearToast() {
        _toastMessage.value = null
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
     * Add the key currently in the form field to the selected provider's pool.
     */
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

    /**
     * Remove a specific key from a provider's pool.
     */
    fun removeKey(provider: Provider, apiKey: String) {
        keyManager.removeKey(provider, apiKey)
        _toastMessage.value = "Key removed from ${provider.displayName}"
    }

    /**
     * Set the active LLM provider.
     */
    fun setActiveProvider(provider: Provider) {
        keyManager.setActiveProvider(provider)
        _toastMessage.value = "${provider.displayName} set as active"
    }

    /**
     * Save the custom OpenAI-compatible base URL.
     */
    fun saveCustomBaseUrl() {
        val url = _formState.value.customBaseUrl.trim()
        if (url.isNotEmpty()) {
            keyManager.setOpenAiBaseUrl(url)
            _toastMessage.value = "Base URL saved"
        }
    }

    /**
     * Mask an API key for display: show first 4 and last 4 characters.
     * e.g., "sk-abc123456789xyz" → "sk-a••••••••9xyz"
     */
    fun maskKey(key: String): String {
        if (key.length <= 8) return "••••••••"
        val prefix = key.take(4)
        val suffix = key.takeLast(4)
        val middleLength = key.length - 8
        val masked = "•".repeat(minOf(middleLength, 12))
        return "$prefix$masked$suffix"
    }
}
