// app/src/main/java/com/swiftslate/data/local/AppDatabase.kt
package com.swiftslate.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.swiftslate.data.local.dao.BlacklistDao
import com.swiftslate.data.local.dao.SnippetDao
import com.swiftslate.data.local.entity.BlacklistEntity
import com.swiftslate.data.local.entity.SnippetEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Room database for TextFix.
 *
 * Contains two tables:
 * - snippets: User-defined trigger → replacement text / AI prompt mappings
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
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun snippetDao(): SnippetDao
    abstract fun blacklistDao(): BlacklistDao

    companion object {
        private const val TAG = "AppDatabase"
        private const val DATABASE_NAME = "textfix.db"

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

        private fun buildDatabase(context: Context): AppDatabase {
            val appContext = context.applicationContext
            return Room.databaseBuilder(
                appContext,
                AppDatabase::class.java,
                DATABASE_NAME
            )
                .fallbackToDestructiveMigration()
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                DatabaseSeeder.seedCommandsIfEmpty(appContext, getInstance(appContext).snippetDao())
                            } catch (e: Exception) {
                                Log.e(TAG, "Error seeding on database create", e)
                            }
                        }
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        CoroutineScope(Dispatchers.IO).launch {
                            try {
                                DatabaseSeeder.seedCommandsIfEmpty(appContext, getInstance(appContext).snippetDao())
                            } catch (e: Exception) {
                                Log.e(TAG, "Error seeding on database open", e)
                            }
                        }
                    }
                })
                .build()
        }
    }
}
