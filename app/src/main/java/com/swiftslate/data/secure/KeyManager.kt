// app/src/main/java/com/swiftslate/data/secure/KeyManager.kt
package com.swiftslate.data.secure

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Manages API keys for LLM providers using AES-256 encrypted storage.
 *
 * Keys are stored in EncryptedSharedPreferences backed by Android Keystore.
 * Each provider can have multiple keys for round-robin failover.
 *
 * Storage layout:
 *   "gemini_keys"   -> "key1|||key2|||key3"  (pipe-delimited)
 *   "groq_keys"     -> "key1|||key2"
 *   "openai_keys"   -> "key1"
 *   "active_provider" -> "gemini"
 *
 * The triple-pipe delimiter (|||) avoids collisions with Base64 and
 * standard API key character sets.
 */
class KeyManager(context: Context) {

    companion object {
        private const val PREFS_FILE = "textfix_secure_keys"
        private const val DELIMITER = "|||"

        // Storage keys for each provider's key pool
        private const val KEY_GEMINI = "gemini_keys"
        private const val KEY_GROQ = "groq_keys"
        private const val KEY_OPENAI = "openai_keys"

        // Storage key for the user's selected active provider
        private const val KEY_ACTIVE_PROVIDER = "active_provider"

        // Storage key for the custom OpenAI-compatible base URL (for Ollama etc.)
        private const val KEY_OPENAI_BASE_URL = "openai_base_url"

        // Default base URL for local Ollama instances
        const val DEFAULT_OLLAMA_URL = "http://localhost:11434/v1"
    }

    /**
     * Supported LLM provider identifiers.
     */
    enum class Provider(val displayName: String, val storageKey: String) {
        GEMINI("Google Gemini", KEY_GEMINI),
        GROQ("Groq", KEY_GROQ),
        OPENAI("OpenAI / Ollama", KEY_OPENAI);

        companion object {
            fun fromStorageKey(key: String): Provider? =
                entries.find { it.storageKey == key }

            fun fromName(name: String): Provider? =
                entries.find { it.name.equals(name, ignoreCase = true) }
        }
    }

    private val prefs: SharedPreferences

    // Reactive state emitted to Compose UI whenever keys change
    private val _keysState = MutableStateFlow<Map<Provider, List<String>>>(emptyMap())
    val keysState: StateFlow<Map<Provider, List<String>>> = _keysState.asStateFlow()

    private val _activeProvider = MutableStateFlow(Provider.GEMINI)
    val activeProvider: StateFlow<Provider> = _activeProvider.asStateFlow()

    init {
        val masterKeyAlias = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)

        prefs = EncryptedSharedPreferences.create(
            PREFS_FILE,
            masterKeyAlias,
            context.applicationContext,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )

