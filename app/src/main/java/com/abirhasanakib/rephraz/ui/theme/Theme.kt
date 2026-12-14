// app/src/main/java/com/abirhasanakib/rephraz/ui/theme/Theme.kt
package com.abirhasanakib.rephraz.ui.theme

import android.app.Activity
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

/**
 * Calm Dark spacing tokens.
 */
object RephrazSpacing {
    val GutterXs = 4.dp
    val GutterSm = 8.dp
    val GutterMd = 12.dp
    val GutterLg = 16.dp
    val GutterXl = 24.dp
    val PageMargin = 20.dp
    val CardGap = 16.dp
    val SectionGap = 16.dp
    val CardPad = 16.dp
}

/**
 * Calm Dark corner radius tokens.
 */
object RephrazRadius {
    val Sm = 8.dp
    val Default = 12.dp
    val Md = 16.dp
    val Lg = 20.dp
    val Card = 24.dp
}

/**
 * Calm Dark motion timing constants.
 */
object RephrazMotion {
    const val StateChangeMs = 150
    const val SurfaceEnterMs = 250
    const val SurfaceExitMs = 180
    val EnterEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing = CubicBezierEasing(0.3f, 0f, 1f, 1f)
}

private val RephrazShapes = Shapes(
    small = RoundedCornerShape(RephrazRadius.Sm),
    medium = RoundedCornerShape(RephrazRadius.Md),
    large = RoundedCornerShape(RephrazRadius.Lg),
    extraLarge = RoundedCornerShape(RephrazRadius.Card)
)

private val CalmDarkColorScheme = darkColorScheme(
    primary = RephrazColors.Primary,
    onPrimary = RephrazColors.OnPrimary,
    primaryContainer = RephrazColors.MintContainer,
    onPrimaryContainer = RephrazColors.OnMintContainer,
    secondary = RephrazColors.Mint,
    onSecondary = RephrazColors.OnMint,
    secondaryContainer = RephrazColors.MintContainer,
    onSecondaryContainer = RephrazColors.OnMintContainer,
    tertiary = RephrazColors.Warning,
    onTertiary = RephrazColors.OnWarning,
    tertiaryContainer = RephrazColors.WarningContainer,
    onTertiaryContainer = RephrazColors.OnWarningContainer,
    error = RephrazColors.Danger,
    onError = RephrazColors.OnDanger,
    errorContainer = RephrazColors.DangerContainer,
    onErrorContainer = RephrazColors.OnDangerContainer,
    background = RephrazColors.Surface,
    onBackground = RephrazColors.OnSurface,
    surface = RephrazColors.Surface,
    onSurface = RephrazColors.OnSurface,
    surfaceVariant = RephrazColors.SurfaceCard,
    onSurfaceVariant = RephrazColors.OnSurfaceMuted,
    surfaceContainerLowest = RephrazColors.Surface,
    surfaceContainerLow = RephrazColors.SurfaceCard,
    surfaceContainer = RephrazColors.SurfaceCard,
    surfaceContainerHigh = RephrazColors.SurfaceElevated,
    surfaceContainerHighest = RephrazColors.SurfaceElevated,
    outline = RephrazColors.BorderSubtle,
    outlineVariant = RephrazColors.BorderSubtle
)

/**
 * Rephraz Calm Dark Material 3 theme — dark-only, zero light variant.
 */
@Composable
fun RephrazTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            window?.let { win ->
                @Suppress("DEPRECATION")
                win.statusBarColor = RephrazColors.Surface.toArgb()
                @Suppress("DEPRECATION")
                win.navigationBarColor = RephrazColors.Surface.toArgb()
                WindowCompat.getInsetsController(win, view).apply {
                    isAppearanceLightStatusBars = false
                    isAppearanceLightNavigationBars = false
                }
            }
        }
    }

    MaterialTheme(
        colorScheme = CalmDarkColorScheme,
        typography = AppTypography,
        shapes = RephrazShapes,
        content = content
    )
}
