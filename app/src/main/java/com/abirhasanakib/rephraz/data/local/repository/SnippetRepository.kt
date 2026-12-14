// app/src/main/java/com/abirhasanakib/rephraz/data/local/repository/SnippetRepository.kt
package com.abirhasanakib.rephraz.data.local.repository

import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.engine.ModelPreferences
import kotlinx.coroutines.flow.Flow

/**
 * Repository layer for snippet & AI command operations.
 * Guarantees blank aliases are always persisted as NULL (never empty string).
 */
class SnippetRepository(private val snippetDao: SnippetDao) {

    val allSnippets: Flow<List<SnippetEntity>> = snippetDao.observeAll()

    suspend fun getAllOnce(): List<SnippetEntity> = snippetDao.getAll()

    suspend fun getAllSnippets(): List<SnippetEntity> = snippetDao.getAll()

    suspend fun findByTrigger(trigger: String): SnippetEntity? =
        snippetDao.findByTrigger(trigger)

    suspend fun findByTriggerOrAlias(trigger: String): SnippetEntity? =
        snippetDao.findByTriggerOrAlias(trigger)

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
            ?: snippetDao.findByTriggerOrAlias(clean)
    }

    suspend fun migrateTriggerPrefix(oldPrefix: String, newPrefix: String): Int =
        snippetDao.migrateTriggerPrefix(oldPrefix, newPrefix)

    suspend fun triggerExists(trigger: String): Boolean =
        snippetDao.triggerExists(trigger)

    suspend fun count(): Int = snippetDao.count()

    suspend fun insert(snippet: SnippetEntity): Long =
        snippetDao.insert(snippet.copy(alias = SnippetEntity.sanitizeAlias(snippet.alias)))

    suspend fun insertAll(snippets: List<SnippetEntity>) =
        snippetDao.insertAll(
            snippets.map { it.copy(alias = SnippetEntity.sanitizeAlias(it.alias)) }
        )

    suspend fun update(snippet: SnippetEntity) =
        snippetDao.update(snippet.copy(alias = SnippetEntity.sanitizeAlias(snippet.alias)))

    suspend fun delete(snippet: SnippetEntity) =
        snippetDao.delete(snippet)

    suspend fun deleteById(id: Long) =
        snippetDao.deleteById(id)

    fun search(query: String): Flow<List<SnippetEntity>> =
        snippetDao.search(query)
}
