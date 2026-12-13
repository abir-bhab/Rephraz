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
 * Example: trigger = "?shorten" -> body = "Rewrite to be more concise...", isAi = true
 *
 * The trigger column is uniquely indexed for O(1) lookup from the AccessibilityService
 * and to prevent duplicate trigger registrations.
 */
@Entity(
    tableName = "snippets",
    indices = [Index(value = ["trigger"], unique = true)]
)
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    /**
     * The trigger command including the prefix character (e.g., "?sig", "/email", "?shorten").
     * Stored exactly as the user types it — the regex engine in TextReplaceService
     * matches against this value directly.
     */
    @ColumnInfo(name = "trigger")
    val trigger: String,

    /**
     * The replacement text body (for snippets) or AI system prompt instruction (for AI commands).
     */
    @ColumnInfo(name = "body")
    val body: String,

    /**
     * User-friendly label for display in the UI.
     * Optional — defaults to empty string if not provided.
     */
    @ColumnInfo(name = "label", defaultValue = "")
    val label: String = "",

    /**
     * Whether this trigger routes to an AI transformation rather than static replacement.
     */
    @ColumnInfo(name = "is_ai", defaultValue = "0")
    val isAi: Boolean = false,

    /**
     * Creation timestamp in epoch milliseconds for sorting.
     */
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
