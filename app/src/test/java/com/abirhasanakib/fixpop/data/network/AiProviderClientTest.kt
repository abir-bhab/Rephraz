// app/src/test/java/com/abirhasanakib/fixpop/data/network/AiProviderClientTest.kt
package com.abirhasanakib.fixpop.data.network

import com.abirhasanakib.fixpop.data.secure.KeyManager
import com.abirhasanakib.fixpop.data.secure.KeyManager.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class AiProviderClientTest {

    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        runCatching { server.shutdown() }
    }

    private fun geminiSuccessResponse(text: String, finishReason: String = "STOP"): MockResponse {
        val body = JSONObject().apply {
            put("candidates", JSONArray().apply {
                put(JSONObject().apply {
                    put("finishReason", finishReason)
                    put("content", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("text", text))
                        })
                    })
                })
            })
        }.toString()

        return MockResponse()
            .setResponseCode(200)
            .addHeader("Content-Type", "application/json")
            .setBody(body)
    }

    private fun testUrl(): String = server.url("/v1beta/models/gemini-3.5-flash:generateContent").toString()

    @Test
    fun twentyConsecutiveCalls_allSucceed_andSendApiKeyInHeader() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L }
        )

        repeat(20) { i ->
            server.enqueue(geminiSuccessResponse("fixed message $i"))
        }

        repeat(20) { i ->
            val result = client.transform("raw message $i", "Fix grammar")
            assertTrue("Call #$i should succeed, got $result", result is AiResult.Success)
            assertEquals("fixed message $i", (result as AiResult.Success).text)

            val recorded = server.takeRequest(2, TimeUnit.SECONDS)
            assertEquals("test-gemini-key", recorded?.getHeader("x-goog-api-key"))
            assertNull("API key must not be in URL query string", recorded?.requestUrl?.queryParameter("key"))
        }
    }

    @Test
    fun staleConnectionDisconnectAtStart_triggersResetAndSucceedsOnRetry() = runBlocking {
        val factoryCalls = AtomicInteger(0)
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )

        val client = AiProviderClient(
            keyManager = keyManager,
            clientFactory = {
                factoryCalls.incrementAndGet()
                OkHttpClient.Builder()
                    .connectTimeout(2, TimeUnit.SECONDS)
                    .readTimeout(2, TimeUnit.SECONDS)
                    .writeTimeout(2, TimeUnit.SECONDS)
                    .callTimeout(3, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false) // surface IOException to AiProviderClient
                    .build()
            },
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        server.enqueue(geminiSuccessResponse("recovered from stale socket"))

        val result = client.transform("hello", "Fix grammar")

        assertTrue("Expected Success after stale socket retry, got $result", result is AiResult.Success)
        assertEquals("recovered from stale socket", (result as AiResult.Success).text)
        assertTrue("Expected fresh OkHttpClient created via resetClient", factoryCalls.get() >= 2)
        assertTrue(
            "Expected NET_RESET diagnostic, got $diagnostics",
            diagnostics.any { it.first == "NET_RESET" }
        )
    }

    @Test
    fun rateLimit429AndServer503_retriesWithBackoffAndSucceeds_onSingleKey() = runBlocking {
        val backoffAttempts = CopyOnWriteArrayList<Int>()
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )

        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { attempt ->
                backoffAttempts.add(attempt)
                0L
            },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        // Attempt 1 on primary -> 429 RPM -> 1 bounded retry -> 503 -> fallback candidate -> 200 OK
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setBody("""{"error":{"message":"Resource exhausted"}}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setBody("""{"error":{"message":"Service temporarily unavailable"}}""")
        )
        server.enqueue(geminiSuccessResponse("succeeded after bounded retry and fallback"))

        val result = client.transform("hello world", "Fix grammar")

        assertTrue("Expected Success after retry + fallback, got $result", result is AiResult.Success)
        assertEquals("succeeded after bounded retry and fallback", (result as AiResult.Success).text)
        assertEquals(listOf(1), backoffAttempts)
        assertEquals(3, server.requestCount)
        assertTrue(diagnostics.any { it.first == "NET_RETRY" })
    }

    @Test
    fun timeout_returnsIsTimeoutTrue_logsDiagnostic_andSubsequentCallSucceedsOnFreshClient() = runBlocking {
        val factoryCalls = AtomicInteger(0)
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )
        val singleModelPrefs = com.abirhasanakib.fixpop.engine.ModelPreferences.createForTesting(
            fetchedModels = mapOf(
                Provider.GEMINI to listOf(
                    com.abirhasanakib.fixpop.engine.ModelCatalog.classifyModel("gemini-3.5-flash-lite", Provider.GEMINI)
                )
            )
        )

        val client = AiProviderClient(
            keyManager = keyManager,
            modelPreferences = singleModelPrefs,
            clientFactory = {
                factoryCalls.incrementAndGet()
                OkHttpClient.Builder()
                    .connectTimeout(1, TimeUnit.SECONDS)
                    .readTimeout(200, TimeUnit.MILLISECONDS)
                    .writeTimeout(1, TimeUnit.SECONDS)
                    .callTimeout(350, TimeUnit.MILLISECONDS)
                    .retryOnConnectionFailure(false)
                    .build()
            },
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        // Both attempts (MAX_RETRIES = 2) time out
        repeat(2) {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        }
        // Subsequent call after timeout should succeed cleanly on the freshly reset client
        server.enqueue(geminiSuccessResponse("fresh client works"))

        val startMs = System.currentTimeMillis()
        val failed = client.transform("first call", "Fix grammar")
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue("Expected AiResult.Error on timeout, got $failed", failed is AiResult.Error)
        val err = failed as AiResult.Error
        assertTrue("Expected isTimeout=true, got $err", err.isTimeout)
        assertEquals(AiErrorKind.TIMEOUT, err.kind)
        assertEquals(0, err.code)
        assertEquals(com.abirhasanakib.fixpop.engine.UserMessages.REQUEST_TIMED_OUT, err.userMessage)
        assertTrue("Timeout should complete in bounded time (<5000ms), took ${elapsedMs}ms", elapsedMs < 5_000L)
        assertTrue("Expected NET_TIMEOUT diagnostic, got $diagnostics", diagnostics.any { it.first == "NET_TIMEOUT" })
        assertTrue("Expected NET_RESET diagnostic, got $diagnostics", diagnostics.any { it.first == "NET_RESET" })

        val resetsBeforeRecovery = factoryCalls.get()
        assertTrue("Expected multiple client resets during timeout retries", resetsBeforeRecovery >= 3)

        val recovered = client.transform("second call", "Fix grammar")
        assertTrue("Subsequent call after timeout must succeed, got $recovered", recovered is AiResult.Success)
        assertEquals("fresh client works", (recovered as AiResult.Success).text)
    }

    @Test
    fun cancellationException_propagatesCleanlyAndIsNotSwallowed() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            clientFactory = {
                OkHttpClient.Builder()
                    .connectTimeout(5, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(5, TimeUnit.SECONDS)
                    .callTimeout(10, TimeUnit.SECONDS)
                    .build()
            },
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L }
        )

        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))

        try {
            withTimeout(120L) {
                client.transform("hello", "Fix grammar")
            }
            fail("Expected CancellationException to propagate, not return AiResult")
        } catch (_: CancellationException) {
            // Expected — structured concurrency preserved
        }
    }

    @Test
    fun geminiThoughtParts_areStrippedLeavingOnlyFinalAnswer() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L }
        )

        val body = JSONObject().apply {
            put("candidates", JSONArray().apply {
                put(JSONObject().apply {
                    put("finishReason", "STOP")
                    put("content", JSONObject().apply {
                        put("parts", JSONArray().apply {
                            put(JSONObject().put("thought", true).put("text", "Internal reasoning trace"))
                            put(JSONObject().put("text", "Final polished text"))
                        })
                    })
                })
            })
        }.toString()

        server.enqueue(MockResponse().setResponseCode(200).setBody(body))

        val result = client.transform("raw input", "Fix grammar")
        assertTrue("Expected Success, got $result", result is AiResult.Success)
        assertEquals("Final polished text", (result as AiResult.Success).text)
    }

    @Test
    fun permanent400Error_doesNotRetry() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key"))
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L }
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"message":"Invalid request payload"}}""")
        )

        val result = client.transform("bad", "Fix")
        assertTrue(result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(400, err.code)
        assertFalse(err.isTimeout)
        assertEquals(1, server.requestCount)
    }

    @Test
    fun google400WithFieldViolations_logsOffendingFieldAndReasonWithoutLeakingApiKey() = runBlocking {
        val secretKey = "AIzaSyFakeSecretKeyForRedaction9876"
        val diagnostics = CopyOnWriteArrayList<Pair<String, String>>()
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf(secretKey))
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L },
            onDiagnostic = { tag, detail -> diagnostics.add(tag to detail) }
        )

        val detailed400Body = """
            {
              "error": {
                "code": 400,
                "message": "Invalid JSON payload received for key=$secretKey",
                "status": "INVALID_ARGUMENT",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.BadRequest",
                    "fieldViolations": [
                      {
                        "field": "generationConfig.thinkingConfig.thinkingBudget",
                        "description": "thinkingBudget is not supported for this model"
                      }
                    ]
                  },
                  {
                    "@type": "type.googleapis.com/google.rpc.ErrorInfo",
                    "reason": "UNSUPPORTED_FIELD",
                    "metadata": {
                      "service": "generativelanguage.googleapis.com",
                      "apiKey": "$secretKey"
                    }
                  }
                ]
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(400).setBody(detailed400Body))

        val result = client.transform("hello", "Fix")
        assertTrue(result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(400, err.code)
        assertEquals(AiErrorKind.BAD_REQUEST, err.kind)
        assertEquals("400 must never retry", 1, server.requestCount)

        val httpDiag = diagnostics.firstOrNull { it.first == "NET_HTTP_ERR" }
        assertTrue("Expected NET_HTTP_ERR diagnostic, got $diagnostics", httpDiag != null)
        val detail = httpDiag!!.second
        assertTrue("Diagnostic must include INVALID_ARGUMENT: $detail", detail.contains("INVALID_ARGUMENT"))
        assertTrue(
            "Diagnostic must include offending field: $detail",
            detail.contains("generationConfig.thinkingConfig.thinkingBudget")
        )
        assertTrue(
            "Diagnostic must include field description or reason: $detail",
            detail.contains("thinkingBudget is not supported") || detail.contains("UNSUPPORTED_FIELD")
        )
        assertFalse("Diagnostic must NEVER leak full API key: $detail", detail.contains(secretKey))
        assertFalse("Error message must NEVER leak full API key: ${err.message}", err.message.contains(secretKey))
        assertFalse("Diagnostic must NEVER leak AIza prefix: $detail", detail.contains("AIzaSyFake"))
    }

    @Test
    fun freeTierLimitZero429_treatedAsDailyQuota_zeroRetriesAndMarksExhausted() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key-0000"))
        )
        val quotaTracker = com.abirhasanakib.fixpop.engine.QuotaTracker.createForTesting()
        val modelPreferences = com.abirhasanakib.fixpop.engine.ModelPreferences.createForTesting(
            speedMode = com.abirhasanakib.fixpop.engine.SpeedMode.QUALITY,
            pinnedModels = mapOf(Provider.GEMINI to "gemini-3.5-pro"),
            fetchedModels = mapOf(
                Provider.GEMINI to listOf(
                    com.abirhasanakib.fixpop.engine.ModelCatalog.classifyModel("gemini-3.5-pro", Provider.GEMINI)
                )
            )
        )
        val backoffCalls = CopyOnWriteArrayList<Int>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )

        val limitZero429 = """
            {
              "error": {
                "code": 429,
                "message": "Quota exceeded for metric: generativelanguage.googleapis.com/generate_content_free_tier_requests, limit: 0, model: gemini-3.5-pro",
                "status": "RESOURCE_EXHAUSTED",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                    "violations": [
                      {
                        "quotaMetric": "generativelanguage.googleapis.com/generate_content_free_tier_requests",
                        "quotaId": "GenerateRequestsPerMinutePerProjectPerModel-FreeTier",
                        "quotaValue": "0"
                      }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        server.enqueue(MockResponse().setResponseCode(429).setBody(limitZero429))

        val result = client.transform("hello", "Fix")
        assertTrue("Expected Error, got $result", result is AiResult.Error)
        val err = result as AiResult.Error
        assertEquals(AiErrorKind.DAILY_QUOTA_EXHAUSTED, err.kind)
        assertEquals(429, err.code)
        assertEquals("Limit-0 429 must fail fast with 0 retries (1 HTTP call)", 1, server.requestCount)
        assertTrue("Limit-0 429 must NOT trigger retry backoff", backoffCalls.isEmpty())
        assertTrue("Limit-0 model must be marked exhausted", quotaTracker.isExhausted("gemini-3.5-pro"))
        assertEquals(0, quotaTracker.getModelQuota("gemini-3.5-pro").successCount)
        assertEquals(1, quotaTracker.getModelQuota("gemini-3.5-pro").failedCount)
        assertEquals(
            com.abirhasanakib.fixpop.engine.ModelFailureKind.QUOTA_OVER,
            quotaTracker.getModelQuota("gemini-3.5-pro").lastFailureKind
        )
        assertTrue(
            "Daily quota userMessage must mention reset time: ${err.userMessage}",
            err.userMessage?.contains("resets ~") == true
        )
    }

    @Test
    fun unsupportedModelType400_zeroRetries_neverMarkedDailyQuota_andFallsBackToTextModel() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GROQ to listOf("test-groq-key-1234")),
            activeProvider = Provider.GROQ
        )
        val quotaTracker = com.abirhasanakib.fixpop.engine.QuotaTracker.createForTesting()
        val modelPreferences = com.abirhasanakib.fixpop.engine.ModelPreferences.createForTesting(
            fetchedModels = mapOf(
                Provider.GROQ to listOf(
                    com.abirhasanakib.fixpop.engine.ModelCatalog.classifyModel("exotic/nonchat-v1", Provider.GROQ),
                    com.abirhasanakib.fixpop.engine.ModelCatalog.classifyModel("llama-3.1-8b-instant", Provider.GROQ)
                )
            )
        )
        val backoffCalls = CopyOnWriteArrayList<Int>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            modelPreferences = modelPreferences,
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody("""{"error":{"message":"Model exotic/nonchat-v1 is not a chat model; use v1/audio/speech for text-to-speech."}}""")
        )
        val okJson = JSONObject().apply {
            put("choices", JSONArray().apply {
                put(JSONObject().put("message", JSONObject().put("content", "Recovered via Llama")))
            })
        }.toString()
        server.enqueue(MockResponse().setResponseCode(200).setBody(okJson))

        val res = client.transform("hello", "Fix grammar")
        assertTrue("Expected fallback to Llama to succeed, got $res", res is AiResult.Success)
        val ok = res as AiResult.Success
        assertEquals("llama-3.1-8b-instant", ok.modelUsed)
        assertEquals("exotic/nonchat-v1", ok.switchedFromModel)
        assertTrue("Unsupported model type must NEVER retry", backoffCalls.isEmpty())
        assertEquals(2, server.requestCount)
        assertFalse(
            "Unsupported model type must NEVER be marked daily-quota exhausted",
            quotaTracker.isExhausted("exotic/nonchat-v1")
        )
        val badQuota = quotaTracker.getModelQuota("exotic/nonchat-v1")
        assertEquals(0, badQuota.successCount)
        assertEquals(1, badQuota.failedCount)
        assertEquals(com.abirhasanakib.fixpop.engine.ModelFailureKind.UNSUPPORTED_MODEL_TYPE, badQuota.lastFailureKind)

        val goodQuota = quotaTracker.getModelQuota("llama-3.1-8b-instant")
        assertEquals(1, goodQuota.successCount)
        assertEquals(0, goodQuota.failedCount)
    }

    @Test
    fun serverUnreachable_zeroRetries_fallsBackToOtherConfiguredProvider() = runBlocking {
        // Reserve a local port and immediately close it so ConnectException is deterministic and instant
        val closedPort = java.net.ServerSocket(0).use { it.localPort }
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(
                Provider.OPENAI to listOf("ollama-local-key"),
                Provider.GEMINI to listOf("test-gemini-fallback-key")
            ),
            activeProvider = Provider.OPENAI,
            openAiBaseUrl = "http://127.0.0.1:$closedPort/v1"
        )
        val quotaTracker = com.abirhasanakib.fixpop.engine.QuotaTracker.createForTesting()
        val backoffCalls = CopyOnWriteArrayList<Int>()
        val client = AiProviderClient(
            keyManager = keyManager,
            quotaTracker = quotaTracker,
            geminiModelUrlBuilder = { modelId, _ ->
                server.url("/v1beta/models/$modelId:generateContent").toString()
            },
            retryDelayMs = { attempt ->
                backoffCalls.add(attempt)
                0L
            }
        )

        server.enqueue(geminiSuccessResponse("Fallback from unreachable Ollama to Gemini"))

        val res = client.transform("hello", "Fix grammar")
        assertTrue("Expected cross-provider fallback to Gemini, got $res", res is AiResult.Success)
        val ok = res as AiResult.Success
        assertEquals(Provider.GEMINI, ok.providerUsed)
        assertEquals("gemini-3.5-flash-lite", ok.modelUsed)
        assertEquals("Fallback from unreachable Ollama to Gemini", ok.text)
        assertTrue("Unreachable server must fail fast with 0 retries", backoffCalls.isEmpty())
        assertEquals(
            com.abirhasanakib.fixpop.engine.ModelFailureKind.SERVER_UNREACHABLE,
            quotaTracker.getModelQuota(com.abirhasanakib.fixpop.engine.ModelCatalog.DEFAULT_OPENAI_MODEL).lastFailureKind
        )
    }

    @Test
    fun multiKey401_rotatesToSecondKeyAndSucceeds() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("bad-key-1", "good-key-2")),
            activeProvider = Provider.GEMINI
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            retryDelayMs = { 0L }
        )

        server.enqueue(
            MockResponse()
                .setResponseCode(401)
                .setBody("""{"error":{"message":"API key not valid"}}""")
        )
        server.enqueue(geminiSuccessResponse("worked with key 2"))

        val result = client.transform("hello", "Fix")
        assertTrue("Expected rotation to key 2 to succeed, got $result", result is AiResult.Success)
        assertEquals("worked with key 2", (result as AiResult.Success).text)

        val req1 = server.takeRequest(2, TimeUnit.SECONDS)
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)
        assertEquals("bad-key-1", req1?.getHeader("x-goog-api-key"))
        assertEquals("good-key-2", req2?.getHeader("x-goog-api-key"))
    }

    @Test
    fun noKeysConfigured_returnsNoKeysConfiguredWithoutHttpRequests_forAllProviders() = runBlocking {
        for (provider in listOf(Provider.GEMINI, Provider.GROQ, Provider.OPENAI)) {
            val keyManager = KeyManager.createForTesting(
                keys = emptyMap(),
                activeProvider = provider,
                openAiBaseUrl = server.url("/v1").toString()
            )
            val client = AiProviderClient(
                keyManager = keyManager,
                geminiUrlBuilder = { testUrl() },
                groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
                retryDelayMs = { 0L }
            )

            val result = client.transform("hello world", "Fix grammar")
            assertEquals(
                "Expected NoKeysConfigured for ${provider.name}, got $result",
                AiResult.NoKeysConfigured,
                result
            )
        }

        assertEquals("No HTTP requests should be made when no keys are configured", 0, server.requestCount)
    }

    @Test
    fun activeProviderWithNoKeys_doesNotFallbackToOtherProviderKeys() = runBlocking {
        val keyManager = KeyManager.createForTesting(
            keys = mapOf(Provider.GEMINI to listOf("test-gemini-key")),
            activeProvider = Provider.GROQ,
            openAiBaseUrl = server.url("/v1").toString()
        )
        val client = AiProviderClient(
            keyManager = keyManager,
            geminiUrlBuilder = { testUrl() },
            groqChatUrl = server.url("/openai/v1/chat/completions").toString(),
            retryDelayMs = { 0L }
        )

        val result = client.transform("hello world", "Fix grammar")
        assertEquals(AiResult.NoKeysConfigured, result)
        assertEquals(0, server.requestCount)
    }
}
