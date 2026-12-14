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

    @Query("SELECT * FROM snippets WHERE trigger = :trigger OR alias = :trigger LIMIT 1")
    suspend fun findByTriggerOrAlias(trigger: String): SnippetEntity?

    @Query(
        "SELECT * FROM snippets WHERE " +
            "LOWER(trigger) = LOWER(:t1) OR LOWER(trigger) = LOWER(:t2) OR " +
            "LOWER(trigger) = LOWER(:t3) OR LOWER(trigger) = LOWER(:t4) OR " +
            "LOWER(alias) = LOWER(:t1) OR LOWER(alias) = LOWER(:t2) OR " +
            "LOWER(alias) = LOWER(:t3) OR LOWER(alias) = LOWER(:t4) " +
            "LIMIT 1"
    )
    suspend fun findMatchingTrigger(t1: String, t2: String, t3: String, t4: String): SnippetEntity?

    @Query("SELECT COUNT(*) FROM snippets WHERE trigger = :trigger OR alias = :trigger")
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
            "alias LIKE '%' || :query || '%' OR " +
            "label LIKE '%' || :query || '%' " +
            "ORDER BY created_at DESC"
    )
    fun search(query: String): Flow<List<SnippetEntity>>

    /**
     * Atomically migrate all stored triggers AND aliases starting with [oldPrefix] to [newPrefix].
     * Avoids collisions across both `trigger` and `alias` columns (case-insensitive) and ensures
     * blank aliases are always stored as NULL.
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
        val occupiedAliases = all.mapNotNull { SnippetEntity.sanitizeAlias(it.alias)?.lowercase() }.toMutableSet()
        var migrated = 0

        for (entity in all) {
            val currentTrigger = entity.trigger.trim()
            var nextTrigger = currentTrigger
            if (currentTrigger.startsWith(cleanOld) && currentTrigger.length > cleanOld.length) {
                val suffix = currentTrigger.substring(cleanOld.length)
                val candidate = "$cleanNew$suffix"
                val candidateKey = candidate.lowercase()
                if (candidateKey !in occupiedTriggers && candidateKey !in occupiedAliases) {
                    occupiedTriggers.remove(currentTrigger.lowercase())
                    occupiedTriggers.add(candidateKey)
                    nextTrigger = candidate
                }
            }

            val currentAlias = SnippetEntity.sanitizeAlias(entity.alias)
            var nextAlias = currentAlias
            if (currentAlias != null && currentAlias.startsWith(cleanOld) && currentAlias.length > cleanOld.length) {
                val suffix = currentAlias.substring(cleanOld.length)
                val candidate = "$cleanNew$suffix"
                val candidateKey = candidate.lowercase()
                if (candidateKey !in occupiedAliases && candidateKey !in occupiedTriggers) {
                    occupiedAliases.remove(currentAlias.lowercase())
                    occupiedAliases.add(candidateKey)
                    nextAlias = candidate
                }
            }

            if (nextTrigger != entity.trigger || nextAlias != entity.alias) {
                update(entity.copy(trigger = nextTrigger, alias = nextAlias))
                migrated++
            }
        }
        return migrated
    }
}
