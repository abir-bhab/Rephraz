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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray

/**
 * Utility to seed the local Room database with the 32 bundled AI commands from
 * `assets/Rephraz_commands.json` (one trigger per command, no alias anywhere).
 *
 * Uses a process-wide [Mutex] and a persisted seed version marker so seeding and in-place
 * upgrades run once per install/upgrade without racing, resurrecting deleted commands, or
 * overwriting custom commands/snippets.
 */
object DatabaseSeeder {

    private const val TAG = "DatabaseSeeder"
    private const val SEED_FILE = "Rephraz_commands.json"
    internal const val PREFS_NAME = "rephraz_seeder_prefs"
    internal const val KEY_SEED_VERSION = "seed_version"
    internal const val CURRENT_SEED_VERSION = 5

    private const val LEGACY_REWRITE_PROMPT_PREFIX = "Rewrite the text for better readability"

    /**
     * Exact built-in trigger renames for in-place migration of existing phone databases:
     * 12 full-form -> short-form renames (v4) + rewrite -> rephraz (v5).
     */
    val SHORT_TRIGGER_RENAMES: Map<String, String> = linkedMapOf(
        "answer" to "ans",
        "shorten" to "short",
        "friendly" to "frnd",
        "english" to "en",
        "bangla" to "bn",
        "explain" to "why",
        "factcheck" to "fact",
        "keypoints" to "key",
        "brainstorm" to "idea",
        "comment" to "cmt",
        "playful" to "play",
        "optimize" to "opt",
        "rewrite" to "rephraz"
    )

    data class TriggerRenameCollision(
        val oldTrigger: String,
        val targetTrigger: String,
        val existingLabel: String
    ) {
        fun formatSummary(): String =
            "$oldTrigger kept (custom command '$existingLabel' already uses $targetTrigger)"
    }

    data class SeedMigrationOutcome(
        val renamedTriggers: Map<String, String> = emptyMap(),
        val collisions: List<TriggerRenameCollision> = emptyList(),
        val updatedCount: Int = 0,
        val addedCount: Int = 0
    )

    private val seedMutex = Mutex()

    private val _pendingCollisions = MutableStateFlow<List<TriggerRenameCollision>>(emptyList())
    val pendingCollisions: StateFlow<List<TriggerRenameCollision>> = _pendingCollisions.asStateFlow()

