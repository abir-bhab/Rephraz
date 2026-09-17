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
        private const val GEMINI_MODEL = "gemini-2.0-flash-lite"
        private const val GROQ_CHAT_URL =
            "https://api.groq.com/openai/v1/chat/completions"
        private const val GROQ_MODEL = "llama-3.1-8b-instant"
        private const val OPENAI_DEFAULT_MODEL = "llama3"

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
     * Execute an AI text transformation.
     *
     * @param payloadText The user's text to transform (everything before the trigger)
     * @param command The [AiCommand] defining the transformation instruction
     * @return [AiResult.Success] with the transformed text, or an error variant
     *
     * This function is safe to call from any coroutine context — it internally
     * dispatches network I/O to [Dispatchers.IO].
     */
    suspend fun transform(payloadText: String, command: AiCommand): AiResult =
        withContext(Dispatchers.IO) {
            val provider = keyManager.getActiveProvider()

            if (!keyManager.hasKeys(provider)) {
                return@withContext AiResult.NoKeysConfigured
            }

            val totalKeys = keyManager.getKeys(provider).size
            val maxAttempts = minOf(MAX_RETRIES, totalKeys)

            var lastError: AiResult.Error? = null

            for (attempt in 0 until maxAttempts) {
                val apiKey = keyManager.getNextKey(provider)
                    ?: return@withContext AiResult.NoKeysConfigured

                Log.d(TAG, "Attempt ${attempt + 1}/$maxAttempts for provider=${provider.name}")

                val result = executeSingleRequest(provider, apiKey, payloadText, command)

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
                            keyManager.advanceKey(provider)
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
        command: AiCommand
    ): AiResult {
        return try {
            val request = when (provider) {
                Provider.GEMINI -> buildGeminiRequest(apiKey, payloadText, command)
                Provider.GROQ -> buildGroqRequest(apiKey, payloadText, command)
                Provider.OPENAI -> buildOpenAiRequest(apiKey, payloadText, command)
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
     *
     * Gemini uses a different payload format than OpenAI-compatible APIs:
     * - System instruction is a top-level field
     * - User content is nested under "contents" -> "parts"
     * - API key is passed as a query parameter, not a Bearer header
     *
     * Endpoint: POST /v1beta/models/{model}:generateContent?key={apiKey}
     */
    private fun buildGeminiRequest(
        apiKey: String,
        payloadText: String,
        command: AiCommand
    ): Request {
        val url = "$GEMINI_BASE_URL/$GEMINI_MODEL:generateContent?key=$apiKey"

        val payload = JSONObject().apply {
            // System instruction (guardrail + command-specific instruction)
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
                            "${command.instruction}\n\n---\n\n$payloadText"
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
     *
     * Groq uses the standard OpenAI chat/completions format with Bearer auth.
     * The Groq-specific model is specified in the payload.
     *
     * Endpoint: POST https://api.groq.com/openai/v1/chat/completions
     */
    private fun buildGroqRequest(
        apiKey: String,
        payloadText: String,
        command: AiCommand
    ): Request {
        val payload = buildChatCompletionPayload(
            model = GROQ_MODEL,
            payloadText = payloadText,
            command = command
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
     *
     * Supports any endpoint that implements the OpenAI chat/completions API:
     * - OpenAI directly
     * - Local Ollama (default: http://localhost:11434/v1)
     * - LM Studio
     * - Any other compatible proxy
     *
     * The base URL is configurable via [KeyManager.getOpenAiBaseUrl].
     *
     * Endpoint: POST {baseUrl}/chat/completions
     */
    private fun buildOpenAiRequest(
        apiKey: String,
        payloadText: String,
        command: AiCommand
    ): Request {
        val baseUrl = keyManager.getOpenAiBaseUrl().trimEnd('/')
        val url = "$baseUrl/chat/completions"

        val payload = buildChatCompletionPayload(
            model = OPENAI_DEFAULT_MODEL,
            payloadText = payloadText,
            command = command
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
     * Shared by Groq and OpenAI-compatible request builders.
     *
     * Structure:
     * {
     *   "model": "...",
     *   "messages": [
     *     { "role": "system", "content": "<guardrail>" },
     *     { "role": "user", "content": "<instruction>\n\n---\n\n<payload>" }
     *   ],
     *   "temperature": 0.3,
     *   "max_tokens": 4096
     * }
     */
    private fun buildChatCompletionPayload(
        model: String,
        payloadText: String,
        command: AiCommand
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
                    put("content", "${command.instruction}\n\n---\n\n$payloadText")
                })
            })
            put("temperature", 0.3)
            put("max_tokens", 4096)
        }
    }

    // ──────────────────────────────────────────────
    // Response Parsers
    // ──────────────────────────────────────────────

    /**
     * Parse the Gemini generateContent response.
     *
     * Expected structure:
     * {
     *   "candidates": [{
     *     "content": {
     *       "parts": [{ "text": "..." }]
     *     }
     *   }]
     * }
     *
     * Returns null if the response structure is unexpected or the candidate
     * was blocked by safety filters.
     */
    private fun parseGeminiResponse(responseBody: String): String? {
        return try {
            val json = JSONObject(responseBody)
            val candidates = json.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                // Check for prompt feedback (safety block)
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

            // Check finish reason for safety blocks
            val finishReason = firstCandidate.optString("finishReason", "STOP")
            if (finishReason == "SAFETY") {
                Log.w(TAG, "Gemini response blocked by safety filter")
                return null
            }

            val content = firstCandidate.optJSONObject("content") ?: return null
            val parts = content.optJSONArray("parts") ?: return null
            if (parts.length() == 0) return null

            // Concatenate all text parts (usually just one)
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

    /**
     * Parse a standard OpenAI-format chat completion response.
     * Used by both Groq and OpenAI-compatible endpoints.
     *
     * Expected structure:
     * {
     *   "choices": [{
     *     "message": {
     *       "content": "..."
     *     }
     *   }]
     * }
     *
     * Returns null if the response structure is unexpected.
     */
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

    /**
     * Attempt to extract a human-readable error message from an API error response.
     *
     * Handles common error formats:
     * - OpenAI/Groq: { "error": { "message": "..." } }
     * - Gemini: { "error": { "message": "...", "status": "..." } }
     * - Plain text error bodies
     */
    private fun parseErrorMessage(responseBody: String?): String? {
        if (responseBody.isNullOrBlank()) return null

        return try {
            val json = JSONObject(responseBody)
            val errorObj = json.optJSONObject("error")
            errorObj?.optString("message", null)
                ?: json.optString("error", null)
        } catch (e: Exception) {
            // Not JSON — return raw body truncated to a reasonable length
            responseBody.take(200)
        }
    }

    // ──────────────────────────────────────────────
    // OkHttp Coroutine Bridge
    // ──────────────────────────────────────────────

    /**
     * Extension function that bridges OkHttp's callback-based [enqueue] to
     * Kotlin's suspend coroutine model.
     *
     * - Uses [suspendCancellableCoroutine] for proper structured concurrency
     * - Cancels the OkHttp [Call] if the coroutine is cancelled (e.g., service shutdown)
     * - Resumes with the [Response] on success or throws [IOException] on failure
     */
    private suspend fun OkHttpClient.executeAsync(request: Request): Response =
        suspendCancellableCoroutine { continuation ->
            val call = this.newCall(request)

            // Cancel the HTTP call if the coroutine scope is cancelled
            continuation.invokeOnCancellation {
                call.cancel()
            }

            call.enqueue(object : Callback {
                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isActive) {
                        continuation.resume(response)
                    } else {
                        // Coroutine was cancelled between enqueue and response —
                        // close the response body to prevent resource leak
                        response.body?.close()
                    }
                }

                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) {
                        continuation.resume(
                            // Wrap IOException into a synthetic error response
                            // so the retry loop can handle it uniformly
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
