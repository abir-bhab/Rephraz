// app/src/main/java/com/abirhasanakib/fixpop/data/local/DatabaseSeeder.kt
package com.abirhasanakib.fixpop.data.local

import android.content.Context
import android.util.Log
import com.abirhasanakib.fixpop.data.local.dao.SnippetDao
import com.abirhasanakib.fixpop.data.local.entity.SnippetEntity
import com.abirhasanakib.fixpop.service.ServiceDiagnostics
import com.abirhasanakib.fixpop.service.TriggerEngine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/**
 * Utility to seed the local Room database with pre-configured AI triggers and commands
 * from FixPop_commands.json in the assets directory.
 *
 * Uses a process-wide [Mutex] and a persisted schema/seed version marker so seeding runs
 * once per install/upgrade without racing or re-inserting commands the user intentionally deleted.
 * On upgrade from legacy builds, repairs any built-in AI commands whose `is_ai` column was
 * erroneously saved as `false` or whose prompt had stray quote characters.
 */
object DatabaseSeeder {

    private const val TAG = "DatabaseSeeder"
    private const val SEED_FILE = "FixPop_commands.json"
    private const val PREFS_NAME = "fixpop_seeder_prefs"
    private const val KEY_SEED_VERSION = "seed_version"
    private const val CURRENT_SEED_VERSION = 2

    private val seedMutex = Mutex()

    /**
     * Backward-compatible entry point that delegates to [seedCommandsIfNeeded].
     */
    suspend fun seedCommandsIfEmpty(context: Context, snippetDao: SnippetDao) {
        seedCommandsIfNeeded(context, snippetDao)
    }

    /**
     * Seeds default commands on first run and performs a one-time repair on legacy upgrades.
     */
    suspend fun seedCommandsIfNeeded(context: Context, snippetDao: SnippetDao) {
        seedMutex.withLock {
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val appliedVersion = prefs.getInt(KEY_SEED_VERSION, 0)
                val existingCount = snippetDao.count()

                if (appliedVersion >= CURRENT_SEED_VERSION && existingCount > 0) {
                    Log.d(TAG, "Commands already seeded at v$appliedVersion ($existingCount rows); skipping.")
                    return
                }

                val jsonString = appContext.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
                val builtInCommands = parseSeedCommandsJson(jsonString)

                if (existingCount == 0) {
                    snippetDao.insertAll(builtInCommands)
                    Log.i(TAG, "Freshly seeded ${builtInCommands.size} commands from $SEED_FILE")
                    ServiceDiagnostics.log("DB_SEEDED", "fresh=${builtInCommands.size}")
                } else {
                    // Upgrade from legacy DB: repair any built-in AI triggers that were flipped to
                    // is_ai = 0 or still hold stray JSON quotes, and insert newly added defaults
                    // such as ?slang without reviving triggers the user intentionally removed.
                    val existingByTrigger = snippetDao.getAll().associateBy { it.trigger.trim().lowercase() }
                    var repairedCount = 0
                    val toInsert = mutableListOf<SnippetEntity>()

                    for (builtIn in builtInCommands) {
                        val key = builtIn.trigger.trim().lowercase()
                        val existing = existingByTrigger[key]
                        if (existing != null) {
                            val hasMalformedQuotes = existing.body.startsWith("\"") ||
                                existing.body.endsWith("\"") ||
                                existing.body.endsWith("..")
                            val needsAiRepair = builtIn.isAi && !existing.isAi
                            if (needsAiRepair || hasMalformedQuotes) {
                                val fixedBody = if (hasMalformedQuotes) {
                                    TriggerEngine.sanitizePrompt(existing.body)
                                } else {
                                    existing.body
                                }
                                snippetDao.update(
                                    existing.copy(
                                        isAi = true,
                                        body = fixedBody
                                    )
                                )
                                repairedCount++
                            }
                        } else if (appliedVersion < CURRENT_SEED_VERSION && key == "?slang") {
                            toInsert.add(builtIn)
                        }
                    }

                    if (toInsert.isNotEmpty()) {
                        snippetDao.insertAll(toInsert)
                    }
                    Log.i(TAG, "Upgraded DB to v$CURRENT_SEED_VERSION (repaired=$repairedCount, added=${toInsert.size})")
                    if (repairedCount > 0 || toInsert.isNotEmpty()) {
                        ServiceDiagnostics.log("DB_REPAIRED", "repaired=$repairedCount added=${toInsert.size}")
                    }
                }

                prefs.edit().putInt(KEY_SEED_VERSION, CURRENT_SEED_VERSION).apply()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to seed/repair commands from $SEED_FILE", e)
                ServiceDiagnostics.log("DB_SEED_ERR", "${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    /**
     * Explicit user-triggered restore of missing built-in/default commands from [SEED_FILE].
     * Re-inserts any default commands the user previously deleted WITHOUT modifying or removing
     * the user's custom commands, snippets, or API keys.
     *
     * @return number of built-in default commands restored.
     */
    suspend fun restoreDefaultCommands(context: Context, snippetDao: SnippetDao): Int {
        return seedMutex.withLock {
            val appContext = context.applicationContext
            val jsonString = appContext.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
            val restored = restoreDefaultCommandsFromJson(jsonString, snippetDao)
            if (restored > 0) {
                ServiceDiagnostics.log("DB_RESTORED", "restored=$restored")
            }
            restored
        }
    }

    internal fun parseSeedCommandsJson(jsonString: String): List<SnippetEntity> {
        val jsonArray = JSONArray(jsonString)
        val builtInCommands = mutableListOf<SnippetEntity>()
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val trigger = obj.getString("trigger").trim()
            val prompt = TriggerEngine.sanitizePrompt(obj.getString("prompt"))
            val type = obj.optString("type", "AI")
            val isAi = type.equals("AI", ignoreCase = true)

            val cleanName = trigger.trimStart('?', '/').replaceFirstChar {
                if (it.isLowerCase()) it.titlecase() else it.toString()
            }

            builtInCommands.add(
                SnippetEntity(
                    trigger = trigger,
                    body = prompt,
                    label = cleanName,
                    isAi = isAi
                )
            )
        }
        return builtInCommands
    }

    internal suspend fun restoreDefaultCommandsFromJson(
        jsonString: String,
        snippetDao: SnippetDao
    ): Int {
        val builtInCommands = parseSeedCommandsJson(jsonString)
        val existingByTrigger = snippetDao.getAll().associateBy { it.trigger.trim().lowercase() }
        val missing = builtInCommands.filter { builtIn ->
            builtIn.trigger.trim().lowercase() !in existingByTrigger
        }
        if (missing.isNotEmpty()) {
            snippetDao.insertAll(missing)
        }
        return missing.size
    }
}
