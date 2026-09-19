// app/src/main/java/com/swiftslate/data/local/DatabaseSeeder.kt
package com.swiftslate.data.local

import android.content.Context
import android.util.Log
import com.swiftslate.data.local.dao.SnippetDao
import com.swiftslate.data.local.entity.SnippetEntity
import org.json.JSONArray

/**
 * Utility to seed the local Room database with pre-configured AI triggers and commands
 * from TextFix_commands.json in the assets directory.
 */
object DatabaseSeeder {

    private const val TAG = "DatabaseSeeder"
    private const val SEED_FILE = "TextFix_commands.json"

    /**
     * Seeds the snippets table if it has fewer commands than the JSON seed file.
     */
    suspend fun seedCommandsIfEmpty(context: Context, snippetDao: SnippetDao) {
        try {
            val existingCount = snippetDao.count()
            if (existingCount > 0) {
                Log.d(TAG, "Database already has $existingCount snippets/commands. Checking for missing defaults...")
            }

            val jsonString = context.assets.open(SEED_FILE).bufferedReader().use { it.readText() }
            val jsonArray = JSONArray(jsonString)
            val commands = mutableListOf<SnippetEntity>()

            for (i in 0 until jsonArray.length()) {
                val obj = jsonArray.getJSONObject(i)
                val trigger = obj.getString("trigger").trim()
                val prompt = obj.getString("prompt").trim()
                val type = obj.optString("type", "AI")
                val isAi = type.equals("AI", ignoreCase = true)

                // Clean label e.g., "?shorten" -> "Shorten (AI)"
                val cleanName = trigger.trimStart('?', '/').replaceFirstChar { 
                    if (it.isLowerCase()) it.titlecase() else it.toString() 
                }
                val label = if (isAi) "$cleanName" else cleanName

                commands.add(
                    SnippetEntity(
                        trigger = trigger,
                        body = prompt,
                        label = label,
                        isAi = isAi
                    )
                )
            }

            snippetDao.insertAll(commands)
            Log.i(TAG, "Successfully seeded ${commands.size} commands from $SEED_FILE")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to seed commands from $SEED_FILE", e)
        }
    }
}
