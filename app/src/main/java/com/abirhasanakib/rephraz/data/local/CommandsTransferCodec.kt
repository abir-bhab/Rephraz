// app/src/main/java/com/abirhasanakib/rephraz/data/local/CommandsTransferCodec.kt
package com.abirhasanakib.rephraz.data.local

import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.engine.ModelPreferences
import com.abirhasanakib.rephraz.service.TriggerEngine
import com.abirhasanakib.rephraz.service.TriggerSimilarityChecker
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin JSON codec and strict schema validator for exporting and importing
 * Rephraz commands & snippets (`Rephraz-commands.json`).
 *
 * Schema v2 adds optional `alias` field while remaining fully backwards-compatible with v1 files.
 * Security & privacy guarantee:
 * - Exports ONLY commands and static snippets (`trigger`, optional `alias`, `body`, `label`, `isAi`).
 * - NEVER reads, writes, or accepts API keys or provider credentials.
 * - Import also accepts legacy `FixPop-commands.json` exports (`"app": "FixPop"`).
 */
object CommandsTransferCodec {

    const val EXPORT_FILENAME = "Rephraz-commands.json"
    const val HELPER_TEXT = "Export or import your own commands as a JSON file."
    const val INVALID_FILE_ERROR = "This is not a valid Rephraz commands file."

    const val APP_ID = "Rephraz"
    const val LEGACY_APP_ID = "FixPop"
    const val SCHEMA_VERSION = 2

    private val ACCEPTED_APP_IDS = setOf(APP_ID, LEGACY_APP_ID)
    private val ACCEPTED_SCHEMA_VERSIONS = setOf(1, 2)
    private val ALLOWED_ROOT_KEYS = setOf("app", "version", "commands")
    private val ALLOWED_ITEM_KEYS = setOf("trigger", "alias", "body", "label", "isAi")
    private val VALID_TRIGGER_BODY_REGEX = Regex("^[a-zA-Z0-9_:\\-]+$")

    sealed class ParseResult {
        data class Valid(val commands: List<SnippetEntity>) : ParseResult()
        data class Invalid(val errorMessage: String = INVALID_FILE_ERROR) : ParseResult()
    }

    data class ImportSimilarityWarning(
        val importedTrigger: String,
        val similarToTrigger: String
    )

    sealed class ImportOutcome {
        data class Success(
            val addedCount: Int,
            val updatedCount: Int = 0,
            val skippedDuplicates: List<String> = emptyList(),
            val similarWarnings: List<ImportSimilarityWarning> = emptyList()
        ) : ImportOutcome() {
            val totalCount: Int get() = addedCount + updatedCount
        }
        data class Invalid(val errorMessage: String = INVALID_FILE_ERROR) : ImportOutcome()
    }

    fun validateTrigger(
        rawTrigger: String,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX
    ): String? {
        val trigger = rawTrigger.trim()
        if (trigger.isEmpty()) return "Trigger is required"
        val prefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val matchedPrefix = when {
            trigger.startsWith(prefix) -> prefix
            prefix == ModelPreferences.DEFAULT_TRIGGER_PREFIX && trigger.startsWith("/") -> "/"
            else -> null
        }
        if (matchedPrefix == null) {
            return if (prefix == ModelPreferences.DEFAULT_TRIGGER_PREFIX) {
                "Trigger must start with ? or /"
            } else {
                "Trigger must start with $prefix"
            }
        }
        val bodyPart = trigger.substring(matchedPrefix.length)
        if (bodyPart.isEmpty()) {
            return "Trigger must have at least one character after the prefix"
        }
        if (trigger.contains(" ")) {
            return "Trigger must not contain spaces"
        }
        if (!VALID_TRIGGER_BODY_REGEX.matches(bodyPart)) {
            return "Trigger may only contain letters, numbers, _, :, -"
        }
        return null
    }

