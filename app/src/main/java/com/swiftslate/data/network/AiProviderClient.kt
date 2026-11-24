// app/src/main/java/com/swiftslate/data/network/AiProviderClient.kt
package com.swiftslate.data.network

import android.util.Log
import com.swiftslate.data.secure.KeyManager
import com.swiftslate.data.secure.KeyManager.Provider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Generic OkHttp-based LLM client supporting Google Gemini, Groq, and
 * OpenAI-compatible endpoints (Ollama, LM Studio, etc.).
 *
 * Key behaviors:
 * - Uses Kotlin Coroutines with OkHttp's async [enqueue] for non-blocking I/O
 * - Implements multi-key round-robin failover on HTTP 429 (Rate Limited) and 5xx
 * - Enforces strict output-only system prompts to suppress preambles and markdown
 * - Zero third-party AI SDKs — raw JSON payloads over OkHttp
 *
 * @param keyManager Provides API keys and round-robin selection
 */
class AiProviderClient(private val keyManager: KeyManager) {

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

        // Maximum number of key rotations before giving up
        private const val MAX_RETRIES = 3

        // Timeout configuration (seconds)
        private const val CONNECT_TIMEOUT = 10L
        private const val READ_TIMEOUT = 30L
        private const val WRITE_TIMEOUT = 10L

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
    }

    /**
     * Shared OkHttpClient instance. Single connection pool across all requests.
     * Timeouts are tuned for mobile LLM API latency profiles.
     */
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT, TimeUnit.SECONDS)
        .writeTimeout(WRITE_TIMEOUT, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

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
     * @param payloadText The user's text to transform (everything before the trigger)
     * @param instruction The system/user instruction defining the transformation
     * @return [AiResult.Success] with the transformed text, or an error variant
     *
     * This function is safe to call from any coroutine context — it internally
     * dispatches network I/O to [Dispatchers.IO].
     */
    suspend fun transform(payloadText: String, instruction: String): AiResult =
        withContext(Dispatchers.IO) {
            val provider = keyManager.getActiveProvider()

            if (!keyManager.hasKeys(provider)) {
                // Zero-config fallback: no user keys for the active provider,
                // so use the built-in Gemini key (single attempt).
                if (DEFAULT_GEMINI_KEY.isBlank()) {
                    return@withContext AiResult.NoKeysConfigured
                }
                Log.d(TAG, "No keys for ${provider.name}; using built-in Gemini key")
                return@withContext executeSingleRequest(
                    Provider.GEMINI, DEFAULT_GEMINI_KEY, payloadText, instruction
                )
            }

            val totalKeys = keyManager.getKeys(provider).size
            val maxAttempts = minOf(MAX_RETRIES, totalKeys)

            var lastError: AiResult.Error? = null

            for (attempt in 0 until maxAttempts) {
                val apiKey = keyManager.getNextKey(provider)
                    ?: return@withContext AiResult.NoKeysConfigured

                Log.d(TAG, "Attempt ${attempt + 1}/$maxAttempts for provider=${provider.name}")

                val result = executeSingleRequest(provider, apiKey, payloadText, instruction)

                when (result) {
                    is AiResult.Success -> return@withContext result
                    is AiResult.Error -> {
                        lastError = result
                        val code = result.code

                        // Retry on rate limit (429), network error (0), or server error (5xx)
                        if (code != null && (code == 0 || code == 429 || code >= 500)) {
                            Log.w(
                                TAG,
                                "Retryable error (HTTP $code) on attempt ${attempt + 1}, " +
                                "rotating key for ${provider.name}"
                            )
                            // getNextKey() already advanced the round-robin index,
                            // so the next iteration picks a different key.
                            continue
                        }

                        // Non-retryable error (4xx except 429) — fail immediately
                        Log.e(TAG, "Non-retryable error: ${result.message}")
                        return@withContext result
                    }
                    is AiResult.NoKeysConfigured -> return@withContext result
                }
            }

            // All retries exhausted
            Log.e(TAG, "All $maxAttempts attempts failed for ${provider.name}")
            lastError ?: AiResult.Error("All retry attempts exhausted", null)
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
                    return AiResult.Error(
                        message = "HTTP ${resp.code}: $errorMsg",
                        code = resp.code
                    )
                }

                if (responseBody.isNullOrBlank()) {
                    return AiResult.Error("Empty response body from ${provider.name}")
                }

                val extractedText = when (provider) {
                    Provider.GEMINI -> parseGeminiResponse(responseBody)
                    Provider.GROQ -> parseChatCompletionResponse(responseBody)
                    Provider.OPENAI -> parseChatCompletionResponse(responseBody)
                }

                if (extractedText.isNullOrBlank()) {
                    AiResult.Error("Failed to extract text from ${provider.name} response")
                } else {
                    AiResult.Success(extractedText.trim())
                }
            }
        } catch (e: IOException) {
            Log.e(TAG, "Network error for ${provider.name}", e)
            AiResult.Error(
                message = "Network error: ${e.message ?: "Connection failed"}",
                code = null
            )
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error for ${provider.name}", e)
            AiResult.Error(
                message = "Unexpected error: ${e.message ?: "Unknown"}",
                code = null
            )
        }
    }

    // ──────────────────────────────────────────────
    // Request Builders
    // ──────────────────────────────────────────────

    /**
     * Build a Google Gemini generateContent request.
     */
    private fun buildGeminiRequest(
        apiKey: String,
        payloadText: String,
        instruction: String
    ): Request {
        val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash:generateContent?key=$apiKey"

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
            .url(GROQ_CHAT_URL)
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
                    }
                }
                return null
            }

            val firstCandidate = candidates.getJSONObject(0)
            val finishReason = firstCandidate.optString("finishReason", "STOP")
            if (finishReason == "SAFETY") {
                Log.w(TAG, "Gemini response blocked by safety filter")
                return null
            }

            val content = firstCandidate.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            buildString {
                for (i in 0 until parts.length()) {
                    val part = parts.getJSONObject(i)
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

            val firstChoice = choices.getJSONObject(0)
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
            errorObj?.optString("message", null)
                ?: json.optString("error", null)
        } catch (e: Exception) {
            responseBody.take(200)
        }
    }

    // ──────────────────────────────────────────────
    // OkHttp Coroutine Bridge
    // ──────────────────────────────────────────────

    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = this.newCall(request)

            continuation.invokeOnCancellation {
                call.cancel()
            }

            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        response.body?.close()
                    }
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resume(
                            Response.Builder()
                                .request(request)
                                .protocol(okhttp3.Protocol.HTTP_1_1)
                                .code(0)
                                .message(e.message ?: "Network failure")
                                .body(null)
                                .build()
                        )
                    }
                }
            })
        }
}
