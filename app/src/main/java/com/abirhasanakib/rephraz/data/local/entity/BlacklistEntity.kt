// app/src/main/java/com/abirhasanakib/rephraz/data/local/entity/BlacklistEntity.kt
package com.abirhasanakib.rephraz.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Represents a blacklisted application package.
 *
 * When a package is blacklisted, the TextReplaceService will skip all
 * accessibility events originating from that package — no trigger detection,
 * no text replacement, no API calls.
 *
 * The packageName column is uniquely indexed to prevent duplicate entries
 * and for O(1) membership checks from the service's hot path.
 */
@Entity(
    tableName = "blacklist",
    indices = [Index(value = ["package_name"], unique = true)]
)
data class BlacklistEntity(
    @PrimaryKey(autoGenerate = true)
    @ColumnInfo(name = "id")
    val id: Long = 0L,

    /**
     * Fully qualified package name (e.g., "com.android.chrome", "com.bankofamerica.cashpro").
     */
    @ColumnInfo(name = "package_name")
    val packageName: String,

    /**
     * Cached display label of the app at the time of blacklisting.
     * Avoids expensive PackageManager queries when rendering the blacklist UI.
     */
    @ColumnInfo(name = "app_label", defaultValue = "")
    val appLabel: String = ""
)
