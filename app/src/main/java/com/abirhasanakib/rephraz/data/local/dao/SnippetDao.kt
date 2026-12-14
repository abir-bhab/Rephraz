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
 */
@Dao
interface SnippetDao {

    @Query("SELECT * FROM snippets ORDER BY created_at DESC, id ASC")
    fun observeAll(): Flow<List<SnippetEntity>>

    @Query("SELECT * FROM snippets ORDER BY created_at DESC, id ASC")
    suspend fun getAll(): List<SnippetEntity>

    @Query("SELECT * FROM snippets WHERE trigger = :trigger LIMIT 1")
    suspend fun findByTrigger(trigger: String): SnippetEntity?

    @Query(
        "SELECT * FROM snippets WHERE " +
            "LOWER(trigger) = LOWER(:t1) OR LOWER(trigger) = LOWER(:t2) OR " +
            "LOWER(trigger) = LOWER(:t3) OR LOWER(trigger) = LOWER(:t4) " +
            "LIMIT 1"
    )
    suspend fun findMatchingTrigger(t1: String, t2: String, t3: String, t4: String): SnippetEntity?

    @Query("SELECT COUNT(*) FROM snippets WHERE trigger = :trigger")
    suspend fun triggerExists(trigger: String): Boolean

    @Query("SELECT COUNT(*) FROM snippets")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(snippet: SnippetEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(snippets: List<SnippetEntity>)

    @Update
    suspend fun update(snippet: SnippetEntity)

    @Delete
    suspend fun delete(snippet: SnippetEntity)

    @Query("DELETE FROM snippets WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query(
        "SELECT * FROM snippets WHERE " +
            "trigger LIKE '%' || :query || '%' OR " +
            "label LIKE '%' || :query || '%' " +
            "ORDER BY created_at DESC"
    )
    fun search(query: String): Flow<List<SnippetEntity>>

    /**
     * Atomically migrate all stored triggers starting with [oldPrefix] to [newPrefix].
     * Avoids collisions across the `trigger` column (case-insensitive).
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

        val occupiedTriggers = all.map { it.trigger.trim().lowercase() }.toMutableSet()
        var migrated = 0

        for (entity in all) {
            val currentTrigger = entity.trigger.trim()
            if (currentTrigger.startsWith(cleanOld) && currentTrigger.length > cleanOld.length) {
                val suffix = currentTrigger.substring(cleanOld.length)
                val candidate = "$cleanNew$suffix"
                val candidateKey = candidate.lowercase()
                if (candidateKey !in occupiedTriggers) {
                    occupiedTriggers.remove(currentTrigger.lowercase())
                    occupiedTriggers.add(candidateKey)
                    update(entity.copy(trigger = candidate))
                    migrated++
                }
            }
        }
        return migrated
    }
}
