// app/src/main/java/com/abirhasanakib/rephraz/data/secure/KeyManager.kt
package com.abirhasanakib.rephraz.data.secure

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * Manages API keys for LLM providers using AES-256 encrypted storage.
 *
 * Keys are stored in EncryptedSharedPreferences backed by Android Keystore,
 * with self-healing recovery if Keystore/encrypted prefs become corrupted
 * (e.g. after backup restore or MIUI/HyperOS OS updates) and an in-memory
 * synchronized cache so hot-path AI calls avoid repeated AES decryption.
 *
 * Storage layout:
 *   "gemini_keys"     -> "key1|||key2|||key3"  (pipe-delimited)
 *   "groq_keys"       -> "key1|||key2"
 *   "openai_keys"     -> "key1"
 *   "active_provider" -> "GEMINI"
 *
 * The triple-pipe delimiter (|||) avoids collisions with Base64 and
 * standard API key character sets.
 */
class KeyManager private constructor(
    private val prefs: SharedPreferences?,
    initialKeys: Map<Provider, List<String>>? = null,
    initialProvider: Provider? = null,
    initialOpenAiBaseUrl: String? = null
) {

    constructor(context: Context) : this(
        prefs = initSharedPreferencesSafely(context.applicationContext)
    )

    companion object {
        private const val TAG = "KeyManager"
        private const val PREFS_FILE = "rephraz_secure_keys"
        private const val FALLBACK_PREFS_FILE = "rephraz_fallback_keys"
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

        /**
         * Create an in-memory [KeyManager] for unit and instrumentation tests
         * without requiring Android Keystore or EncryptedSharedPreferences.
         */
        fun createForTesting(
            keys: Map<Provider, List<String>> = emptyMap(),
            activeProvider: Provider = Provider.GEMINI,
            openAiBaseUrl: String = DEFAULT_OLLAMA_URL
        ): KeyManager = KeyManager(
            prefs = null,
            initialKeys = keys,
            initialProvider = activeProvider,
            initialOpenAiBaseUrl = openAiBaseUrl
        )

        /**
         * Compute a non-reversible fingerprint for [apiKey] suitable for keying
         * per-key persisted state (e.g., unavailable models) without storing the raw key.
         */
        fun keyFingerprint(apiKey: String): String {
            val trimmed = apiKey.trim()
            return "${trimmed.length}:${trimmed.hashCode()}:${trimmed.takeLast(4)}"
        }

        private fun createEncryptedPrefs(appContext: Context): SharedPreferences {
            val masterKey = MasterKey.Builder(appContext)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build()

            return EncryptedSharedPreferences.create(
                appContext,
                PREFS_FILE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            )
        }

        private fun initSharedPreferencesSafely(appContext: Context): SharedPreferences {
            return try {
                createEncryptedPrefs(appContext)
            } catch (e: GeneralSecurityException) {
                recoverEncryptedPrefs(appContext, e)
            } catch (e: IOException) {
                recoverEncryptedPrefs(appContext, e)
            } catch (e: Exception) {
                // Tink / Keystore wrappers occasionally throw RuntimeException subclasses
                recoverEncryptedPrefs(appContext, e)
            }
        }

        private fun recoverEncryptedPrefs(appContext: Context, cause: Throwable): SharedPreferences {
            Log.w(TAG, "EncryptedSharedPreferences init failed (${cause.javaClass.simpleName}); resetting corrupted store", cause)
            runCatching { appContext.deleteSharedPreferences(PREFS_FILE) }

            return try {
                createEncryptedPrefs(appContext)
            } catch (retryError: Exception) {
                Log.e(
                    TAG,
                    "EncryptedSharedPreferences recreate failed (${retryError.javaClass.simpleName}); falling back to plain SharedPreferences",
                    retryError
                )
                appContext.getSharedPreferences(FALLBACK_PREFS_FILE, Context.MODE_PRIVATE)
            }
        }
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

    private val lock = Any()

    // In-memory cache synchronized by [lock] so hot-path AI calls don't re-decrypt prefs
    private val cachedKeys = mutableMapOf<Provider, List<String>>()
    @Volatile
    private var cachedActiveProvider: Provider = Provider.GEMINI
    @Volatile
    private var cachedOpenAiBaseUrl: String = DEFAULT_OLLAMA_URL

    /**
     * Thread-safe round-robin index tracker per provider.
     * Wraps around when reaching the end of the key pool.
     */
    private val roundRobinIndices = mutableMapOf<Provider, Int>()

    // Reactive state emitted to Compose UI whenever keys change
    private val _keysState = MutableStateFlow<Map<Provider, List<String>>>(emptyMap())
    val keysState: StateFlow<Map<Provider, List<String>>> = _keysState.asStateFlow()

    private val _activeProvider = MutableStateFlow(Provider.GEMINI)
    val activeProvider: StateFlow<Provider> = _activeProvider.asStateFlow()

    private val changeListeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    init {
        synchronized(lock) {
            if (initialKeys != null) {
                for (provider in Provider.entries) {
                    cachedKeys[provider] = initialKeys[provider]
                        ?.map { it.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.distinct()
                        ?: emptyList()
                }
            } else {
                for (provider in Provider.entries) {
                    cachedKeys[provider] = readKeysFromPrefs(provider)
                }
            }

            cachedActiveProvider = initialProvider ?: readActiveProviderFromPrefs()
            cachedOpenAiBaseUrl = initialOpenAiBaseUrl?.takeIf { it.isNotBlank() }
                ?: readOpenAiBaseUrlFromPrefs()

            publishStateLocked()
        }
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

        synchronized(lock) {
            val existing = cachedKeys[provider].orEmpty()
            if (trimmed in existing) return // prevent duplicate

            val updated = existing + trimmed
            cachedKeys[provider] = updated
            saveKeysToPrefs(provider, updated)
            publishStateLocked()
        }
    }

    /**
     * Remove a specific API key from a provider's key pool.
     */
    fun removeKey(provider: Provider, apiKey: String) {
        synchronized(lock) {
            val existing = cachedKeys[provider].orEmpty()
            val updated = existing.filterNot { it == apiKey }
            cachedKeys[provider] = updated
            saveKeysToPrefs(provider, updated)
            publishStateLocked()
        }
    }

    /**
     * Get all API keys for a provider (ordered by insertion time).
     * Returns an empty list if no keys are stored.
     */
    fun getKeys(provider: Provider): List<String> = synchronized(lock) {
        cachedKeys[provider].orEmpty()
    }

    /**
     * Check if a provider has at least one API key configured.
     */
    fun hasKeys(provider: Provider): Boolean = synchronized(lock) {
        cachedKeys[provider].orEmpty().isNotEmpty()
    }

    /**
     * Remove all keys for a specific provider.
     */
    fun clearKeys(provider: Provider) {
        synchronized(lock) {
            cachedKeys[provider] = emptyList()
            roundRobinIndices.remove(provider)
            runCatching { prefs?.edit()?.remove(provider.storageKey)?.apply() }
            publishStateLocked()
        }
    }

    /**
     * Remove ALL stored data (all keys, provider selection, base URL).
     * Used for account reset / app data clear.
     */
    fun clearAll() {
        synchronized(lock) {
            for (provider in Provider.entries) {
                cachedKeys[provider] = emptyList()
            }
            roundRobinIndices.clear()
            cachedActiveProvider = Provider.GEMINI
            cachedOpenAiBaseUrl = DEFAULT_OLLAMA_URL
            runCatching { prefs?.edit()?.clear()?.apply() }
            publishStateLocked()
        }
    }

    // ──────────────────────────────────────────────
    // Active Provider Management
    // ──────────────────────────────────────────────

    /**
     * Set the active LLM provider.
     */
    fun setActiveProvider(provider: Provider) {
        synchronized(lock) {
            cachedActiveProvider = provider
            runCatching { prefs?.edit()?.putString(KEY_ACTIVE_PROVIDER, provider.name)?.apply() }
            publishStateLocked()
        }
    }

    /**
     * Get the currently active provider.
     * Defaults to GEMINI if none is set or the stored value is invalid.
     */
    fun getActiveProvider(): Provider = cachedActiveProvider

    // ──────────────────────────────────────────────
    // OpenAI-Compatible Base URL (Ollama support)
    // ──────────────────────────────────────────────

    /**
     * Set the base URL for OpenAI-compatible endpoints.
     * Used when the provider is OPENAI and the user runs a local Ollama instance.
     */
    fun setOpenAiBaseUrl(url: String) {
        val trimmed = url.trim()
        synchronized(lock) {
            cachedOpenAiBaseUrl = if (trimmed.isBlank()) DEFAULT_OLLAMA_URL else trimmed
            runCatching { prefs?.edit()?.putString(KEY_OPENAI_BASE_URL, trimmed)?.apply() }
        }
    }

    /**
     * Get the OpenAI-compatible base URL.
     * Defaults to localhost:11434/v1 for local Ollama.
     */
    fun getOpenAiBaseUrl(): String = cachedOpenAiBaseUrl

    // ──────────────────────────────────────────────
    // Round-Robin Key Selection (used by AiProviderClient)
    // ──────────────────────────────────────────────

    /**
     * Get the next API key in round-robin order for the given provider.
     * Returns null if no keys are available.
     */
    fun getNextKey(provider: Provider): String? = synchronized(lock) {
        val keys = cachedKeys[provider].orEmpty()
        if (keys.isEmpty()) return null

        val currentIndex = roundRobinIndices.getOrDefault(provider, 0)
        val key = keys[currentIndex % keys.size]
        roundRobinIndices[provider] = (currentIndex + 1) % keys.size
        key
    }

    /**
     * Advance the round-robin index for a provider (called on 429 / 5xx errors
     * to cycle to the next key without re-selecting the same failed key).
     */
    fun advanceKey(provider: Provider) = synchronized(lock) {
        val keys = cachedKeys[provider].orEmpty()
        if (keys.size <= 1) return

        val currentIndex = roundRobinIndices.getOrDefault(provider, 0)
        roundRobinIndices[provider] = (currentIndex + 1) % keys.size
    }

    // ──────────────────────────────────────────────
    // Diagnostics & Cross-Provider Helpers (P3 / P5)
    // ──────────────────────────────────────────────

    /**
     * Return the last 4 characters of the primary/first configured key for [provider],
     * or null if no keys are configured. Never exposes the full key.
     */
    fun getPrimaryKeyLast4(provider: Provider = getActiveProvider()): String? = synchronized(lock) {
        formatLast4(cachedKeys[provider].orEmpty().firstOrNull())
    }

    /**
     * Return a non-reversible fingerprint for the primary/first configured key of [provider],
     * or null if no keys are configured. Never exposes the raw API key.
     */
    fun getActiveKeyFingerprint(provider: Provider = getActiveProvider()): String? = synchronized(lock) {
        val first = cachedKeys[provider].orEmpty().firstOrNull()?.trim()
        if (first.isNullOrEmpty()) null else keyFingerprint(first)
    }

    /**
     * Format the key source label for diagnostics and UI state:
     * `"user key (…last4)"` when configured, or `"no key"` when empty.
     * Never returns the full key and never uses the word "built-in".
     */
    fun formatKeySourceLabel(provider: Provider = getActiveProvider()): String = synchronized(lock) {
        val keys = cachedKeys[provider].orEmpty()
        val last4 = formatLast4(keys.firstOrNull())
        if (last4 == null) {
            "no key"
        } else {
            "user key (…$last4)"
        }
    }

    /**
     * Format the provider + key source summary for Diagnostics header:
     * e.g. `"GEMINI user key (…1234)"` or `"GEMINI no key"`.
     */
    fun formatProviderDiagnosticsSummary(provider: Provider = getActiveProvider()): String = synchronized(lock) {
        val keys = cachedKeys[provider].orEmpty()
        val last4 = formatLast4(keys.firstOrNull())
        when {
            last4 == null -> "${provider.name} no key"
            keys.size == 1 -> "${provider.name} user key (…$last4)"
            else -> "${provider.name} user key (…$last4, ${keys.size} keys)"
        }
    }

    /**
     * Return other providers (excluding [exclude]) that have at least one configured API key,
     * in deterministic fallback priority order.
     */
    fun getOtherProvidersWithKeys(exclude: Provider): List<Provider> = synchronized(lock) {
        Provider.entries.filter { it != exclude && cachedKeys[it].orEmpty().isNotEmpty() }
    }

    fun addChangeListener(listener: () -> Unit) {
        changeListeners.add(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        changeListeners.remove(listener)
    }

    // ──────────────────────────────────────────────
    // Internal helpers
    // ──────────────────────────────────────────────

    private fun formatLast4(key: String?): String? {
        val trimmed = key?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        return if (trimmed.length >= 4) trimmed.takeLast(4) else trimmed
    }

    private fun readKeysFromPrefs(provider: Provider): List<String> {
        val raw = runCatching { prefs?.getString(provider.storageKey, null) }.getOrNull()
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(DELIMITER).filter { it.isNotBlank() }
    }

    private fun readActiveProviderFromPrefs(): Provider {
        val stored = runCatching { prefs?.getString(KEY_ACTIVE_PROVIDER, null) }.getOrNull()
        return Provider.fromName(stored ?: "") ?: Provider.GEMINI
    }

    private fun readOpenAiBaseUrlFromPrefs(): String {
        val stored = runCatching { prefs?.getString(KEY_OPENAI_BASE_URL, null) }.getOrNull()
        return if (stored.isNullOrBlank()) DEFAULT_OLLAMA_URL else stored
    }

    private fun saveKeysToPrefs(provider: Provider, keys: List<String>) {
        val serialized = keys.joinToString(DELIMITER)
        runCatching { prefs?.edit()?.putString(provider.storageKey, serialized)?.apply() }
    }

    private fun publishStateLocked() {
        _keysState.value = Provider.entries.associateWith { cachedKeys[it].orEmpty() }
        _activeProvider.value = cachedActiveProvider
        changeListeners.forEach { runCatching { it.invoke() } }
    }
}
