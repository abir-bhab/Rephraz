// app/src/main/java/com/swiftslate/data/network/AiProviderClient.kt
package com.swiftslate.data.network

import android.util.Log
import com.swiftslate.data.secure.KeyManager
import com.swiftslate.data.secure.KeyManager.Provider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

/**
 * Generic OkHttp-based LLM client supporting Google Gemini, Groq, and
 * OpenAI-compatible endpoints (Ollama, LM Studio, etc.).
 *
 * Key behaviors:
 * - Uses Kotlin Coroutines with OkHttp's async [enqueue] for non-blocking I/O
 * - Bounded timeouts + HTTP/2 keepalive pings + automatic connection pool reset on
 *   stale sockets / timeouts (critical on mobile NAT & Xiaomi MIUI/HyperOS)
 * - Retries transient network errors, HTTP 429, and 5xx with exponential backoff
 *   (including single-key and zero-config built-in key paths) and rotates keys on failover
 * - Enforces strict output-only system prompts and strips Gemini `thought` parts
 * - Never swallows [CancellationException] or leaks OkHttp responses on cancellation
 *
 * @param keyManager Provides API keys and round-robin selection
 * @param clientFactory Factory creating fresh [OkHttpClient] instances (overridable in tests)
 * @param geminiUrlBuilder Builds the Gemini generateContent URL (overridable in tests)
 * @param groqChatUrl Groq chat completions endpoint URL (overridable in tests)
 * @param retryDelayMs Backoff delay in milliseconds for 1-based retry attempt index
 * @param onDiagnostic Optional diagnostic hook `(tag, detail)` for live troubleshooting
 */
