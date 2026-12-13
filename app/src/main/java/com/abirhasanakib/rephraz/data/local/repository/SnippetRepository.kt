// app/src/main/java/com/abirhasanakib/rephraz/data/local/repository/SnippetRepository.kt
package com.abirhasanakib.rephraz.data.local.repository

import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.engine.ModelPreferences
import kotlinx.coroutines.flow.Flow

/**
 * Repository layer for snippet operations.
 *
 * Acts as a clean abstraction over the DAO so that ViewModels and the
 * AccessibilityService don't couple directly to Room internals.
 * All write operations are suspend functions running on the caller's dispatcher
 * (Room internally dispatches to its own executor for actual DB I/O).
 */
class SnippetRepository(private val snippetDao: SnippetDao) {

    /**
     * Reactive stream of all snippets, ordered newest-first.
     * Compose UI collects this as State for automatic recomposition.
     */
    val allSnippets: Flow<List<SnippetEntity>> = snippetDao.observeAll()

    /**
     * One-shot fetch for service initialization — builds the in-memory trigger map.
     */
    suspend fun getAllOnce(): List<SnippetEntity> = snippetDao.getAll()

    /**
     * Alias for getAllOnce to maintain consistency.
     */
    suspend fun getAllSnippets(): List<SnippetEntity> = snippetDao.getAll()

    /**
     * Fast trigger lookup for the AccessibilityService hot path.
     * Returns null if no snippet is registered for this trigger.
     */
    suspend fun findByTrigger(trigger: String): SnippetEntity? =
        snippetDao.findByTrigger(trigger)

    /**
     * Resolve trigger dynamically matching any case or prefix ("opt", "?opt", "/opt", or active prefix).
     */
    suspend fun findMatchingTrigger(
        rawTrigger: String,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX
    ): SnippetEntity? {
        val clean = rawTrigger.trim()
        val sanitizedPrefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val noPrefix = when {
            clean.startsWith(sanitizedPrefix) -> clean.substring(sanitizedPrefix.length)
            else -> clean.trimStart('?', '/', '!')
        }
        val withActive = "$sanitizedPrefix$noPrefix"
        val withAlt = if (sanitizedPrefix == "?") "/$noPrefix" else "?$noPrefix"
        return snippetDao.findMatchingTrigger(clean, withActive, withAlt, noPrefix)
            ?: snippetDao.findByTrigger(clean)
    }

    /**
     * Atomically migrate all stored triggers starting with [oldPrefix] to [newPrefix] (Item 10).
     * Avoids collisions/duplicates if a trigger with the target prefix already exists.
     */
    suspend fun migrateTriggerPrefix(oldPrefix: String, newPrefix: String): Int =
        snippetDao.migrateTriggerPrefix(oldPrefix, newPrefix)

    /**
     * Check for duplicate trigger before insert.
     * Returns true if the trigger is already registered.
     */
    suspend fun triggerExists(trigger: String): Boolean =
        snippetDao.triggerExists(trigger)

    /**
     * Total number of snippets/commands in database.
     */
    suspend fun count(): Int = snippetDao.count()

    /**
     * Create a new snippet.
     * @return the generated row ID, or throws SQLiteConstraintException on duplicate trigger.
     */
    suspend fun insert(snippet: SnippetEntity): Long =
        snippetDao.insert(snippet)

    /**
     * Bulk insert snippets/commands.
     */
    suspend fun insertAll(snippets: List<SnippetEntity>) =
        snippetDao.insertAll(snippets)

    /**
     * Update an existing snippet's body, label, or trigger.
     */
    suspend fun update(snippet: SnippetEntity) =
        snippetDao.update(snippet)

    /**
     * Delete a snippet by entity.
     */
    suspend fun delete(snippet: SnippetEntity) =
        snippetDao.delete(snippet)

    /**
     * Delete a snippet by ID (used from swipe-to-delete).
     */
    suspend fun deleteById(id: Long) =
        snippetDao.deleteById(id)

    /**
     * Search snippets by trigger or label substring.
     */
    fun search(query: String): Flow<List<SnippetEntity>> =
        snippetDao.search(query)
}
