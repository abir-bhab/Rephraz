// app/src/main/java/com/abirhasanakib/rephraz/data/local/dao/BlacklistDao.kt
package com.abirhasanakib.rephraz.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.abirhasanakib.rephraz.data.local.entity.BlacklistEntity
import kotlinx.coroutines.flow.Flow

/**
 * Data Access Object for the blacklist table.
 *
 * The AccessibilityService checks blacklist membership on every event,
 * so the hot-path query (isBlacklisted) must be fast — the unique index
 * on package_name ensures O(1) lookups.
 */
@Dao
interface BlacklistDao {

    /**
     * Observe all blacklisted packages. Used by the Blacklist Manager UI
     * for reactive updates when the user toggles apps.
     */
    @Query("SELECT * FROM blacklist ORDER BY app_label ASC")
    fun observeAll(): Flow<List<BlacklistEntity>>

    /**
     * One-shot fetch of all blacklisted package names.
     * Used during service initialization to pre-populate the in-memory
     * blacklist set for O(1) hot-path checks without DB round-trips.
     */
    @Query("SELECT package_name FROM blacklist")
    suspend fun getAllPackageNames(): List<String>

    /**
     * Check if a specific package is blacklisted.
     * Fallback query when the in-memory set hasn't been initialized yet.
     */
    @Query("SELECT COUNT(*) > 0 FROM blacklist WHERE package_name = :packageName")
    suspend fun isBlacklisted(packageName: String): Boolean

    /**
     * Add a package to the blacklist. REPLACE on conflict handles the edge case
     * where the user re-blacklists a package that was already in the table
     * (e.g., after reinstalling the app).
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: BlacklistEntity): Long

    /**
     * Remove a package from the blacklist by package name.
     * Called when the user un-toggles an app in the Blacklist Manager.
     */
    @Query("DELETE FROM blacklist WHERE package_name = :packageName")
    suspend fun removeByPackageName(packageName: String)

    /**
     * Bulk insert for initial setup or import scenarios.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<BlacklistEntity>)
}
