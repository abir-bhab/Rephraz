// app/src/main/java/com/abirhasanakib/rephraz/data/local/dao/SnippetDao.kt
package com.abirhasanakib.rephraz.data.local.dao

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for the snippets table.
 *
 * Provides both suspend functions (for one-shot operations from the service/viewmodel)
 * and Flow-returning queries (for reactive Compose UI updates).
 */
@Dao
interface SnippetDao {

    /**
     * Observe all snippets ordered by creation time (newest first).
     * Used by the Snippet Manager UI for reactive list updates.
     */
    @Query("SELECT * FROM snippets ORDER BY created_at DESC")
    fun observeAll(): Flow<List<SnippetEntity>>

    /**
     * One-shot fetch of all snippets. Used during service initialization
     * to pre-populate the in-memory trigger lookup map.
     */
    @Query("SELECT * FROM snippets")
    suspend fun getAll(): List<SnippetEntity>

    /**
     * Look up a snippet by its exact trigger string.
     * Called from the AccessibilityService hot path on every regex match.
     * Returns null if no snippet is registered for this trigger.
     */
    @Query("SELECT * FROM snippets WHERE trigger = :trigger LIMIT 1")
    suspend fun findByTrigger(trigger: String): SnippetEntity?

    /**
     * Look up a snippet matching any form of the trigger (case-insensitive, with/without prefix).
     */
    @Query("SELECT * FROM snippets WHERE LOWER(trigger) = LOWER(:t1) OR LOWER(trigger) = LOWER(:t2) OR LOWER(trigger) = LOWER(:t3) OR LOWER(trigger) = LOWER(:t4) LIMIT 1")
    suspend fun findMatchingTrigger(t1: String, t2: String, t3: String, t4: String): SnippetEntity?

    /**
     * Check if a trigger already exists. Used for validation before insert
     * to provide user-friendly duplicate warnings in the UI.
     */
    @Query("SELECT COUNT(*) FROM snippets WHERE trigger = :trigger")
    suspend fun triggerExists(trigger: String): Boolean

    /**
     * Total number of snippets/commands stored in database.
     */
    @Query("SELECT COUNT(*) FROM snippets")
    suspend fun count(): Int

    /**
     * Insert a new snippet. ABORT on conflict to let the UI handle
     * duplicate trigger errors gracefully rather than silently overwriting.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(snippet: SnippetEntity): Long

    /**
     * Bulk insert snippets/commands. IGNORE on conflict to preserve user customizations.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(snippets: List<SnippetEntity>)

    /**
     * Update an existing snippet (e.g., editing the body or label).
     */
    @Update
    suspend fun update(snippet: SnippetEntity)

    /**
     * Delete a snippet by entity reference.
     */
    @Delete
    suspend fun delete(snippet: SnippetEntity)

    /**
     * Delete a snippet by its ID. Useful when only the ID is available
     * (e.g., from a swipe-to-delete gesture in the UI).
     */
    @Query("DELETE FROM snippets WHERE id = :id")
    suspend fun deleteById(id: Long)

    /**
     * Search snippets by trigger or label substring.
     * Powers the search bar in the Snippet Manager.
     */
    @Query("SELECT * FROM snippets WHERE trigger LIKE '%' || :query || '%' OR label LIKE '%' || :query || '%' ORDER BY created_at DESC")
    fun search(query: String): Flow<List<SnippetEntity>>

    /**
     * Atomically migrate all stored triggers starting with [oldPrefix] to start with [newPrefix] (Item 10).
     * Skips any row whose migrated trigger would collide with an already-existing trigger (case-insensitive).
     *
     * @return number of rows migrated.
     */
    @Transaction
    suspend fun migrateTriggerPrefix(oldPrefix: String, newPrefix: String): Int {
        val cleanOld = oldPrefix.trim()
        val cleanNew = newPrefix.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return 0

        val all = getAll()
        if (all.isEmpty()) return 0

        val occupied = all.map { it.trigger.trim().lowercase() }.toMutableSet()
        var migrated = 0
        for (entity in all) {
            val current = entity.trigger.trim()
            if (!current.startsWith(cleanOld) || current.length <= cleanOld.length) continue
            val suffix = current.substring(cleanOld.length)
            val candidate = "$cleanNew$suffix"
            val candidateKey = candidate.lowercase()
            if (candidateKey in occupied) continue

            update(entity.copy(trigger = candidate))
            occupied.remove(current.lowercase())
            occupied.add(candidateKey)
            migrated++
        }
        return migrated
    }
}
