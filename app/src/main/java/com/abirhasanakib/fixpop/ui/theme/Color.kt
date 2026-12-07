// app/src/main/java/com/abirhasanakib/fixpop/ui/theme/Color.kt
package com.abirhasanakib.fixpop.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * FixPop color palette — AMOLED-first dark theme.
 *
 * True black surfaces (#000000) for OLED power savings.
 * Cool blue accent for interactive elements and status indicators.
 * High-contrast text colors for readability on pure black.
 */

// Primary accent — cool blue
val Primary = Color(0xFF4FC3F7)          // Light Blue 300
val PrimaryVariant = Color(0xFF0288D1)   // Light Blue 700
val OnPrimary = Color(0xFF000000)

// Secondary accent — teal
val Secondary = Color(0xFF4DB6AC)        // Teal 300
val OnSecondary = Color(0xFF000000)

// Surfaces — true black AMOLED
val Surface = Color(0xFF000000)          // Pure black
val SurfaceVariant = Color(0xFF0D0D0D)   // Near-black for cards
val SurfaceContainer = Color(0xFF141414) // Slightly elevated cards
val SurfaceContainerHigh = Color(0xFF1A1A1A) // Dialogs, sheets

// Background
val Background = Color(0xFF000000)       // Pure black
val OnBackground = Color(0xFFE0E0E0)     // Light grey text
val OnSurface = Color(0xFFE0E0E0)        // Light grey text
val OnSurfaceVariant = Color(0xFF9E9E9E) // Muted text

// Error / Status
val Error = Color(0xFFEF5350)            // Red 400
val OnError = Color(0xFF000000)
val Success = Color(0xFF66BB6A)          // Green 400
val Warning = Color(0xFFFFA726)          // Orange 400

// Outline
val Outline = Color(0xFF2A2A2A)          // Subtle borders
val OutlineVariant = Color(0xFF1E1E1E)   // Even subtler borders
