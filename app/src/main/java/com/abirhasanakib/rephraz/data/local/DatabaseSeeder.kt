// app/src/main/java/com/abirhasanakib/rephraz/data/local/DatabaseSeeder.kt
package com.abirhasanakib.rephraz.data.local

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.abirhasanakib.rephraz.data.local.dao.SnippetDao
import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.service.ServiceDiagnostics
import com.abirhasanakib.rephraz.service.TriggerEngine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/**
 * Utility to seed the local Room database with the 32 bundled AI commands (including the 12
 * short-form aliases) from `assets/Rephraz_commands.json`.
 *
 * Uses a process-wide [Mutex] and a persisted seed version marker so seeding runs once per
 * install/upgrade without racing or resurrecting commands the user intentionally deleted.
 */
object DatabaseSeeder {

    private const val TAG = "DatabaseSeeder"
    private const val SEED_FILE = "Rephraz_commands.json"
    internal const val PREFS_NAME = "rephraz_seeder_prefs"
    internal const val KEY_SEED_VERSION = "seed_version"
    internal const val CURRENT_SEED_VERSION = 3

    private val seedMutex = Mutex()

    private fun resolveActivePrefix(context: Context, explicitPrefix: String?): String {
        val fromExplicit = explicitPrefix?.let { ModelPreferences.sanitizeTriggerPrefix(it) }
        if (fromExplicit != null) return fromExplicit
        val saved = runCatching {
            context.applicationContext
                .getSharedPreferences(ModelPreferences.PREFS_NAME, Context.MODE_PRIVATE)
                .getString(ModelPreferences.KEY_TRIGGER_PREFIX, null)
        }.getOrNull()
        return ModelPreferences.sanitizeTriggerPrefix(saved) ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
    }

    suspend fun seedCommandsIfEmpty(
        context: Context,
        snippetDao: SnippetDao,
        activePrefix: String? = null
    ) {
        seedCommandsIfNeeded(context, snippetDao, activePrefix)
    }

