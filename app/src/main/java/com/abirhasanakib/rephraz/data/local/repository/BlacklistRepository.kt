// app/src/main/java/com/abirhasanakib/rephraz/data/local/repository/BlacklistRepository.kt
package com.abirhasanakib.rephraz.data.local.repository

import com.abirhasanakib.rephraz.data.local.dao.BlacklistDao
import com.abirhasanakib.rephraz.data.local.entity.BlacklistEntity
import kotlinx.coroutines.flow.Flow

/**
 * Repository layer for blacklist operations.
 *
 * Provides a clean API for the ViewModel and AccessibilityService to
 * manage the set of packages where Rephraz should be disabled.
 */
class BlacklistRepository(private val blacklistDao: BlacklistDao) {

    /**
     * Reactive stream of all blacklisted entries, ordered alphabetically by app label.
     * Compose UI collects this as State for the Blacklist Manager screen.
     */
    val allBlacklisted: Flow<List<BlacklistEntity>> = blacklistDao.observeAll()

    /**
     * One-shot fetch of all blacklisted package names.
     * Used during TextReplaceService initialization to build the in-memory
     * HashSet for O(1) hot-path membership checks.
     */
    suspend fun getAllPackageNames(): List<String> =
        blacklistDao.getAllPackageNames()

    /**
     * Check if a package is blacklisted (fallback DB query).
     */
    suspend fun isBlacklisted(packageName: String): Boolean =
        blacklistDao.isBlacklisted(packageName)

    /**
     * Add a package to the blacklist.
     * @param packageName the fully qualified package name
     * @param appLabel the display name cached at blacklist time
     */
    suspend fun add(packageName: String, appLabel: String): Long =
        blacklistDao.insert(
            BlacklistEntity(packageName = packageName, appLabel = appLabel)
        )

    /**
     * Remove a package from the blacklist.
     */
    suspend fun remove(packageName: String) =
        blacklistDao.removeByPackageName(packageName)
}
