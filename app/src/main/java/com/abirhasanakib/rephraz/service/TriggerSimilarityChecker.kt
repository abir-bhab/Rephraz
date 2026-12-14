// app/src/main/java/com/abirhasanakib/rephraz/service/TriggerSimilarityChecker.kt
package com.abirhasanakib.rephraz.service

import com.abirhasanakib.rephraz.data.local.entity.SnippetEntity
import com.abirhasanakib.rephraz.data.network.AiCommand
import com.abirhasanakib.rephraz.engine.ModelPreferences
import kotlin.math.abs

/**
 * Creation-, edit-, and import-time trigger collision & similarity checker (Item 3).
 *
 * Rules:
 * - Red flag (BLOCK): exact duplicate of any existing trigger (case-insensitive, normalized body).
 * - Yellow flag (WARN, ALLOW):
 *   1. Prefix pair (candidate starts with existing or existing starts with candidate, length >= 2).
 *   2. Parameter-base collision (part before `:` matches or prefixes an existing base).
 *   3. Near spelling via Levenshtein distance on normalized trigger body (lowercase, symbol stripped),
 *      scaled by candidate length: distance 1 for length <= 4, distance 1..2 for length >= 5.
 * - Returns AT MOST ONE warning naming the single closest existing command.
 * - Never checks ordinary dictionary words and never retro-flags already saved commands.
 */
object TriggerSimilarityChecker {

    val LOCAL_ENGINE_BODIES: List<String> = listOf("copy", "cut", "paste", "replace", "undo", "redo")

    enum class SimilarityReason {
        PARAMETER_BASE,
        PREFIX,
        NEAR_SPELLING
    }

    sealed class CheckResult {
        data object None : CheckResult()

        data class ExactDuplicate(
            val existingTrigger: String,
            val message: String
        ) : CheckResult()

        data class Similar(
            val closestTrigger: String,
            val reason: SimilarityReason,
            val distance: Int,
            val message: String
        ) : CheckResult()
    }

    /**
     * Collect all active existing triggers (local engine commands `?copy`/`?cut`/`?paste`/`?replace`/`?undo`/`?redo`,
     * optional built-in AI commands with their visible short aliases, and all Room commands + aliases + snippets)
     * formatted with [activePrefix].
     *
     * When editing an existing command/snippet, pass [excludeId], [excludeOriginalTrigger],
     * and [excludeOriginalAlias] so the command being edited never flags itself.
     */
    fun collectExistingTriggers(
        activePrefix: String,
        roomItems: List<SnippetEntity>,
        excludeId: Long? = null,
        excludeOriginalTrigger: String? = null,
        includeBuiltInPresets: Boolean = true,
        excludeOriginalAlias: String? = null
    ): List<String> {
        val prefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val excludedBodies = buildSet {
            excludeOriginalTrigger
                ?.let { TriggerEngine.stripPrefix(it, prefix) }
                ?.takeIf { it.isNotEmpty() }
                ?.let { add(it) }
            excludeOriginalAlias
                ?.let { TriggerEngine.stripPrefix(it, prefix) }
                ?.takeIf { it.isNotEmpty() }
                ?.let { add(it) }
        }

        val byBody = LinkedHashMap<String, String>()

        fun addBody(raw: String) {
            val body = TriggerEngine.stripPrefix(raw, prefix)
            if (body.isEmpty()) return
            if (body in excludedBodies) return
            byBody.putIfAbsent(body, "$prefix$body")
        }

        // 1. Local engine triggers (?copy, ?cut, ?paste, ?replace, ?undo, ?redo)
        LOCAL_ENGINE_BODIES.forEach { addBody(it) }

        // 2. Visible built-in AI commands and their 12 visible short aliases (when requested)
        if (includeBuiltInPresets) {
            AiCommand.entries.forEach { cmd ->
                addBody(cmd.trigger)
                cmd.alias?.let { addBody(it) }
            }
        }

        // 3. All Room commands, visible aliases, and snippets (excluding the row being edited)
        for (item in roomItems) {
            if (excludeId != null && item.id == excludeId) continue
            addBody(item.trigger)
            item.alias?.let { addBody(it) }
        }

        return byBody.values.toList()
    }