    suspend fun seedCommandsIfNeeded(
        context: Context,
        snippetDao: SnippetDao,
        activePrefix: String? = null
    ) {
        seedMutex.withLock {
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val effectivePrefix = resolveActivePrefix(appContext, activePrefix)
                val jsonString = appContext.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
                seedCommandsIfNeededFromJson(
                    prefs = prefs,
                    jsonString = jsonString,
                    snippetDao = snippetDao,
                    activePrefix = effectivePrefix
                )
            } catch (e: Exception) {
                Log.e(TAG, "Failed to seed/repair commands from $SEED_FILE", e)
                ServiceDiagnostics.log("DB_SEED_ERR", "${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    internal suspend fun seedCommandsIfNeededFromJson(
        prefs: SharedPreferences,
        jsonString: String,
        snippetDao: SnippetDao,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
        baseCreatedAtMs: Long = System.currentTimeMillis()
    ) {
        val appliedVersion = runCatching { prefs.getInt(KEY_SEED_VERSION, 0) }.getOrDefault(0)
        val existingCount = snippetDao.count()

        if (appliedVersion >= CURRENT_SEED_VERSION && existingCount > 0) {
            Log.d(TAG, "Commands already seeded at v$appliedVersion ($existingCount rows); skipping.")
            return
        }

        val effectivePrefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val builtInCommands = parseSeedCommandsJson(jsonString, effectivePrefix, baseCreatedAtMs)

        if (existingCount == 0) {
            snippetDao.insertAll(builtInCommands)
            Log.i(TAG, "Freshly seeded ${builtInCommands.size} commands from $SEED_FILE")
            ServiceDiagnostics.log("DB_SEEDED", "fresh=${builtInCommands.size}")
        } else {
            // Upgrade over existing DB:
            // - Repair malformed legacy prompts or accidentally flipped is_ai = 0
            // - Backfill the 12 official short aliases onto matching existing rows (without colliding
            //   and without resurrecting commands the user previously deleted)
            val allExisting = snippetDao.getAll()
            val existingByTrigger = allExisting.associateBy { it.trigger.trim().lowercase() }
            val occupiedKeys = mutableSetOf<String>().apply {
                allExisting.forEach { row ->
                    add(row.trigger.trim().lowercase())
                    SnippetEntity.sanitizeAlias(row.alias)?.lowercase()?.let { add(it) }
                }
            }
            val slangTriggerKey = "${effectivePrefix}slang".lowercase()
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
                    val sanitizedExistingAlias = SnippetEntity.sanitizeAlias(existing.alias)
                    val targetAlias = builtIn.alias
                    val canBackfillAlias = sanitizedExistingAlias == null &&
                        targetAlias != null &&
                        targetAlias.lowercase() !in occupiedKeys
                    val nextAlias = if (canBackfillAlias) targetAlias else sanitizedExistingAlias
                    val needsAliasUpdate = nextAlias != existing.alias

                    if (needsAiRepair || hasMalformedQuotes || needsAliasUpdate) {
                        val fixedBody = if (hasMalformedQuotes) {
                            TriggerEngine.sanitizePrompt(existing.body)
                        } else {
                            existing.body
                        }
                        snippetDao.update(
                            existing.copy(
                                isAi = if (needsAiRepair) true else existing.isAi,
                                body = fixedBody,
                                alias = nextAlias
                            )
                        )
                        if (canBackfillAlias && targetAlias != null) {
                            occupiedKeys.add(targetAlias.lowercase())
                        }
                        repairedCount++
                    }
                } else if (appliedVersion < 2 && (key == "?slang" || key == slangTriggerKey)) {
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
    }

    suspend fun restoreDefaultCommands(
        context: Context,
        snippetDao: SnippetDao,
        activePrefix: String? = null
    ): Int {
        return seedMutex.withLock {
            val appContext = context.applicationContext
            val effectivePrefix = resolveActivePrefix(appContext, activePrefix)
            val jsonString = appContext.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
            val restored = restoreDefaultCommandsFromJson(jsonString, snippetDao, effectivePrefix)
            if (restored > 0) {
                ServiceDiagnostics.log("DB_RESTORED", "restored=$restored")
            }
            restored
        }
    }

    internal fun parseSeedCommandsJson(
        jsonString: String,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
        baseCreatedAtMs: Long = System.currentTimeMillis()
    ): List<SnippetEntity> {
        val prefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val jsonArray = JSONArray(jsonString)
        val builtInCommands = mutableListOf<SnippetEntity>()
        for (i in 0 until jsonArray.length()) {
            val obj = jsonArray.getJSONObject(i)
            val rawTrigger = obj.getString("trigger").trim()
            val prompt = TriggerEngine.sanitizePrompt(obj.getString("prompt"))
            val type = obj.optString("type", "AI")
            val isAi = type.equals("AI", ignoreCase = true)

            val core = rawTrigger.trimStart('?', '/')
            val trigger = if (prefix == ModelPreferences.DEFAULT_TRIGGER_PREFIX) {
                rawTrigger
            } else {
                "$prefix$core"
            }

            val rawAlias = if (obj.has("alias") && !obj.isNull("alias")) {
                SnippetEntity.sanitizeAlias(obj.optString("alias", ""))
            } else {
                null
            }
            val alias = rawAlias?.let {
                val aliasCore = it.trimStart('?', '/')
                if (aliasCore.isEmpty()) null
                else if (prefix == ModelPreferences.DEFAULT_TRIGGER_PREFIX) it
                else "$prefix$aliasCore"
            }

            val explicitLabel = if (obj.has("label") && !obj.isNull("label")) {
                obj.optString("label", "").trim()
            } else {
                ""
            }
            val cleanName = explicitLabel.ifEmpty {
                core.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase() else it.toString()
                }
            }

            // Strictly descending timestamps so ORDER BY created_at DESC displays commands
            // in the exact locked file order defined in Rephraz_commands.json.
            builtInCommands.add(
                SnippetEntity(
                    trigger = trigger,
                    alias = alias,
                    body = prompt,
                    label = cleanName,
                    isAi = isAi,
                    createdAt = baseCreatedAtMs - i
                )
            )
        }
        return builtInCommands
    }

    internal suspend fun restoreDefaultCommandsFromJson(
        jsonString: String,
        snippetDao: SnippetDao,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
        baseCreatedAtMs: Long = System.currentTimeMillis()
    ): Int {
        val builtInCommands = parseSeedCommandsJson(jsonString, activePrefix, baseCreatedAtMs)
        val existingRows = snippetDao.getAll()
        val existingByTrigger = existingRows.associateBy { it.trigger.trim().lowercase() }
        val occupiedKeys = mutableSetOf<String>().apply {
            existingRows.forEach { row ->
                add(row.trigger.trim().lowercase())
                SnippetEntity.sanitizeAlias(row.alias)?.lowercase()?.let { add(it) }
            }
        }
        val missing = builtInCommands.filter { builtIn ->
            builtIn.trigger.trim().lowercase() !in existingByTrigger
        }.map { builtIn ->
            val safeAlias = builtIn.alias?.takeIf { it.lowercase() !in occupiedKeys }
            if (safeAlias != null) occupiedKeys.add(safeAlias.lowercase())
            builtIn.copy(alias = safeAlias)
        }
        if (missing.isNotEmpty()) {
            snippetDao.insertAll(missing)
        }
        return missing.size
    }
}
