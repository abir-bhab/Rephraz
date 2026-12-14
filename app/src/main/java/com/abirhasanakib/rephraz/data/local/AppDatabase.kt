// app/src/main/java/com/abirhasanakib/rephraz/data/local/AppDatabase.kt
package com.abirhasanakib.rephraz.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.abirhasanakib.rephraz.data.local.dao.BlacklistDao
import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.BlacklistEntity
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Room database for Rephraz.
 *
 * Contains two tables:
 * - snippets: User-defined trigger (+ optional short alias) → replacement text / AI prompt mappings
 * - blacklist: Package names where the service should be disabled
 *
 * Migration safety (Item 19):
 * - Destructive fallback is strictly forbidden so upgrades can never silently wipe user data.
 * - Schema JSON is exported under `app/schemas/` so future schema bumps are tested against
 *   real historical schemas.
 * - Every version bump MUST append an explicit [Migration] to [MIGRATIONS].
 */
@Database(
    entities = [
        SnippetEntity::class,
        BlacklistEntity::class
    ],
    version = 2,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun snippetDao(): SnippetDao
    abstract fun blacklistDao(): BlacklistDao

    companion object {
        private const val TAG = "AppDatabase"
        internal const val DATABASE_NAME = "rephraz.db"

        /**
         * Explicit v1 -> v2 migration adding nullable `alias` column and exact Room unique index
         * `index_snippets_alias` on `snippets(alias)`. Preserves all existing rows untouched.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `snippets` ADD COLUMN `alias` TEXT")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_snippets_alias` ON `snippets` (`alias`)"
                )
            }
        }

        /**
         * Explicit Room schema migrations registered with [AppDatabase].
         */
        val MIGRATIONS: Array<Migration> = arrayOf(MIGRATION_1_2)

        @Volatile
        private var INSTANCE: AppDatabase? = null

        /**
         * Returns the singleton database instance.
         */
        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context).also { INSTANCE = it }
            }
        }

        internal fun createDatabaseBuilder(
            context: Context,
            databaseName: String = DATABASE_NAME
        ): Builder<AppDatabase> = Room.databaseBuilder(
            context.applicationContext,
            AppDatabase::class.java,
            databaseName
        ).addMigrations(*MIGRATIONS)

        private fun buildDatabase(context: Context): AppDatabase {
            val appContext = context.applicationContext
            return createDatabaseBuilder(appContext)
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                DatabaseSeeder.seedCommandsIfNeeded(appContext, getInstance(appContext).snippetDao())
                            } catch (e: Exception) {
                                Log.e(TAG, "Error seeding on database create", e)
                            }
                        }
                    }
                })
                .build()
        }
    }
}
