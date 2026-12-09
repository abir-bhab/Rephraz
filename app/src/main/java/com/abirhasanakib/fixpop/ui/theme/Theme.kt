// app/src/main/java/com/abirhasanakib/fixpop/ui/theme/Theme.kt
package com.abirhasanakib.fixpop.ui.theme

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
object FixPopSpacing {
    val GutterXs = 4.dp
    val GutterSm = 8.dp
    val GutterMd = 12.dp
    val GutterLg = 16.dp
    val GutterXl = 24.dp
    val PageMargin = 20.dp
    val CardGap = 16.dp
    val SectionGap = 28.dp
    val CardPad = 20.dp
}

/**
 * Calm Dark corner radius tokens.
 */
object FixPopRadius {
    val Sm = 8.dp
    val Default = 12.dp
    val Md = 16.dp
    val Lg = 20.dp
    val Card = 24.dp
}

/**
 * Calm Dark motion timing constants.
 */
object FixPopMotion {
    const val StateChangeMs = 150
    const val SurfaceEnterMs = 250
    const val SurfaceExitMs = 180
    val EnterEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val ExitEasing = CubicBezierEasing(0.3f, 0f, 1f, 1f)
}

private val FixPopShapes = Shapes(
    small = RoundedCornerShape(FixPopRadius.Sm),
    medium = RoundedCornerShape(FixPopRadius.Md),
    large = RoundedCornerShape(FixPopRadius.Lg),
    extraLarge = RoundedCornerShape(FixPopRadius.Card)
)

private val CalmDarkColorScheme = darkColorScheme(
    primary = FixPopColors.Primary,
    onPrimary = FixPopColors.OnPrimary,
    primaryContainer = FixPopColors.MintContainer,
    onPrimaryContainer = FixPopColors.OnMintContainer,
    secondary = FixPopColors.Mint,
    onSecondary = FixPopColors.OnMint,
    secondaryContainer = FixPopColors.MintContainer,
    onSecondaryContainer = FixPopColors.OnMintContainer,
    tertiary = FixPopColors.Warning,
    onTertiary = FixPopColors.OnWarning,
    tertiaryContainer = FixPopColors.WarningContainer,
    onTertiaryContainer = FixPopColors.OnWarningContainer,
    error = FixPopColors.Danger,
    onError = FixPopColors.OnDanger,
    errorContainer = FixPopColors.DangerContainer,
    onErrorContainer = FixPopColors.OnDangerContainer,
    background = FixPopColors.Surface,
    onBackground = FixPopColors.OnSurface,
    surface = FixPopColors.Surface,
    onSurface = FixPopColors.OnSurface,
    surfaceVariant = FixPopColors.SurfaceCard,
    onSurfaceVariant = FixPopColors.OnSurfaceMuted,
    surfaceContainerLowest = FixPopColors.Surface,
    surfaceContainerLow = FixPopColors.SurfaceCard,
    surfaceContainer = FixPopColors.SurfaceCard,
    surfaceContainerHigh = FixPopColors.SurfaceElevated,
    surfaceContainerHighest = FixPopColors.SurfaceElevated,
    outline = FixPopColors.BorderSubtle,
    outlineVariant = FixPopColors.BorderSubtle
)

/**
 * FixPop Calm Dark Material 3 theme — dark-only, zero light variant.
 */
@Composable
fun FixPopTheme(content: @Composable () -> Unit) {
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            window?.let { win ->
                @Suppress("DEPRECATION")
                win.statusBarColor = FixPopColors.Surface.toArgb()
                @Suppress("DEPRECATION")
                win.navigationBarColor = FixPopColors.Surface.toArgb()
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
        shapes = FixPopShapes,
        content = content
    )
}
