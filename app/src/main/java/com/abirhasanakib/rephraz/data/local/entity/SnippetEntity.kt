// app/src/main/java/com/abirhasanakib/rephraz/data/local/entity/SnippetEntity.kt
package com.abirhasanakib.rephraz.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Represents a user-defined text snippet or AI transformation command mapped to a trigger command.
 *
 * Example: trigger = "?sig" -> body = "Best regards,\nJohn Doe\nSenior Engineer" (isAi = false)
 * Example: trigger = "?shorten", alias = "?short" -> body = "Rewrite to be more concise...", isAi = true
 *
 * Both `trigger` and `alias` are uniquely indexed. Blank aliases MUST be stored as `NULL`
 * (never empty string) so multiple commands without an alias never collide in SQLite's unique index.
 */
@Entity(
    tableName = "snippets",
    indices = [
        Index(value = ["trigger"], unique = true),
        Index(value = ["alias"], unique = true)
    ]
)
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    /**
     * The canonical primary trigger command including the prefix character (e.g., "?sig", "?shorten").
     * Used as the canonical key for History, usage counts, and per-command model pins.
     */
    @ColumnInfo(name = "trigger")
    val trigger: String,

    /**
     * Optional short-form alias trigger (e.g., "?short" for "?shorten", "?ans" for "?answer").
     * Always stored as `null` when absent (never blank/empty string).
     */
    @ColumnInfo(name = "alias")
    val alias: String? = null,

    /**
     * The replacement text body (for snippets) or AI system prompt instruction (for AI commands).
     */
    @ColumnInfo(name = "body")
    val body: String,

    /**
     * User-friendly full display name for the UI (e.g., "Answer", "Fact Check", "Key Points").
     */
    @ColumnInfo(name = "label", defaultValue = "")
    val label: String = "",

    /**
     * Whether this trigger routes to an AI transformation rather than static replacement.
     */
    @ColumnInfo(name = "is_ai", defaultValue = "0")
    val isAi: Boolean = false,

    /**
     * Creation timestamp in epoch milliseconds for deterministic list ordering.
     */
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
) {
    /**
     * Preferred trigger chip shown in the Commands list: short [alias] when present, else [trigger].
     */
    val displayTrigger: String
        get() = sanitizeAlias(alias) ?: trigger

    companion object {
        /**
         * Normalize optional alias values so blank strings are ALWAYS converted to `null`.
         */
        fun sanitizeAlias(raw: String?): String? =
            raw?.trim()?.takeIf { it.isNotEmpty() }
    }
}
