// app/src/main/java/com/swiftslate/data/network/TextTransformClient.kt
package com.swiftslate.data.network

/**
 * Contract for AI text transformation clients.
 *
 * Allows [com.swiftslate.service.TextReplaceService] to run against production
 * [AiProviderClient] or deterministic test doubles / MockWebServer instances,
 * and exposes [resetClient] for self-healing after timeouts or stale sockets.
 */
interface TextTransformClient {
    suspend fun transform(text: String, instruction: String): AiResult

    /**
     * Evict pooled connections and rebuild transport state after a network
     * timeout, stale connection, or watchdog recovery.
     */
    fun resetClient(reason: String) {}
}
