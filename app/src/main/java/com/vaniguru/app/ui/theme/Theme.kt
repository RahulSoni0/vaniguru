package com.vaniguru.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * VaniGuru palette: one light, minimal, high-contrast scheme (owner direction 30 Nov 2026: clean light theme like the Sarvam AI website).
 * Text colours keep at least a 7:1 contrast ratio against [Background] and [Surface].
 */
object VgColors {
    /** Matches android:windowBackground in themes.xml so there is no flash at launch. */
    val Background = Color(0xFFF7F8FA)
    val Surface = Color(0xFFFFFFFF)
    val SurfaceHigh = Color(0xFFEEF1F5)
    val Outline = Color(0xFFD0D5DD)

    val OnBackground = Color(0xFF14181F)
    val OnSurfaceMuted = Color(0xFF4B5565)

    val Primary = Color(0xFF1F6FEB)
    val OnPrimary = Color(0xFFFFFFFF)

    val OfflineGreen = Color(0xFF15803D)
    val OfflineGreenContainer = Color(0xFFDCFCE7)
    val NoiseAmber = Color(0xFF8A5A00)
    val NoiseAmberContainer = Color(0xFFFFF4D6)

    /**
     * Status colour only (docs/REVAMP_SPEC.md §4.1): the recording dot. The five mic state colours
     * are gone; the mic uses the one accent, [Primary], and shows its state by icon, ring and label.
     */
    val ErrorRed = Color(0xFFDC2626)
}

private val VgColorScheme = lightColorScheme(
    primary = VgColors.Primary,
    onPrimary = VgColors.OnPrimary,
    secondary = VgColors.OfflineGreen,
    onSecondary = VgColors.OfflineGreenContainer,
    tertiary = VgColors.NoiseAmber,
    onTertiary = VgColors.NoiseAmberContainer,
    background = VgColors.Background,
    onBackground = VgColors.OnBackground,
    surface = VgColors.Surface,
    onSurface = VgColors.OnBackground,
    surfaceVariant = VgColors.SurfaceHigh,
    onSurfaceVariant = VgColors.OnSurfaceMuted,
    surfaceContainer = VgColors.SurfaceHigh,
    outline = VgColors.Outline,
)

/**
 * The type ramp of docs/REVAMP_SPEC.md §4.1, with line heights sized for Devanagari and Tamil:
 * - [Typography.displaySmall] 32/40: titles, the viva score.
 * - [Typography.headlineSmall] 24/32: the key fact.
 * - [Typography.titleLarge] 22/30: the check question.
 * - [Typography.bodyLarge] 18/28: the explanation and the greeting.
 * - [Typography.titleMedium] 16/24: buttons and the status label.
 * - [Typography.labelMedium] 13/18: the source chip and labels under icons.
 */
private val VgTypography = Typography().run {
    copy(
        displaySmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 32.sp, lineHeight = 40.sp),
        headlineSmall = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 24.sp, lineHeight = 32.sp),
        titleLarge = TextStyle(fontWeight = FontWeight.Medium, fontSize = 22.sp, lineHeight = 30.sp),
        bodyLarge = TextStyle(fontWeight = FontWeight.Normal, fontSize = 18.sp, lineHeight = 28.sp),
        bodyMedium = TextStyle(fontWeight = FontWeight.Normal, fontSize = 16.sp, lineHeight = 22.sp),
        titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp),
        labelLarge = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp),
        labelMedium = TextStyle(fontWeight = FontWeight.Medium, fontSize = 13.sp, lineHeight = 18.sp),
    )
}

/** Always light (owner direction 30 Nov 2026), high contrast, regardless of the system setting. */
@Composable
fun VaniGuruTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = VgColorScheme,
        typography = VgTypography,
        content = content,
    )
}
