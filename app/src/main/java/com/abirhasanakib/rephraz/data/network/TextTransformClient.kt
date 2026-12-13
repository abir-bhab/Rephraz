// app/src/main/java/com/abirhasanakib/rephraz/data/network/TextTransformClient.kt
package com.abirhasanakib.rephraz.data.network

/**
 * Contract for AI text transformation clients.
 *
 * Allows [com.abirhasanakib.rephraz.service.TextReplaceService] to run against production
 * [AiProviderClient] or deterministic test doubles / MockWebServer instances,
 * and exposes [resetClient] for self-healing after timeouts or stale sockets.
 */
interface TextTransformClient {
    suspend fun transform(text: String, instruction: String): AiResult

    /**
     * Trigger-aware overload supporting Rule A per-command model overrides.
     * Defaults to delegating to [transform] for backward compatibility with existing test doubles.
     */
    suspend fun transform(text: String, instruction: String, trigger: String?): AiResult =
        transform(text, instruction)

    /**
     * Evict pooled connections and rebuild transport state after a network
     * timeout, stale connection, or watchdog recovery.
     */
    fun resetClient(reason: String) {}
}