class AiProviderClient(
    private val keyManager: KeyManager,
    private val clientFactory: () -> OkHttpClient = ::buildDefaultHttpClient,
    private val geminiUrlBuilder: (String) -> String = { _ -> "$GEMINI_BASE_URL/$GEMINI_MODEL:generateContent" },
    private val groqChatUrl: String = GROQ_CHAT_URL,
    private val retryDelayMs: (Int) -> Long = { attempt -> 400L * (1L shl (attempt - 1).coerceAtMost(3)) },
    private val onDiagnostic: ((tag: String, detail: String) -> Unit)? = null
) : TextTransformClient {

    companion object {
        private const val TAG = "AiProviderClient"

        // Endpoint templates
        private const val GEMINI_BASE_URL =
            "https://generativelanguage.googleapis.com/v1beta/models"
        private const val GEMINI_MODEL = "gemini-3.5-flash"
        private const val GROQ_CHAT_URL =
            "https://api.groq.com/openai/v1/chat/completions"
        private const val GROQ_MODEL = "llama-3.1-8b-instant"
        private const val OPENAI_DEFAULT_MODEL = "llama3"

        /**
         * Built-in Gemini key used when the user has not configured any key for
         * the active provider. Keeps the app zero-config out of the box; keys
         * added in the Key Manager always take precedence.
         */
        const val DEFAULT_GEMINI_KEY = "AIzaSyBpIgNpjcsL27jPXDxuS5wRtvNxO3Hzf9E"

        // Maximum number of attempts before giving up
        private const val MAX_RETRIES = 3

        // Bounded timeout configuration (seconds)
        private const val CONNECT_TIMEOUT = 10L
        private const val READ_TIMEOUT = 15L
        private const val WRITE_TIMEOUT = 10L
        private const val CALL_TIMEOUT = 20L
        private const val PING_INTERVAL = 20L
        private const val POOL_MAX_IDLE_CONNECTIONS = 4
        private const val POOL_KEEP_ALIVE_SECONDS = 90L

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        /**
         * Strict system-level instruction prepended to every LLM request.
         * Forces the model to return ONLY the transformed text with zero
         * conversational wrapper, quotes, markdown, or explanations.
         */
        private const val SYSTEM_GUARDRAIL =
            "You are a text transformation engine. You receive text and an instruction. " +
            "Return ONLY the modified text as your complete response. " +
            "STRICTLY FORBIDDEN: Do not include quotes, backticks, markdown formatting, " +
            "code blocks, conversational intros (e.g., 'Here is...', 'Sure!'), " +
            "explanations, disclaimers, or any text that is not the direct result. " +
            "If the input is empty or you cannot process it, return the input unchanged."

        /**
         * Build the default OkHttpClient tuned for mobile LLM latency with
         * bounded call timeout, HTTP/2 ping keepalive, and modest connection pooling.
         */
        fun buildDefaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT, TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)
            .writeTimeout(WRITE_TIMEOUT, TimeUnit.SECONDS)
            .callTimeout(CALL_TIMEOUT, TimeUnit.SECONDS)
            .pingInterval(PING_INTERVAL, TimeUnit.SECONDS)
            .connectionPool(
                ConnectionPool(
                    POOL_MAX_IDLE_CONNECTIONS,
                    POOL_KEEP_ALIVE_SECONDS,
                    TimeUnit.SECONDS
                )
            )
            .retryOnConnectionFailure(true)
            .build()
    }

    private val clientLock = Any()

    /**
     * Active OkHttpClient instance. Swapped atomically via [resetClient] when
     * stale connections or timeouts occur.
     */
    @Volatile
    private var httpClient: OkHttpClient = clientFactory()

    override fun resetClient(reason: String) {
        val oldClient = synchronized(clientLock) {
            val previous = httpClient
            httpClient = clientFactory()
            previous
        }
        runCatching { oldClient.connectionPool.evictAll() }
        onDiagnostic?.invoke("NET_RESET", reason)
        Log.w(TAG, "OkHttpClient reset ($reason)")
    }

    // ──────────────────────────────────────────────
    // Public API
    // ──────────────────────────────────────────────

    /**
     * Execute an AI text transformation using a command's predefined instruction.
     */
    suspend fun transform(payloadText: String, command: AiCommand): AiResult =
        transform(payloadText, command.instruction)

    /**
     * Execute an AI text transformation using a custom instruction / prompt.
     *
     * @param text The user's text to transform (everything before the trigger)
     * @param instruction The system/user instruction defining the transformation
     * @return [AiResult.Success] with the transformed text, or an error variant
     *
     * This function is safe to call from any coroutine context — it internally
     * dispatches network I/O to [Dispatchers.IO].
     */
    override suspend fun transform(text: String, instruction: String): AiResult =
        withContext(Dispatchers.IO) {
            val configuredProvider = keyManager.getActiveProvider()
            val hasUserKeys = keyManager.hasKeys(configuredProvider)

            val effectiveProvider: Provider
            val totalKeys: Int
            if (!hasUserKeys) {
                if (DEFAULT_GEMINI_KEY.isBlank()) {
                    return@withContext AiResult.NoKeysConfigured
                }
                Log.d(TAG, "No keys for ${configuredProvider.name}; using built-in Gemini key")
                effectiveProvider = Provider.GEMINI
                totalKeys = 1
            } else {
                effectiveProvider = configuredProvider
                totalKeys = keyManager.getKeys(configuredProvider).size.coerceAtLeast(1)
            }

            val maxAttempts = MAX_RETRIES
            val triedKeys = mutableSetOf<String>()
            var lastError: AiResult.Error? = null

            for (attempt in 1..maxAttempts) {
                val apiKey = if (hasUserKeys) {
                    keyManager.getNextKey(effectiveProvider)
                        ?: return@withContext AiResult.NoKeysConfigured
                } else {
                    DEFAULT_GEMINI_KEY
                }
                triedKeys.add(apiKey)

                Log.d(TAG, "Attempt $attempt/$maxAttempts for provider=${effectiveProvider.name}")

                val result = executeSingleRequest(effectiveProvider, apiKey, text, instruction)

                when (result) {
                    is AiResult.Success -> return@withContext result
                    is AiResult.NoKeysConfigured -> return@withContext result
                    is AiResult.Error -> {
                        lastError = result
                        val code = result.code

                        val isConnectionOrTimeout = result.isTimeout || code == 0
                        val isTransientHttp = code != null && (code == 408 || code == 429 || code in 500..599)
                        val canRotateAuthKey =
                            code != null && (code == 401 || code == 403) &&
                                hasUserKeys && triedKeys.size < totalKeys

                        if (isConnectionOrTimeout) {
                            val reason = if (result.isTimeout) "timeout" else "io_error"
                            resetClient("$reason(attempt=$attempt)")
                        }

                        val shouldRetry = (isConnectionOrTimeout || isTransientHttp || canRotateAuthKey) &&
                            attempt < maxAttempts

                        if (shouldRetry) {
                            onDiagnostic?.invoke(
                                "NET_RETRY",
                                "attempt=$attempt/$maxAttempts provider=${effectiveProvider.name} code=$code timeout=${result.isTimeout}"
                            )
                            Log.w(
                                TAG,
                                "Retryable error (HTTP $code, timeout=${result.isTimeout}) on attempt $attempt/$maxAttempts for ${effectiveProvider.name}"
                            )
                            val backoffMs = retryDelayMs(attempt)
                            if (backoffMs > 0L) {
                                delay(backoffMs)
                            }
                            continue
                        }

                        if (!isConnectionOrTimeout && !isTransientHttp && !canRotateAuthKey) {
                            Log.e(TAG, "Non-retryable error: ${result.message}")
                        }
                        return@withContext result
                    }
                }
            }

            Log.e(TAG, "All $maxAttempts attempts failed for ${effectiveProvider.name}")
            lastError ?: AiResult.Error("All retry attempts exhausted", code = null)
        }

    // ──────────────────────────────────────────────
    // Single Request Execution
    // ──────────────────────────────────────────────

    /**
     * Execute a single HTTP request to the appropriate provider endpoint.
     * Builds the provider-specific JSON payload and parses the response.
     */
    private suspend fun executeSingleRequest(
        provider: Provider,
        apiKey: String,
        payloadText: String,
        instruction: String
    ): AiResult {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(apiKey, payloadText, instruction)
                Provider.GROQ -> buildGroqRequest(apiKey, payloadText, instruction)
                Provider.OPENAI -> buildOpenAiRequest(apiKey, payloadText, instruction)
            }

            val response = httpClient.executeAsync(request)

            response.use { resp ->
                val responseBody = resp.body?.string()

                if (!resp.isSuccessful) {
                    val errorMsg = parseErrorMessage(responseBody) ?: resp.message
                    val isHttpTimeout = resp.code == 408 || resp.code == 504
                    onDiagnostic?.invoke(
                        if (isHttpTimeout) "NET_TIMEOUT" else "NET_HTTP_ERR",
                        "${provider.name} HTTP ${resp.code}: ${errorMsg.take(120)}"
                    )
                    return AiResult.Error(
                        message = "HTTP ${resp.code}: $errorMsg",
                        code = resp.code,
                        isTimeout = isHttpTimeout
                    )
                }

                if (responseBody.isNullOrBlank()) {
                    return AiResult.Error("Empty response body from ${provider.name}", code = resp.code)
                }

                val extractedText = when (provider) {
                    Provider.GEMINI -> parseGeminiResponse(responseBody)
                    Provider.GROQ -> parseChatCompletionResponse(responseBody)
                    Provider.OPENAI -> parseChatCompletionResponse(responseBody)
                }

                if (extractedText.isNullOrBlank()) {
                    AiResult.Error("Failed to extract text from ${provider.name} response", code = resp.code)
                } else {
                    AiResult.Success(extractedText.trim())
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: SocketTimeoutException) {
            Log.e(TAG, "Socket timeout for ${provider.name}", e)
            onDiagnostic?.invoke("NET_TIMEOUT", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "timed out"}")
            AiResult.Error(
                message = "Timeout (${e.javaClass.simpleName}): ${e.message ?: "Request timed out"}",
                code = 0,
                isTimeout = true
            )
        } catch (e: InterruptedIOException) {
            val timedOut = e.message?.contains("timeout", ignoreCase = true) == true
            Log.e(TAG, "Interrupted I/O for ${provider.name} (timeout=$timedOut)", e)
            if (timedOut) {
                onDiagnostic?.invoke("NET_TIMEOUT", "${provider.name} callTimeout: ${e.message ?: "timed out"}")
            } else {
                onDiagnostic?.invoke("NET_IO_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "interrupted"}")
            }
            AiResult.Error(
                message = if (timedOut) {
                    "Timeout (${e.javaClass.simpleName}): ${e.message ?: "Call timed out"}"
                } else {
                    "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection interrupted"}"
                },
                code = 0,
                isTimeout = timedOut
            )
        } catch (e: IOException) {
            Log.e(TAG, "Network error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_IO_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Connection failed"}")
            AiResult.Error(
                message = "Network error (${e.javaClass.simpleName}): ${e.message ?: "Connection failed"}",
                code = 0,
                isTimeout = false
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Unexpected error for ${provider.name}", e)
            onDiagnostic?.invoke("NET_ERR", "${provider.name} ${e.javaClass.simpleName}: ${e.message ?: "Unknown"}")
            AiResult.Error(
                message = "Unexpected error (${e.javaClass.simpleName}): ${e.message ?: "Unknown"}",
                code = null,
                isTimeout = false
            )
        }
    }

    // ──────────────────────────────────────────────
    // Request Builders
    // ──────────────────────────────────────────────

    /**
     * Build a Google Gemini generateContent request.
     * Sends the API key via the `x-goog-api-key` header rather than the URL query string.
     */
    private fun buildGeminiRequest(
        apiKey: String,
        payloadText: String,
        instruction: String
    ): Request {
        val url = geminiUrlBuilder(apiKey)

        val payload = JSONObject().apply {
            // System instruction (guardrail)
            put("system_instruction", JSONObject().apply {
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", SYSTEM_GUARDRAIL))
                })
            })

            // User content
            put("contents", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().put(
                            "text",
                            "$instruction\n\n---\n\n$payloadText"
                        ))
                    })
                })
            })

            // Generation config — low temperature for deterministic transformations
            put("generationConfig", JSONObject().apply {
                put("temperature", 0.3)
                put("maxOutputTokens", 4096)
                put("topP", 0.9)
                put("topK", 40)
            })
        }

        return Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .build()
    }

    /**
     * Build a Groq Cloud chat completion request.
     */
    private fun buildGroqRequest(
        apiKey: String,
        payloadText: String,
        instruction: String
    ): Request {
        val payload = buildChatCompletionPayload(
            model = GROQ_MODEL,
            payloadText = payloadText,
            instruction = instruction
        )

        return Request.Builder()
            .url(groqChatUrl)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    /**
     * Build an OpenAI-compatible chat completion request.
     */
    private fun buildOpenAiRequest(
        apiKey: String,
        payloadText: String,
        instruction: String
    ): Request {
        val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
        val url = "$baseUrl/chat/completions"

        val payload = buildChatCompletionPayload(
            model = OPENAI_DEFAULT_MODEL,
            payloadText = payloadText,
            instruction = instruction
        )

        return Request.Builder()
            .url(url)
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer $apiKey")
            .build()
    }

    /**
     * Build the standard OpenAI-format chat completion JSON payload.
     */
    private fun buildChatCompletionPayload(
        model: String,
        payloadText: String,
        instruction: String
    ): JSONObject {
        return JSONObject().apply {
            put("model", model)
            put("messages", JSONArray().apply {
                // System message with guardrail
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", SYSTEM_GUARDRAIL)
                })
                // User message with instruction + payload
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "$instruction\n\n---\n\n$payloadText")
                })
            })
            put("temperature", 0.3)
            put("max_tokens", 4096)
        }
    }

    // ──────────────────────────────────────────────
    // Response Parsers
    // ──────────────────────────────────────────────

    private fun parseGeminiResponse(responseBody: String): String? {
        return try {
            val json = JSONObject(responseBody)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                val promptFeedback = json.optJSONObject("promptFeedback")
                if (promptFeedback != null) {
                    val blockReason = promptFeedback.optString("blockReason", "")
                    if (blockReason.isNotEmpty()) {
                        Log.w(TAG, "Gemini blocked: $blockReason")
                        onDiagnostic?.invoke("GEMINI_BLOCK", blockReason)
                    }
                }
                return null
            }

            val firstCandidate = candidates.optJSONObject(0) ?: return null
            val finishReason = firstCandidate.optString("finishReason", "STOP")
            if (finishReason.isNotEmpty() && finishReason != "STOP") {
                Log.w(TAG, "Gemini non-STOP finishReason: $finishReason")
                onDiagnostic?.invoke("GEMINI_FINISH", finishReason)
                if (finishReason == "SAFETY" || finishReason == "PROHIBITED_CONTENT" || finishReason == "BLOCKLIST") {
                    return null
                }
            }

            val content = firstCandidate.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            buildString {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    if (part.optBoolean("thought", false)) continue
                    val text = part.optString("text", "")
                    if (text.isNotEmpty()) {
                        if (isNotEmpty()) append("\n")
                        append(text)
                    }
                }
            }.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse Gemini response", e)
            null
        }
    }

    private fun parseChatCompletionResponse(responseBody: String): String? {
        return try {
            val json = JSONObject(responseBody)
            val choices = json.optJSONArray("choices")
            if (choices == null || choices.length() == 0) return null

            val firstChoice = choices.optJSONObject(0) ?: return null
            val message = firstChoice.optJSONObject("message") ?: return null
            val content = message.optString("content", "")

            content.ifBlank { null }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse chat completion response", e)
            null
        }
    }

    private fun parseErrorMessage(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null

        return try {
            val json = JSONObject(responseBody)
            val errorObj = json.optJSONObject("error")
            val nestedMessage = errorObj?.optString("message", "")?.takeIf { it.isNotBlank() }
            if (nestedMessage != null) return nestedMessage

            val directError = json.opt("error") as? String
            directError?.takeIf { it.isNotBlank() } ?: responseBody.take(200)
        } catch (e: Exception) {
            responseBody.take(200)
        }
    }

    // ──────────────────────────────────────────────
    // OkHttp Coroutine Bridge
    // ──────────────────────────────────────────────

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = this.newCall(request)

            continuation.invokeOnCancellation {
                runCatching { call.cancel() }
            }

            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response) {
                            runCatching { response.close() }
                        }
                    } else {
                        runCatching { response.close() }
                    }
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resumeWithException(e)
                    }
                }
            })
        }
}
