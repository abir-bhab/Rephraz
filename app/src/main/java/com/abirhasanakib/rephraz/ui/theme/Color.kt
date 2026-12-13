// app/src/main/java/com/abirhasanakib/rephraz/ui/theme/Color.kt
package com.abirhasanakib.rephraz.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Rephraz Calm Dark design system color tokens (dark-only).
 *
 * Soft-black ground (#0B0B0E), charcoal cards (#17171C) framed by subtle 1dp hairlines (#26262D),
 * elevated interactive surfaces (#1F1F26), soft white primary actions (#F2F2F3),
 * and a single soothing mint accent (#8FE3C0) reserved for active, selected, and working states.
 */
object RephrazColors {
    val Surface = Color(0xFF0B0B0E)
    val OnSurface = Color(0xFFF2F2F3)
    val OnSurfaceMuted = Color(0xFF9B9BA4)

    val SurfaceCard = Color(0xFF17171C)
    val OnSurfaceCard = Color(0xFFF2F2F3)

    val SurfaceElevated = Color(0xFF1F1F26)
    val OnSurfaceElevated = Color(0xFFF2F2F3)

    val BorderSubtle = Color(0xFF26262D)

    val Primary = Color(0xFFF2F2F3)
    val OnPrimary = Color(0xFF0B0B0E)

    val Mint = Color(0xFF8FE3C0)
    val OnMint = Color(0xFF002116)
    val MintContainer = Color(0xFF0F2920)
    val OnMintContainer = Color(0xFF8FE3C0)

    val Danger = Color(0xFFE88A8A)
    val OnDanger = Color(0xFF410002)
    val DangerContainer = Color(0xFF2A1517)
    val OnDangerContainer = Color(0xFFE88A8A)

    val Warning = Color(0xFFE8B86D)
    val OnWarning = Color(0xFF2E1500)
    val WarningContainer = Color(0xFF241E14)
    val OnWarningContainer = Color(0xFFE8B86D)
}
