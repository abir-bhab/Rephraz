// app/src/test/java/com/abirhasanakib/rephraz/engine/ManualModelSelectionContractTest.kt
package com.abirhasanakib.rephraz.engine

import android.content.SharedPreferences
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.data.network.AiErrorKind
import com.abirhasanakib.rephraz.data.network.AiProviderClient
import com.abirhasanakib.rephraz.data.network.AiResult
import com.abirhasanakib.rephraz.data.network.QuotaErrorClassifier
import com.abirhasanakib.rephraz.data.network.RateLimitType
import com.abirhasanakib.rephraz.data.secure.KeyManager
import com.abirhasanakib.rephraz.data.secure.KeyManager.Provider
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.ui.viewmodel.KeyManagerViewModel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Contract verification tests for manual-only model selection, starter defaults,
 * Auto-to-starter migration, real text-model picker filtering, and honest NO_CREDITS 429 handling.
 */
class ManualModelSelectionContractTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        ServiceDiagnostics.resetAll()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private class FakeSharedPreferences(
        initial: Map<String, Any?> = emptyMap()
    ) : SharedPreferences {
        private val data = LinkedHashMap<String, Any?>(initial)

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? {
            if (!data.containsKey(key)) return defValue
            return data[key] as? String ?: defValue
        }

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            data[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = FakeEditor()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        private inner class FakeEditor : SharedPreferences.Editor {
            private val updates = LinkedHashMap<String, Any?>()
            private val removals = LinkedHashSet<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) updates[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { if (key != null) updates[key] = values }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) updates[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) updates[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) updates[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) updates[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                updates.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }

    // ──────────────────────────────────────────────
    // (a) Single-model execution: timeout / 503 / 429 NEVER attempt another model or provider
    // ──────────────────────────────────────────────

    @Test
    fun singleModelOnly_timeout503And429_neverRequestAnotherModelOrProvider() = runBlocking {
        // Configure ALL three providers with keys and multiple models so any fallback machinery would fire
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.GEMINI to listOf("test-gemini-key-1111"),
                Provider.GROQ to listOf("test-groq-key-2222"),
                Provider.OPENAI to listOf("test-openai-key-3333")
            ),
            activeProvider = Provider.GEMINI,
            openAiBaseUrl = server.url("/openai-custom/v1").toString()
        )
        val modelPreferences = ModelPreferences.createForTesting(
            speedMode = SpeedMode.FAST,
            pinnedModels = mapOf(Provider.GEMINI to "gemini-3-flash-preview"),
            fetchedModels = mapOf(
                Provider.GEMINI to listOf(
                    ModelCatalog.classifyModel("gemini-3-flash-preview", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemini-3.5-flash", Provider.GEMINI),
                    ModelCatalog.classifyModel("gemma-3-27b-it", Provider.GEMINI)
                )
            )
        )
        val diagnostics = mutableListOf<Pair<String, String>>()
        val shortTimeoutClientFactory = {
            OkHttpClient.Builder()
                .connectTimeout(1, TimeUnit.SECONDS)
                .readTimeout(250, TimeUnit.MILLISECONDS)
                .callTimeout(300, TimeUnit.MILLISECONDS)
                .build()
        }
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = QuotaTracker.createForTesting(),
            modelPreferences = modelPreferences,
            clientFactory = shortTimeoutClientFactory,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/gemini/v1beta/models/$modelId:generateContent").toString()
            },
            groqChatUrl = server.url("/groq/v1/chat/completions").toString(),
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) },
            overallBudgetMs = 3_000L
        )

        // 1. Timeout: 1 initial + 1 same-model retry -> ONLY gemini-3-flash-preview on Gemini
        val beforeTimeout = server.requestCount
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        val timeoutRes = client.transform("fix this", AiCommand.FIX)
        assertTrue("Expected timeout error, got $timeoutRes", timeoutRes is AiResult.Error)
        assertEquals(AiErrorKind.TIMEOUT, (timeoutRes as AiResult.Error).kind)
        assertEquals("gemini-3-flash-preview", timeoutRes.modelId)
        assertEquals("Timeout must attempt ONLY the selected model (1 initial + 1 same-model retry)", 2, server.requestCount - beforeTimeout)
        repeat(2) {
            val req = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/gemini/v1beta/models/gemini-3-flash-preview:generateContent", req.path)
        }

        // 2. HTTP 503: 1 initial + 1 same-model retry -> ONLY gemini-3-flash-preview on Gemini
        val before503 = server.requestCount
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Service unavailable"}}"""))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Service unavailable"}}"""))

        val err503 = client.transform("fix this", AiCommand.FIX)
        assertTrue("Expected 503 error, got $err503", err503 is AiResult.Error)
        assertEquals(AiErrorKind.SERVER_ERROR, (err503 as AiResult.Error).kind)
        assertEquals(2, server.requestCount - before503)
        repeat(2) {
            val req = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/gemini/v1beta/models/gemini-3-flash-preview:generateContent", req.path)
        }

        // 3. Per-minute 429: 1 initial + 1 same-model retry -> ONLY gemini-3-flash-preview
        val beforeRpm = server.requestCount
        val rpmBody = """{"error":{"message":"Requests per minute exceeded"}}"""
        server.enqueue(MockResponse().setResponseCode(429).setBody(rpmBody))
        server.enqueue(MockResponse().setResponseCode(429).setBody(rpmBody))

        val rpmRes = client.transform("fix this", AiCommand.FIX)
        assertTrue("Expected RATE_LIMITED error, got $rpmRes", rpmRes is AiResult.Error)
        assertEquals(AiErrorKind.RATE_LIMITED, (rpmRes as AiResult.Error).kind)
        assertEquals(2, server.requestCount - beforeRpm)
        repeat(2) {
            val req = server.takeRequest(2, TimeUnit.SECONDS)!!
            assertEquals("/gemini/v1beta/models/gemini-3-flash-preview:generateContent", req.path)
        }

        // 4. Daily-quota 429: 0 retries -> exact 1 request to ONLY gemini-3-flash-preview
        val beforeDaily = server.requestCount
        val dailyBody = """{"error":{"message":"Quota exceeded per day","details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]}}"""
        server.enqueue(MockResponse().setResponseCode(429).setBody(dailyBody))

        val dailyRes = client.transform("fix this", AiCommand.FIX)
        assertTrue("Expected DAILY_QUOTA_EXHAUSTED error, got $dailyRes", dailyRes is AiResult.Error)
        assertEquals(AiErrorKind.DAILY_QUOTA_EXHAUSTED, (dailyRes as AiResult.Error).kind)
        assertEquals(1, server.requestCount - beforeDaily)
        assertEquals(
            "/gemini/v1beta/models/gemini-3-flash-preview:generateContent",
            server.takeRequest(2, TimeUnit.SECONDS)!!.path
        )

        // 5. Per-command pin on ?debug logs pinned=true and attempts ONLY that pinned model on failure
        modelPreferences.setCommandOverride("?debug", CommandModelOverride(explicitModelId = "gemini-3.5-pro", thinkingOff = false))
        val beforePin = server.requestCount
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Busy"}}"""))
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":{"message":"Busy"}}"""))

        val pinRes = client.transform("buggy code", AiCommand.DEBUG)
        assertTrue(pinRes is AiResult.Error)
        assertEquals(2, server.requestCount - beforePin)
        repeat(2) {
            assertEquals(
                "/gemini/v1beta/models/gemini-3.5-pro:generateContent",
                server.takeRequest(2, TimeUnit.SECONDS)!!.path
            )
        }

        // Diagnostics NET_REQ lines: pinned=false for selected model, pinned=true for per-command pin,
        // and NO log line ever mentions an unchosen model or PROVIDER_FALLBACK
        val netReqs = diagnostics.filter { it.first == "NET_REQ" }.map { it.second }
        assertTrue(netReqs.any { it.contains("GEMINI/gemini-3-flash-preview") && it.contains("pinned=false") })
        assertTrue(netReqs.any { it.contains("GEMINI/gemini-3.5-pro") && it.contains("pinned=true") })
        assertTrue(
            "No NET_REQ may ever attempt an unchosen model: $netReqs",
            netReqs.none { it.contains("gemini-3.5-flash-lite") || it.contains("gemma") || it.contains("GROQ") || it.contains("OPENAI") }
        )
        assertTrue("PROVIDER_FALLBACK must never be logged", diagnostics.none { it.first == "PROVIDER_FALLBACK" })
    }

    // ──────────────────────────────────────────────
    // (b) Picker data source excludes image/video/speech/STT/audio/embedding models
    //     (including gemini-2.5-flash-image and canopylabs/orpheus-v1-english)
    //     while keeping text models (including quota-exhausted ones) and hiding per-key 404s.
    // ──────────────────────────────────────────────

    @Test
    fun pickerDataSource_excludesImageSpeechTranscriptionEmbeddingModels_keepsExhaustedTextModels_andHidesPerKey404s() {
        // 1. Google /v1beta/models parser rejects gemini-2.5-flash-image ("Nano Banana") and other non-text models
        val googlePayload = """
            {
              "models": [
                {"name": "models/gemini-3.5-flash-lite", "displayName": "Gemini 3.5 Flash-Lite", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash", "displayName": "Gemini 2.5 Flash", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-image", "displayName": "Nano Banana", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-image-preview", "displayName": "Gemini 2.5 Flash Image Preview", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-3-pro-image-preview", "displayName": "Nano Banana Pro", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-preview-tts", "displayName": "Gemini 2.5 Flash TTS", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-2.5-flash-native-audio-preview", "displayName": "Native Audio", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemini-embedding-001", "displayName": "Gemini Embedding", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/imagen-3.0-generate-002", "displayName": "Imagen 3", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/veo-2.0-generate-001", "displayName": "Veo 2", "supportedGenerationMethods": ["generateContent"]},
                {"name": "models/gemma-3-27b-it", "displayName": "Gemma 3 27B", "supportedGenerationMethods": ["generateContent"]}
              ]
            }
        """.trimIndent()

        val parsedGemini = ModelCatalog.parseGoogleModelsResponse(googlePayload)
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash", "gemma-3-27b-it"),
            parsedGemini.map { it.id }
        )

        // 2. Groq / OpenAI /models parser rejects canopylabs/orpheus-v1-english, whisper, tts, gpt-image-1, sora, embeddings
        val groqPayload = """
            {
              "data": [
                {"id": "allam-2-7b"},
                {"id": "canopylabs/orpheus-v1-english"},
                {"id": "whisper-large-v3"},
                {"id": "whisper-large-v3-turbo"},
                {"id": "playai-tts"},
                {"id": "llama-3.3-70b-versatile"}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf("allam-2-7b", "llama-3.3-70b-versatile"),
            ModelCatalog.parseOpenAiModelsResponse(groqPayload, Provider.GROQ).map { it.id }
        )

        val openAiPayload = """
            {
              "data": [
                {"id": "gpt-4.1-mini"},
                {"id": "gpt-image-1"},
                {"id": "gpt-image-1-mini"},
                {"id": "chatgpt-image-latest"},
                {"id": "sora-2"},
                {"id": "gpt-4o-mini-tts"},
                {"id": "gpt-4o-transcribe"},
                {"id": "gpt-4o-audio-preview"},
                {"id": "text-embedding-3-small"},
                {"id": "omni-moderation-latest"},
                {"id": "gpt-4.1"}
              ]
            }
        """.trimIndent()
        assertEquals(
            listOf("gpt-4.1-mini", "gpt-4.1"),
            ModelCatalog.parseOpenAiModelsResponse(openAiPayload, Provider.OPENAI).map { it.id }
        )

        // 3. Stale cache already containing gemini-2.5-flash-image on disk is purged on load
        val staleCacheJson = JSONArray().apply {
            put(JSONObject().put("id", "gemini-3.5-flash-lite").put("displayName", "Gemini 3.5 Flash-Lite"))
            put(JSONObject().put("id", "gemini-2.5-flash-image").put("displayName", "Nano Banana"))
            put(JSONObject().put("id", "gemini-2.5-flash").put("displayName", "Gemini 2.5 Flash"))
            put(JSONObject().put("id", "gemini-3.5-flash").put("displayName", "Gemini 3.5 Flash"))
        }.toString()
        val prefs = FakeSharedPreferences(mapOf("fetched_models_GEMINI" to staleCacheJson))
        val modelPreferences = ModelPreferences.createWithPrefsForTesting(prefs)

        assertFalse(
            "Cached gemini-2.5-flash-image must be purged on load",
            modelPreferences.getAvailableModels(Provider.GEMINI).any { it.id.contains("image") }
        )

        // 4. Picker view-model keeps quota-exhausted text models visible while hiding per-key 404 models
        val keyA = "test-gemini-key-picker-A"
        val keyB = "test-gemini-key-picker-B"
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(keyA)),
            activeProvider = Provider.GEMINI
        )
        val quotaTracker = QuotaTracker.createForTesting()
        quotaTracker.markExhausted("gemini-2.5-flash")
        quotaTracker.markUnavailableForKey(KeyManager.keyFingerprint(keyA), "gemini-3.5-flash")

        val vm = KeyManagerViewModel(
            keyManager = keyManager,
            modelPreferences = modelPreferences,
            quotaTracker = quotaTracker,
            aiProviderClient = AiProviderClient(keyManager, quotaTracker, modelPreferences)
        )
        // Even if someone passes a list directly with non-text rows, picker filters them out too
        val injectedList = mapOf(
            Provider.GEMINI to listOf(
                ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI),
                ModelCatalog.classifyModel("gemini-2.5-flash", Provider.GEMINI),
                ModelCatalog.classifyModel("gemini-3.5-flash", Provider.GEMINI),
                ModelCatalog.classifyModel("gemini-2.5-flash-image", Provider.GEMINI, "Nano Banana"),
                ModelCatalog.classifyModel("canopylabs/orpheus-v1-english", Provider.GEMINI)
            )
        )
        val visibleForKeyA = vm.filteredModelsFor(Provider.GEMINI, modelsByProvider = injectedList).map { it.id }
        assertEquals(
            "Exhausted gemini-2.5-flash must stay visible; 404 gemini-3.5-flash and non-text models must be hidden",
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash"),
            visibleForKeyA
        )

        // Changing key re-exposes gemini-3.5-flash (per-key 404 isolation)
        keyManager.removeKey(Provider.GEMINI, keyA)
        keyManager.addKey(Provider.GEMINI, keyB)
        val visibleForKeyB = vm.filteredModelsFor(Provider.GEMINI, modelsByProvider = injectedList).map { it.id }
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-2.5-flash", "gemini-3.5-flash"),
            visibleForKeyB
        )
    }

    // ──────────────────────────────────────────────
    // (c) NO_CREDITS 429 classification, fail-fast (0 retries), and honest captions
    // ──────────────────────────────────────────────

    @Test
    fun noCredits429_classifiesAsNoCredits_failsFastWithZeroRetries_andSurfacesHonestCaption() = runBlocking {
        // Classifier unit proofs
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"You have no credits remaining. Add credits to continue.","type":"insufficient_quota","code":"insufficient_quota"}}"""
            )
        )
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"You have no credits remaining"}}"""
            )
        )
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"You exceeded your current quota, please check your plan and billing details.","type":"insufficient_quota","code":"insufficient_quota"}}"""
            )
        )
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"You exceeded your current quota, please check your plan and billing details."}}"""
            )
        )
        assertEquals(
            RateLimitType.NO_CREDITS,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Your account is not active, please check your billing details.","code":"billing_not_active"}}"""
            )
        )

        // Genuine per-minute 429 STILL classifies as PER_MINUTE
        assertEquals(
            RateLimitType.PER_MINUTE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Rate limit reached for gpt-4.1-mini on requests per min (RPM): Limit 3, Used 3.","type":"requests","code":"rate_limit_exceeded"}}""",
                retryAfterHeader = "20"
            )
        )
        assertEquals(
            RateLimitType.PER_MINUTE,
            QuotaErrorClassifier.classify429(
                """{"error":{"message":"Too many requests, slow down"}}"""
            )
        )

        // Gemini free-tier daily quota STILL classifies as DAILY_QUOTA (not NO_CREDITS)
        assertEquals(
            RateLimitType.DAILY_QUOTA,
            QuotaErrorClassifier.classify429(
                """{"error":{"code":429,"message":"You exceeded your current quota, please check your plan and billing details. Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 1000 per day","details":[{"violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]}}"""
            )
        )

        // Captions: NO_CREDITS states provider-specific truth; RATE_LIMITED keeps "Too many requests — wait a moment"
        assertEquals("OpenAI key has no credits", UserMessages.failureReasonCaption(ModelFailureKind.NO_CREDITS, "", Provider.OPENAI))
        assertEquals("Too many requests — wait a moment", UserMessages.failureReasonCaption(ModelFailureKind.RATE_LIMITED, "", Provider.OPENAI))

        // Full wire test against MockWebServer simulating the owner's credit-less OpenAI key
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.OPENAI to listOf("sk-test-nocredits-1234"),
                Provider.GEMINI to listOf("test-gemini-backup-5678")
            ),
            activeProvider = Provider.OPENAI,
            openAiBaseUrl = server.url("/v1").toString()
        )
        val quotaTracker = QuotaTracker.createForTesting()
        val modelPreferences = ModelPreferences.createForTesting(
            pinnedModels = mapOf(Provider.OPENAI to "gpt-4.1-mini"),
            fetchedModels = mapOf(
                Provider.OPENAI to listOf(
                    ModelCatalog.classifyModel("gpt-4.1-mini", Provider.OPENAI),
                    ModelCatalog.classifyModel("gpt-4o-mini", Provider.OPENAI),
                    ModelCatalog.classifyModel("gpt-5.2", Provider.OPENAI)
                )
            )
        )
        val backoffCalls = mutableListOf<Int>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/gemini/$modelId:generateContent").toString()
            },
            retryDelayMs = { a -> backoffCalls.add(a); 0L }
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":{"message":"You have no credits remaining","type":"insufficient_quota","code":"insufficient_quota"}}""")
        )

        val res = client.transform("hello world", AiCommand.HUMAN)
        assertTrue("Expected NO_CREDITS error, got $res", res is AiResult.Error)
        val err = res as AiResult.Error
        assertEquals(AiErrorKind.NO_CREDITS, err.kind)
        assertEquals(429, err.code)
        assertEquals("gpt-4.1-mini", err.modelId)
        assertEquals(Provider.OPENAI, err.provider)
        assertEquals("OpenAI key has no credits — add credits or switch provider in Rephraz.", err.userMessage)
        assertEquals(UserMessages.noCreditsMessage(Provider.OPENAI), UserMessages.forError(err))

        // Fail-fast: ZERO retries, exact 1 HTTP request, ONLY gpt-4.1-mini, NEVER walks other models/providers
        assertTrue("NO_CREDITS must fail fast with 0 retries", backoffCalls.isEmpty())
        assertEquals("Must send exactly 1 HTTP request", 1, server.requestCount)
        val req = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/v1/chat/completions", req.path)
        assertEquals("gpt-4.1-mini", JSONObject(req.body.readUtf8()).getString("model"))

        // QuotaTracker records NO_CREDITS (not RATE_LIMITED and not daily-exhausted)
        val quota = quotaTracker.getModelQuota("gpt-4.1-mini")
        assertEquals(ModelFailureKind.NO_CREDITS, quota.lastFailureKind)
        assertFalse("NO_CREDITS must not falsely mark model as daily-quota exhausted", quota.isExhausted)
        assertEquals(0, quota.successCount)
        assertEquals(1, quota.failedCount)
    }

    // ──────────────────────────────────────────────
    // (d) Fresh-install defaults & one-time Auto migration (owner's phone test case)
    // ──────────────────────────────────────────────

    @Test
    fun freshInstallDefaults_andAutoMigration_preserveExplicitSelectionsPerCommandPinsAndHistory() {
        // 1. Fresh install (empty prefs) with hosted OpenAI URL
        val freshPrefsStore = FakeSharedPreferences()
        val freshHosted = ModelPreferences.createWithPrefsForTesting(
            prefs = freshPrefsStore,
            openAiBaseUrl = "https://api.openai.com/v1"
        )
        assertEquals("gemini-3.5-flash-lite", freshHosted.getSelectedModel(Provider.GEMINI))
        assertEquals("allam-2-7b", freshHosted.getSelectedModel(Provider.GROQ))
        assertEquals("gpt-4.1-mini", freshHosted.getSelectedModel(Provider.OPENAI))
        assertEquals("gemini-3.5-flash-lite", freshPrefsStore.getString("pinned_model_GEMINI", null))
        assertEquals("allam-2-7b", freshPrefsStore.getString("pinned_model_GROQ", null))
        assertEquals("gpt-4.1-mini", freshPrefsStore.getString("pinned_model_OPENAI", null))
        assertTrue(freshPrefsStore.getBoolean(ModelPreferences.KEY_MANUAL_MIGRATION_DONE, false))

        // 2. Fresh install with default local Ollama URL -> Ollama has NO shipped cloud default
        val ollamaPrefsStore = FakeSharedPreferences()
        val freshOllama = ModelPreferences.createWithPrefsForTesting(
            prefs = ollamaPrefsStore,
            openAiBaseUrl = KeyManager.DEFAULT_OLLAMA_URL
        )
        assertEquals("gemini-3.5-flash-lite", freshOllama.getSelectedModel(Provider.GEMINI))
        assertEquals("allam-2-7b", freshOllama.getSelectedModel(Provider.GROQ))
        assertNull("Ollama must NOT have a cloud default written to prefs", ollamaPrefsStore.getString("pinned_model_OPENAI", null))
        assertEquals(ModelCatalog.DEFAULT_OPENAI_MODEL, freshOllama.getSelectedModel(Provider.OPENAI))

        // 3. Upgrade from prior release (owner's phone state):
        //    - Gemini was on Auto (key absent)
        //    - Groq had an explicit pinned model ("llama-3.3-70b-versatile")
        //    - OpenAI (hosted) had literal "Auto"
        //    - Cached Gemini list still contained gemini-2.5-flash-image
        val ownerPhonePrefs = FakeSharedPreferences(
            mapOf(
                "speed_mode" to "FAST",
                "trigger_prefix" to "?",
                "pinned_model_GROQ" to "llama-3.3-70b-versatile",
                "pinned_model_OPENAI" to "Auto",
                "fetched_models_GEMINI" to JSONArray().apply {
                    put(JSONObject().put("id", "gemini-3-flash-preview").put("displayName", "Gemini 3 Flash Preview"))
                    put(JSONObject().put("id", "gemini-3.5-flash-lite").put("displayName", "Gemini 3.5 Flash-Lite"))
                    put(JSONObject().put("id", "gemini-2.5-flash-image").put("displayName", "Nano Banana"))
                }.toString()
            )
        )
        val migrated = ModelPreferences.createWithPrefsForTesting(
            prefs = ownerPhonePrefs,
            openAiBaseUrl = "https://api.openai.com/v1"
        )
        // Preserve per-command pin
        migrated.setCommandOverride("?debug", CommandModelOverride(explicitModelId = "gemini-3.5-pro", thinkingOff = false))

        // Gemini Auto -> migrated ONCE to gemini-3.5-flash-lite and stored as explicit selection
        assertEquals("gemini-3.5-flash-lite", migrated.getPinnedModel(Provider.GEMINI))
        assertEquals("gemini-3.5-flash-lite", migrated.getSelectedModel(Provider.GEMINI))
        assertEquals("gemini-3.5-flash-lite", ownerPhonePrefs.getString("pinned_model_GEMINI", null))

        // Groq explicit selection preserved untouched
        assertEquals("llama-3.3-70b-versatile", migrated.getPinnedModel(Provider.GROQ))
        assertEquals("llama-3.3-70b-versatile", migrated.getSelectedModel(Provider.GROQ))

        // OpenAI literal "Auto" migrated to gpt-4.1-mini
        assertEquals("gpt-4.1-mini", migrated.getPinnedModel(Provider.OPENAI))
        assertEquals("gpt-4.1-mini", ownerPhonePrefs.getString("pinned_model_OPENAI", null))

        // Per-command pin intact and resolves ONLY that model
        val debugPlan = migrated.resolvePlan(Provider.GEMINI, trigger = "?debug")
        assertTrue(debugPlan.isPinned)
        assertEquals(listOf("gemini-3.5-pro"), debugPlan.candidates.map { it.modelId })

        // Cached gemini-2.5-flash-image stripped on load
        assertFalse(migrated.getAvailableModels(Provider.GEMINI).any { it.id == "gemini-2.5-flash-image" })

        // User changes Gemini manually to gemini-3.5-flash -> subsequent app boot preserves user's choice
        migrated.setSelectedModel(Provider.GEMINI, "gemini-3.5-flash")
        val secondBoot = ModelPreferences.createWithPrefsForTesting(
            prefs = ownerPhonePrefs,
            openAiBaseUrl = "https://api.openai.com/v1"
        )
        assertEquals("gemini-3.5-flash", secondBoot.getSelectedModel(Provider.GEMINI))
        assertEquals("llama-3.3-70b-versatile", secondBoot.getSelectedModel(Provider.GROQ))
        assertEquals("gpt-4.1-mini", secondBoot.getSelectedModel(Provider.OPENAI))
    }

    @Test
    fun uiSourceGuards_noAutoRow_noAutoSwitchCaption_andNoAutoHelpersRemain() {
        val settingsFile = listOf(
            File("src/main/java/com/abirhasanakib/rephraz/ui/screen/SettingsScreen.kt"),
            File("app/src/main/java/com/abirhasanakib/rephraz/ui/screen/SettingsScreen.kt")
        ).first { it.exists() }
        val settingsSource = settingsFile.readText()
        assertFalse("SettingsScreen must not render Auto picker row", settingsSource.contains("auto_option"))
        assertFalse("SettingsScreen must not render Use Auto button", settingsSource.contains("Use Auto"))
        assertFalse("SettingsScreen must not render Auto ($", settingsSource.contains("Auto (\$"))

        val homeFile = listOf(
            File("src/main/java/com/abirhasanakib/rephraz/ui/screen/HomeScreen.kt"),
            File("app/src/main/java/com/abirhasanakib/rephraz/ui/screen/HomeScreen.kt")
        ).first { it.exists() }
        val homeSource = homeFile.readText()
        assertFalse("HomeScreen must not reference PINNED_FALLBACK_CAPTION", homeSource.contains("PINNED_FALLBACK_CAPTION"))
        assertFalse("HomeScreen must not reference isPinnedFallbackActive", homeSource.contains("isPinnedFallbackActive"))
    }
}