    fun exportToJson(commands: List<SnippetEntity>): String {
        val items = JSONArray()
        for (cmd in commands) {
            val trigger = cmd.trigger.trim()
            val body = cmd.body.trim()
            if (trigger.isEmpty() || body.isEmpty()) continue
            val cleanAlias = SnippetEntity.sanitizeAlias(cmd.alias)
            items.put(
                JSONObject().apply {
                    put("trigger", trigger)
                    if (cleanAlias != null) {
                        put("alias", cleanAlias)
                    }
                    put("body", body)
                    put("label", cmd.label.trim())
                    put("isAi", cmd.isAi)
                }
            )
        }
        val root = JSONObject().apply {
            put("app", APP_ID)
            put("version", SCHEMA_VERSION)
            put("commands", items)
        }
        return root.toString(2)
    }

    fun parseImportJson(
        rawJson: String,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX
    ): ParseResult {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return ParseResult.Invalid(INVALID_FILE_ERROR)
        }

        val root = runCatching { JSONObject(trimmed) }.getOrNull()
            ?: return ParseResult.Invalid(INVALID_FILE_ERROR)

        val rootKeys = root.keys()
        while (rootKeys.hasNext()) {
            if (rootKeys.next() !in ALLOWED_ROOT_KEYS) {
                return ParseResult.Invalid(INVALID_FILE_ERROR)
            }
        }

        val appVal = root.opt("app") as? String
        if (appVal == null || appVal !in ACCEPTED_APP_IDS) {
            return ParseResult.Invalid(INVALID_FILE_ERROR)
        }

        val versionVal = root.opt("version")
        if (versionVal !is Int || versionVal !in ACCEPTED_SCHEMA_VERSIONS) {
            return ParseResult.Invalid(INVALID_FILE_ERROR)
        }

        val commandsArray = root.opt("commands") as? JSONArray
            ?: return ParseResult.Invalid(INVALID_FILE_ERROR)

        val effectivePrefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX

        val deduped = LinkedHashMap<String, SnippetEntity>()
        for (i in 0 until commandsArray.length()) {
            val obj = commandsArray.opt(i) as? JSONObject
                ?: return ParseResult.Invalid(INVALID_FILE_ERROR)

            val itemKeys = obj.keys()
            while (itemKeys.hasNext()) {
                if (itemKeys.next() !in ALLOWED_ITEM_KEYS) {
                    return ParseResult.Invalid(INVALID_FILE_ERROR)
                }
            }

            val rawTrigger = obj.opt("trigger") as? String
                ?: return ParseResult.Invalid(INVALID_FILE_ERROR)
            val parsedTrigger = rawTrigger.trim()
            val normalizedTrigger = normalizeImportedTrigger(parsedTrigger, effectivePrefix)
                ?: return ParseResult.Invalid(INVALID_FILE_ERROR)

            val normalizedAlias: String? = if (obj.has("alias") && !obj.isNull("alias")) {
                val rawAliasVal = obj.opt("alias") as? String
                    ?: return ParseResult.Invalid(INVALID_FILE_ERROR)
                val cleanAlias = SnippetEntity.sanitizeAlias(rawAliasVal)
                if (cleanAlias == null) {
                    null
                } else {
                    val adapted = normalizeImportedTrigger(cleanAlias, effectivePrefix)
                        ?: return ParseResult.Invalid(INVALID_FILE_ERROR)
                    if (adapted.equals(normalizedTrigger, ignoreCase = true)) null else adapted
                }
            } else {
                null
            }

            val rawBody = obj.opt("body") as? String
                ?: return ParseResult.Invalid(INVALID_FILE_ERROR)
            val body = rawBody.trim()
            if (body.isEmpty()) {
                return ParseResult.Invalid(INVALID_FILE_ERROR)
            }

            val rawLabel = if (obj.has("label") && !obj.isNull("label")) {
                (obj.opt("label") as? String) ?: return ParseResult.Invalid(INVALID_FILE_ERROR)
            } else {
                ""
            }

            val isAi = obj.opt("isAi") as? Boolean
                ?: return ParseResult.Invalid(INVALID_FILE_ERROR)

            val normalizedKey = normalizedTrigger.lowercase()
            deduped[normalizedKey] = SnippetEntity(
                trigger = normalizedTrigger,
                alias = normalizedAlias,
                body = body,
                label = rawLabel.trim(),
                isAi = isAi
            )
        }