    fun dismissCollisions() {
        _pendingCollisions.value = emptyList()
    }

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
        activePrefix: String? = null,
        onTriggerRenamesApplied: ((Map<String, String>) -> Unit)? = null
    ): SeedMigrationOutcome = seedCommandsIfNeeded(
        context = context,
        snippetDao = snippetDao,
        activePrefix = activePrefix,
        onTriggerRenamesApplied = onTriggerRenamesApplied
    )

    suspend fun seedCommandsIfNeeded(
        context: Context,
        snippetDao: SnippetDao,
        activePrefix: String? = null,
        onTriggerRenamesApplied: ((Map<String, String>) -> Unit)? = null
    ): SeedMigrationOutcome {
        return seedMutex.withLock {
            try {
                val appContext = context.applicationContext
                val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val effectivePrefix = resolveActivePrefix(appContext, activePrefix)
                val jsonString = appContext.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
                val outcome = seedCommandsIfNeededFromJson(
                    prefs = prefs,
                    jsonString = jsonString,
                    snippetDao = snippetDao,
                    activePrefix = effectivePrefix,
                    onTriggerRenamesApplied = onTriggerRenamesApplied
                )
                if (outcome.collisions.isNotEmpty()) {
                    _pendingCollisions.value = outcome.collisions
                }
                outcome
            } catch (e: Exception) {
                Log.e(TAG, "Failed to seed/repair commands from $SEED_FILE", e)
                ServiceDiagnostics.log("DB_SEED_ERR", "${e.javaClass.simpleName}: ${e.message}")
                SeedMigrationOutcome()
            }
        }
    }

    internal suspend fun seedCommandsIfNeededFromJson(
        prefs: SharedPreferences,
        jsonString: String,
        snippetDao: SnippetDao,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
        baseCreatedAtMs: Long = System.currentTimeMillis(),
        onTriggerRenamesApplied: ((Map<String, String>) -> Unit)? = null
    ): SeedMigrationOutcome {
        val appliedVersion = runCatching { prefs.getInt(KEY_SEED_VERSION, 0) }.getOrDefault(0)
        val existingCount = snippetDao.count()

        if (appliedVersion >= CURRENT_SEED_VERSION && existingCount > 0) {
            Log.d(TAG, "Commands already seeded at v$appliedVersion ($existingCount rows); skipping.")
            return SeedMigrationOutcome()
        }

        val effectivePrefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val builtInCommands = parseSeedCommandsJson(jsonString, effectivePrefix, baseCreatedAtMs)

        if (existingCount == 0) {
            snippetDao.insertAll(builtInCommands)
            Log.i(TAG, "Freshly seeded ${builtInCommands.size} commands from $SEED_FILE")
            ServiceDiagnostics.log("DB_SEEDED", "fresh=${builtInCommands.size}")
            prefs.edit().putInt(KEY_SEED_VERSION, CURRENT_SEED_VERSION).apply()
            return SeedMigrationOutcome(addedCount = builtInCommands.size)
        }

        // In-place upgrade over existing DB (v1 or v2 -> v3):
        // 1. Rename the 12 old full built-in AI triggers -> short triggers in place (preserving id,
        //    createdAt position, and user body; applying JSON display names).
        // 2. If a short trigger is already taken by a custom command or snippet, NEVER overwrite it;
        //    keep both rows untouched and report the collision.
        // 3. Apply JSON display names (and malformed quote / is_ai repairs) to matched built-in rows.
        // 4. Leave custom commands, static snippets, and History completely untouched. Never resurrect
        //    deleted built-ins (no Restore Defaults).
        val allExisting = snippetDao.getAll()
        val existingByTrigger = LinkedHashMap<String, SnippetEntity>().apply {
            allExisting.forEach { put(it.trigger.trim().lowercase(), it) }
        }
        val occupiedKeys = allExisting.map { it.trigger.trim().lowercase() }.toMutableSet()
        val builtInByTrigger = builtInCommands.associateBy { it.trigger.trim().lowercase() }

        val renamesApplied = LinkedHashMap<String, String>()
        val collisions = mutableListOf<TriggerRenameCollision>()
        val migratedRowIds = HashSet<Long>()
        var updatedCount = 0

        // Step A: In-place rename for the 12 short commands
        for ((oldBare, newBare) in SHORT_TRIGGER_RENAMES) {
            val oldKey = "${effectivePrefix}$oldBare".lowercase()
            val fallbackOldKey = "?$oldBare".lowercase()
            val existing = existingByTrigger[oldKey]
                ?: existingByTrigger[fallbackOldKey]
                ?: continue

            // Only migrate AI command rows; never touch static snippets
            if (!existing.isAi) continue

            val rowPrefix = extractPrefix(existing.trigger, effectivePrefix)
            val targetTrigger = "$rowPrefix$newBare"
            val targetKey = targetTrigger.lowercase()
            val seedTarget = builtInByTrigger["${effectivePrefix}$newBare".lowercase()]

            if (targetKey in occupiedKeys) {
                val occupant = existingByTrigger[targetKey]
                val collision = TriggerRenameCollision(
                    oldTrigger = existing.trigger,
                    targetTrigger = targetTrigger,
                    existingLabel = occupant?.label?.takeIf { it.isNotBlank() } ?: targetTrigger
                )
                collisions.add(collision)
                Log.w(TAG, "Trigger rename collision: ${collision.formatSummary()}")
                ServiceDiagnostics.log(
                    "DB_MIGRATE_COLLISION",
                    "${collision.oldTrigger}->${collision.targetTrigger} taken_by=${collision.existingLabel}"
                )
                continue
            }

            val hasMalformedQuotes = existing.body.startsWith("\"") ||
                existing.body.endsWith("\"") ||
                existing.body.endsWith("..")
            val isLegacyDefaultRewrite = oldBare == "rewrite" && (
                existing.body.trim().startsWith(LEGACY_REWRITE_PROMPT_PREFIX, ignoreCase = true) ||
                    existing.body.isBlank()
                )
            val fixedBody = when {
                isLegacyDefaultRewrite && seedTarget != null -> seedTarget.body
                hasMalformedQuotes -> TriggerEngine.sanitizePrompt(existing.body)
                else -> existing.body
            }
            val nextLabel = seedTarget?.label ?: existing.label

            val updatedRow = existing.copy(
                trigger = targetTrigger,
                body = fixedBody,
                label = nextLabel,
                isAi = true
            )
            snippetDao.update(updatedRow)

            occupiedKeys.remove(existing.trigger.trim().lowercase())
            occupiedKeys.add(targetKey)
            existingByTrigger.remove(existing.trigger.trim().lowercase())
            existingByTrigger[targetKey] = updatedRow
            migratedRowIds.add(updatedRow.id)
            renamesApplied[existing.trigger] = targetTrigger
            updatedCount++
        }

        // Step B: Update JSON names & repair malformed prompts / flipped is_ai on matched built-ins
        val slangTriggerKey = "${effectivePrefix}slang".lowercase()
        val emailTriggerKey = "${effectivePrefix}email".lowercase()
        val minExistingCreatedAt = allExisting.minOfOrNull { it.createdAt } ?: baseCreatedAtMs
        val toInsert = mutableListOf<SnippetEntity>()

        for (builtIn in builtInCommands) {
            val key = builtIn.trigger.trim().lowercase()
            val existing = existingByTrigger[key]
            if (existing != null) {
                if (existing.id in migratedRowIds) continue
                val hasMalformedQuotes = existing.body.startsWith("\"") ||
                    existing.body.endsWith("\"") ||
                    existing.body.endsWith("..")
                val needsAiRepair = builtIn.isAi && !existing.isAi
                val needsNameUpdate = builtIn.isAi && existing.isAi && existing.label != builtIn.label

                if (needsAiRepair || hasMalformedQuotes || needsNameUpdate) {
                    val fixedBody = if (hasMalformedQuotes) {
                        TriggerEngine.sanitizePrompt(existing.body)
                    } else {
                        existing.body
                    }
                    snippetDao.update(
                        existing.copy(
                            isAi = if (needsAiRepair) true else existing.isAi,
                            body = fixedBody,
                            label = if (builtIn.isAi) builtIn.label else existing.label
                        )
                    )
                    updatedCount++
                }
            } else if (appliedVersion < 2 && (key == "?slang" || key == slangTriggerKey)) {
                toInsert.add(builtIn)
            } else if (appliedVersion < 5 && (key == "?email" || key == emailTriggerKey)) {
                toInsert.add(builtIn.copy(createdAt = minExistingCreatedAt - 1L))
            }
        }

        if (toInsert.isNotEmpty()) {
            snippetDao.insertAll(toInsert)
        }

        if (renamesApplied.isNotEmpty()) {
            runCatching { onTriggerRenamesApplied?.invoke(renamesApplied) }
                .onFailure { Log.w(TAG, "Trigger re-key callback failed", it) }
        }

        Log.i(
            TAG,
            "Upgraded DB to v$CURRENT_SEED_VERSION (renamed=${renamesApplied.size}, updated=$updatedCount, added=${toInsert.size}, collisions=${collisions.size})"
        )
        if (updatedCount > 0 || toInsert.isNotEmpty() || collisions.isNotEmpty()) {
            ServiceDiagnostics.log(
                "DB_REPAIRED",
                "renamed=${renamesApplied.size} updated=$updatedCount added=${toInsert.size} collisions=${collisions.size}"
            )
        }

        prefs.edit().putInt(KEY_SEED_VERSION, CURRENT_SEED_VERSION).apply()
        return SeedMigrationOutcome(
            renamedTriggers = renamesApplied,
            collisions = collisions,
            updatedCount = updatedCount,
            addedCount = toInsert.size
        )
    }

    private fun extractPrefix(trigger: String, fallbackPrefix: String): String {
        val trimmed = trigger.trim()
        val prefixChars = trimmed.takeWhile { !it.isLetterOrDigit() }
        return prefixChars.ifEmpty { fallbackPrefix }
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

            // "name" in the JSON wins (fallback to "label" for older fixtures, then title-cased trigger)
            val explicitName = when {
                obj.has("name") && !obj.isNull("name") -> obj.optString("name", "").trim()
                obj.has("label") && !obj.isNull("label") -> obj.optString("label", "").trim()
                else -> ""
            }
            val cleanName = explicitName.ifEmpty {
                core.replaceFirstChar {
                    if (it.isLowerCase()) it.titlecase() else it.toString()
                }
            }

            // Strictly descending timestamps so ORDER BY created_at DESC, id ASC displays commands
            // in the exact locked file order defined in Rephraz_commands.json.
            builtInCommands.add(
                SnippetEntity(
                    trigger = trigger,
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
        val missing = builtInCommands.filter { builtIn ->
            builtIn.trigger.trim().lowercase() !in existingByTrigger
        }
        if (missing.isNotEmpty()) {
            snippetDao.insertAll(missing)
        }
        return missing.size
    }
}
