// app/src/main/java/com/abirhasanakib/rephraz/ui/theme/Type.kt
package com.abirhasanakib.rephraz.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.abirhasanakib.rephraz.R

/**
 * Bundled static Google Fonts for Rephraz Calm Dark:
 * - Wix Madefor Display (SemiBold 600) for screen titles
 * - Instrument Sans (Regular 400, Medium 500, SemiBold 600) for UI body, titles, and labels
 * - Source Code Pro (Medium 500) for trigger commands (?fix) and masked key tails
 */
val WixMadeforDisplayFontFamily = FontFamily(
    Font(R.font.wix_madefor_display_semibold, FontWeight.SemiBold)
)

val InstrumentSansFontFamily = FontFamily(
    Font(R.font.instrument_sans_regular, FontWeight.Normal),
    Font(R.font.instrument_sans_medium, FontWeight.Medium),
    Font(R.font.instrument_sans_semibold, FontWeight.SemiBold)
)

val SourceCodeProFontFamily = FontFamily(
    Font(R.font.source_code_pro_medium, FontWeight.Medium)
)

/**
 * Complete Calm Dark type scale (11 tokens) matching the Stitch design system.
 */
object RephrazTextStyles {
    val HeadlineLg = TextStyle(
        fontFamily = WixMadeforDisplayFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
        letterSpacing = (-0.4).sp
    )

    val TitleMd = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        letterSpacing = (-0.1).sp
    )

    val TitleSm = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp
    )

    val BodyLg = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.sp
    )

    val BodyMd = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp,
        letterSpacing = 0.sp
    )

    val BodySm = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp
    )

    val LabelLg = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    )

    val LabelMd = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp
    )

    val LabelSm = TextStyle(
        fontFamily = InstrumentSansFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.1.sp
    )

    val MonoMd = TextStyle(
        fontFamily = SourceCodeProFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.sp
    )

    val MonoSm = TextStyle(
        fontFamily = SourceCodeProFontFamily,
        fontWeight = FontWeight.Medium,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        letterSpacing = 0.sp
    )
}

/**
 * Material 3 Typography mapped directly to Calm Dark tokens.
 */
val AppTypography: Typography by lazy {
    Typography(
        displayLarge = RephrazTextStyles.HeadlineLg,
        headlineLarge = RephrazTextStyles.HeadlineLg,
        headlineMedium = RephrazTextStyles.TitleMd,
        headlineSmall = RephrazTextStyles.TitleSm,
        titleLarge = RephrazTextStyles.TitleMd,
        titleMedium = RephrazTextStyles.TitleMd,
        titleSmall = RephrazTextStyles.TitleSm,
        bodyLarge = RephrazTextStyles.BodyLg,
        bodyMedium = RephrazTextStyles.BodyMd,
        bodySmall = RephrazTextStyles.BodySm,
        labelLarge = RephrazTextStyles.LabelLg,
        labelMedium = RephrazTextStyles.LabelMd,
        labelSmall = RephrazTextStyles.LabelSm
    )
}
