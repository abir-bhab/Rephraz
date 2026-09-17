// app/src/main/java/com/swiftslate/data/local/AppDatabase.kt
package com.swiftslate.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import com.swiftslate.data.local.dao.BlacklistDao
import com.swiftslate.data.local.dao.SnippetDao
import com.swiftslate.data.local.entity.BlacklistEntity
import com.swiftslate.data.local.entity.SnippetEntity

/**
 * Room database for SwiftSlate.
 *
 * Contains two tables:
 * - snippets: User-defined trigger → replacement text mappings
 * - blacklist: Package names where the service should be disabled
 *
 * Database is created as a singleton via the companion object to prevent
 * multiple instances from opening concurrent connections to SQLite.
 */
@Database(
    entities = [
        SnippetEntity::class,
        BlacklistEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun snippetDao(): SnippetDao
    abstract fun blacklistDao(): BlacklistDao

    companion object {
        private const val DATABASE_NAME = "textfix.db"

        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * Returns the singleton database instance.
         *
         * Uses double-checked locking to ensure thread safety during
         * lazy initialization from any thread (UI, service, or coroutine).
         *
         * fallbackToDestructiveMigration is intentionally NOT used —
         * future schema migrations should be handled explicitly with
         * Migration objects to preserve user data.
         */
        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        private fun buildDatabase(context: Context): AppDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                AppDatabase::class.java,
                DATABASE_NAME
            )
                // WAL mode is enabled by default in Room, which provides
                // better concurrent read performance — critical since the
                // AccessibilityService reads while the UI thread may write.
                .build()
        }
    }
}