        // Load initial state
        refreshKeysState()
        refreshActiveProvider()
    }

    // ──────────────────────────────────────────────
    // Key CRUD Operations
    // ──────────────────────────────────────────────

    /**
     * Add an API key to a provider's key pool.
     * Duplicates within the same provider are silently ignored.
     */
    fun addKey(provider: Provider, apiKey: String) {
        val trimmed = apiKey.trim()
        if (trimmed.isEmpty()) return

        val existing = getKeys(provider).toMutableList()
        if (trimmed in existing) return // prevent duplicate

        existing.add(trimmed)
        saveKeys(provider, existing)
        refreshKeysState()
    }

    /**
     * Remove a specific API key from a provider's key pool.
     */
    fun removeKey(provider: Provider, apiKey: String) {
        val existing = getKeys(provider).toMutableList()
        existing.remove(apiKey)
        saveKeys(provider, existing)
        refreshKeysState()
    }

    /**
     * Get all API keys for a provider (ordered by insertion time).
     * Returns an empty list if no keys are stored.
     */
    fun getKeys(provider: Provider): List<String> {
        val raw = prefs.getString(provider.storageKey, null)
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(DELIMITER).filter { it.isNotBlank() }
    }

    /**
     * Check if a provider has at least one API key configured.
     */
    fun hasKeys(provider: Provider): Boolean =
        getKeys(provider).isNotEmpty()

    /**
     * Remove all keys for a specific provider.
     */
    fun clearKeys(provider: Provider) {
        prefs.edit().remove(provider.storageKey).apply()
        refreshKeysState()
    }

    /**
     * Remove ALL stored data (all keys, provider selection, base URL).
     * Used for account reset / app data clear.
     */
    fun clearAll() {
        prefs.edit().clear().apply()
        refreshKeysState()
        refreshActiveProvider()
    }

    // ──────────────────────────────────────────────
    // Active Provider Management
    // ──────────────────────────────────────────────

    /**
     * Set the active LLM provider.
     */
    fun setActiveProvider(provider: Provider) {
        prefs.edit().putString(KEY_ACTIVE_PROVIDER, provider.name).apply()
        refreshActiveProvider()
    }

    /**
     * Get the currently active provider.
     * Defaults to GEMINI if none is set or the stored value is invalid.
     */
    fun getActiveProvider(): Provider {
        val stored = prefs.getString(KEY_ACTIVE_PROVIDER, null)
        return Provider.fromName(stored ?: "") ?: Provider.GEMINI
    }

    // ──────────────────────────────────────────────
    // OpenAI-Compatible Base URL (Ollama support)
    // ──────────────────────────────────────────────

    /**
     * Set the base URL for OpenAI-compatible endpoints.
     * Used when the provider is OPENAI and the user runs a local Ollama instance.
     */
    fun setOpenAiBaseUrl(url: String) {
        prefs.edit().putString(KEY_OPENAI_BASE_URL, url.trim()).apply()
    }

    /**
     * Get the OpenAI-compatible base URL.
     * Defaults to localhost:11434/v1 for local Ollama.
     */
    fun getOpenAiBaseUrl(): String {
        val stored = prefs.getString(KEY_OPENAI_BASE_URL, null)
        return if (stored.isNullOrBlank()) DEFAULT_OLLAMA_URL else stored
    }

    // ──────────────────────────────────────────────
    // Round-Robin Key Selection (used by AiProviderClient)
    // ──────────────────────────────────────────────

    /**
     * Thread-safe round-robin index tracker per provider.
     * Wraps around when reaching the end of the key pool.
     */
    private val roundRobinIndices = mutableMapOf<Provider, Int>()

    /**
     * Get the next API key in round-robin order for the given provider.
     * Returns null if no keys are available.
     *
     * Thread safety: synchronized on the indices map since the
     * AccessibilityService and retry logic may call concurrently.
     */
    @Synchronized
    fun getNextKey(provider: Provider): String? {
        val keys = getKeys(provider)
        if (keys.isEmpty()) return null

        val currentIndex = roundRobinIndices.getOrDefault(provider, 0)
        val key = keys[currentIndex % keys.size]
        roundRobinIndices[provider] = (currentIndex + 1) % keys.size
        return key
    }

    /**
     * Advance the round-robin index for a provider (called on 429 / 5xx errors
     * to cycle to the next key without re-selecting the same failed key).
     */
    @Synchronized
    fun advanceKey(provider: Provider) {
        val keys = getKeys(provider)
        if (keys.size <= 1) return // no point cycling with 0 or 1 keys

        val currentIndex = roundRobinIndices.getOrDefault(provider, 0)
        roundRobinIndices[provider] = (currentIndex + 1) % keys.size
    }

    // ──────────────────────────────────────────────
    // Internal helpers
    // ──────────────────────────────────────────────

    private fun saveKeys(provider: Provider, keys: List<String>) {
        val serialized = keys.joinToString(DELIMITER)
        prefs.edit().putString(provider.storageKey, serialized).apply()
    }

    private fun refreshKeysState() {
        _keysState.value = Provider.entries.associateWith { getKeys(it) }
    }

    private fun refreshActiveProvider() {
        _activeProvider.value = getActiveProvider()
    }
}
