// app/src/main/java/com/abirhasanakib/rephraz/ui/viewmodel/UiFormatters.kt
package com.abirhasanakib.rephraz.ui.viewmodel

import android.content.Context
import java.util.concurrent.TimeUnit

/**
 * Shared plain-language formatting helpers for Home and History screens.
 * Never formats or exposes latency durations or raw API keys.
 */
object UiFormatters {

    fun resolveAppDisplayName(context: Context, packageName: String): String {
        val clean = packageName.trim()
        if (clean.isEmpty()) return "App"
        if (clean == "process_text") return "Text selection"
        return runCatching {
            val pm = context.packageManager
            val appInfo = pm.getApplicationInfo(clean, 0)
            pm.getApplicationLabel(appInfo)?.toString()?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: fallbackPackageLabel(clean)
    }

    internal fun fallbackPackageLabel(packageName: String): String {
        val lower = packageName.lowercase()
        return when {
            "whatsapp" in lower -> "WhatsApp"
            "telegram" in lower -> "Telegram"
            "gm" == lower.substringAfterLast('.') || "gmail" in lower -> "Gmail"
            "slack" in lower -> "Slack"
            "discord" in lower -> "Discord"
            "instagram" in lower -> "Instagram"
            "messenger" in lower || "orca" in lower -> "Messenger"
            "keep" in lower -> "Notes"
            "notes" in lower -> "Notes"
            "chrome" in lower -> "Chrome"
            else -> packageName.substringAfterLast('.')
                .replace('_', ' ')
                .replace('-', ' ')
                .replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
                .ifBlank { "App" }
        }
    }

    fun formatRelativeTime(
        timestampMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (timestampMs <= 0L) return "Recently"
        val diffMs = (nowMs - timestampMs).coerceAtLeast(0L)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(diffMs)
        val hours = TimeUnit.MILLISECONDS.toHours(diffMs)
        val days = TimeUnit.MILLISECONDS.toDays(diffMs)
        return when {
            minutes < 1L -> "Just now"
            minutes < 60L -> "${minutes}m ago"
            hours < 24L -> "${hours}h ago"
            days == 1L -> "Yesterday"
            else -> "${days}d ago"
        }
    }
}