        return ParseResult.Valid(deduped.values.toList())
    }

    private fun normalizeImportedTrigger(parsedTrigger: String, effectivePrefix: String): String? = when {
        validateTrigger(parsedTrigger, effectivePrefix) == null -> parsedTrigger
        effectivePrefix != ModelPreferences.DEFAULT_TRIGGER_PREFIX &&
            validateTrigger(parsedTrigger, ModelPreferences.DEFAULT_TRIGGER_PREFIX) == null -> {
            val core = parsedTrigger.trimStart('?', '/')
            "$effectivePrefix$core"
        }
        else -> null
    }

    suspend fun applyImport(
        rawJson: String,
        existingCommands: List<SnippetEntity>,
        onInsert: suspend (SnippetEntity) -> Unit,
        @Suppress("UNUSED_PARAMETER")
        onUpdate: suspend (SnippetEntity) -> Unit = {},
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX
    ): ImportOutcome {
        val parsed = parseImportJson(rawJson, activePrefix)
        if (parsed is ParseResult.Invalid) {
            return ImportOutcome.Invalid(parsed.errorMessage)
        }
        val incoming = (parsed as ParseResult.Valid).commands
        val effectivePrefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX

        val knownTriggers = mutableListOf<String>()
        TriggerSimilarityChecker.LOCAL_ENGINE_BODIES.forEach { body ->
            knownTriggers.add("$effectivePrefix$body")
        }
        existingCommands.forEach { existing ->
            val body = TriggerEngine.stripPrefix(existing.trigger, effectivePrefix)
            if (body.isNotEmpty()) {
                knownTriggers.add("$effectivePrefix$body")
            }
            SnippetEntity.sanitizeAlias(existing.alias)?.let { existingAlias ->
                val aliasBody = TriggerEngine.stripPrefix(existingAlias, effectivePrefix)
                if (aliasBody.isNotEmpty()) {
                    knownTriggers.add("$effectivePrefix$aliasBody")
                }
            }
        }

        var added = 0
        val skippedDuplicates = mutableListOf<String>()
        val similarWarnings = mutableListOf<ImportSimilarityWarning>()

        for (item in incoming) {
            val safeAlias = SnippetEntity.sanitizeAlias(item.alias)?.takeIf { aliasStr ->
                TriggerSimilarityChecker.check(
                    rawTrigger = aliasStr,
                    activePrefix = effectivePrefix,
                    existingTriggers = knownTriggers
                ) !is TriggerSimilarityChecker.CheckResult.ExactDuplicate
            }
            val cleanItem = item.copy(alias = safeAlias)

            when (
                val check = TriggerSimilarityChecker.check(
                    rawTrigger = cleanItem.trigger,
                    activePrefix = effectivePrefix,
                    existingTriggers = knownTriggers
                )
            ) {
                is TriggerSimilarityChecker.CheckResult.ExactDuplicate -> {
                    skippedDuplicates.add(check.existingTrigger)
                }
                is TriggerSimilarityChecker.CheckResult.Similar -> {
                    onInsert(cleanItem)
                    added++
                    knownTriggers.add(cleanItem.trigger)
                    cleanItem.alias?.let { knownTriggers.add(it) }
                    similarWarnings.add(
                        ImportSimilarityWarning(
                            importedTrigger = cleanItem.trigger,
                            similarToTrigger = check.closestTrigger
                        )
                    )
                }
                is TriggerSimilarityChecker.CheckResult.None -> {
                    onInsert(cleanItem)
                    added++
                    knownTriggers.add(cleanItem.trigger)
                    cleanItem.alias?.let { knownTriggers.add(it) }
                }
            }
        }
        return ImportOutcome.Success(
            addedCount = added,
            updatedCount = 0,
            skippedDuplicates = skippedDuplicates,
            similarWarnings = similarWarnings
        )
    }
}