    /**
     * Evaluate [rawTrigger] against [existingTriggers] under [activePrefix].
     */
    fun check(
        rawTrigger: String,
        activePrefix: String = ModelPreferences.DEFAULT_TRIGGER_PREFIX,
        existingTriggers: Iterable<String>
    ): CheckResult {
        val prefix = ModelPreferences.sanitizeTriggerPrefix(activePrefix)
            ?: ModelPreferences.DEFAULT_TRIGGER_PREFIX
        val candBody = TriggerEngine.stripPrefix(rawTrigger, prefix)
        if (candBody.isEmpty()) return CheckResult.None

        // Normalize and deduplicate existing triggers by bare lowercase body.
        val normalizedExisting = LinkedHashMap<String, String>()
        for (raw in existingTriggers) {
            val body = TriggerEngine.stripPrefix(raw, prefix)
            if (body.isNotEmpty()) {
                normalizedExisting.putIfAbsent(body, "$prefix$body")
            }
        }

        // 1. Exact duplicate check (case-insensitive, trigger symbol applied) -> RED FLAG BLOCK
        val exactDisplay = normalizedExisting[candBody]
        if (exactDisplay != null) {
            return CheckResult.ExactDuplicate(
                existingTrigger = exactDisplay,
                message = "$exactDisplay already exists — pick a different name"
            )
        }

        // Avoid noisy warnings on single-character typing drafts
        if (candBody.length < 2) return CheckResult.None

        val candHasParam = ':' in candBody
        val candBase = candBody.substringBefore(':')
        val maxEditDistance = if (candBody.length <= 4) 1 else 2

        data class MatchCandidate(
            val display: String,
            val body: String,
            val reason: SimilarityReason,
            val distance: Int,
            val rulePriority: Int,
            val lengthDiff: Int
        )

        val matches = mutableListOf<MatchCandidate>()

        for ((existBody, existDisplay) in normalizedExisting) {
            val existHasParam = ':' in existBody
            val existBase = existBody.substringBefore(':')
            val dist = levenshteinDistance(candBody, existBody)

            val isParamCollision = (candHasParam || existHasParam) &&
                candBase.length >= 2 &&
                existBase.length >= 2 &&
                (candBase == existBase || candBase.startsWith(existBase) || existBase.startsWith(candBase))

            val isPrefixPair = existBody.length >= 2 &&
                (candBody.startsWith(existBody) || existBody.startsWith(candBody))

            val isNearSpelling = dist in 1..maxEditDistance

            val matchedReason = when {
                isParamCollision -> SimilarityReason.PARAMETER_BASE
                isPrefixPair -> SimilarityReason.PREFIX
                isNearSpelling -> SimilarityReason.NEAR_SPELLING
                else -> null
            }

            if (matchedReason != null) {
                val rulePriority = when (matchedReason) {
                    SimilarityReason.PARAMETER_BASE -> 0
                    SimilarityReason.PREFIX -> 1
                    SimilarityReason.NEAR_SPELLING -> 2
                }
                matches.add(
                    MatchCandidate(
                        display = existDisplay,
                        body = existBody,
                        reason = matchedReason,
                        distance = dist,
                        rulePriority = rulePriority,
                        lengthDiff = abs(candBody.length - existBody.length)
                    )
                )
            }
        }

        if (matches.isEmpty()) return CheckResult.None

        val closest = matches.minWith(
            compareBy<MatchCandidate>(
                { it.distance },
                { it.rulePriority },
                { it.lengthDiff },
                { it.body }
            )
        )

        return CheckResult.Similar(
            closestTrigger = closest.display,
            reason = closest.reason,
            distance = closest.distance,
            message = "Similar to ${closest.display} — the full command name decides which one fires, so type the whole name carefully."
        )
    }

    /**
     * Standard Levenshtein edit distance between two normalized strings.
     */
    internal fun levenshteinDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length

        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)

        for (i in 1..a.length) {
            curr[0] = i
            val ca = a[i - 1]
            for (j in 1..b.length) {
                val cost = if (ca == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    prev[j] + 1,       // deletion
                    curr[j - 1] + 1,   // insertion
                    prev[j - 1] + cost // substitution
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
