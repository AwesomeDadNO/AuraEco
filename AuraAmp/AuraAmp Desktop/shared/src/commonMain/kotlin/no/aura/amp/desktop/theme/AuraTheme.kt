package no.aura.amp.desktop.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * AuraAmp Desktop & TV color tokens.
 *
 * Background glides from deep forest-pine across the top (#062922 left, #072722 center, #082922 right)
 * smoothly down to obsidian (#0D0D0F) along the bottom dock. Cards use warm charcoal (#322D2A) with
 * warm orange (#FF7A00) progress/active accents, crisp off-white (#EEF3F5) primary text, and muted
 * slate-grey (#8A9BA1) metadata.
 */
object AuraColors {
    val BgTopLeft = Color(0xFF062922)
    val BgTopCenter = Color(0xFF072722)
    val BgTopRight = Color(0xFF082922)
    val BgBottom = Color(0xFF0D0D0F)

    val CardSurface = Color(0xFF322D2A)
    val CardSurfaceHover = Color(0xFF3C3632)
    val CardSurfaceSubtle = Color(0xFF262321)

    val DockSurface = Color(0xFF141517)
    val DockSurfaceWarm = Color(0xFF1E1B1A)

    val Accent = Color(0xFFFF7A00)
    val AccentSoft = Color(0xFFFFA54F)
    val AccentTint = Color(0x2EFF7A00)
    val AccentBorder = Color(0x66FF7A00)

    val TextPrimary = Color(0xFFEEF3F5)
    val TextSecondary = Color(0xFF8A9BA1)
    val TextMuted = Color(0xFF6A797F)

    val Hairline = Color(0x14FFFFFF)
    val RowHighlight = Color(0x0DFFFFFF)
    val ScrobblerBg = Color(0xFF3A3531)
    val ScrobblerTrack = Color(0xFF5E5854)
    val ProgressTrack = Color(0xFF47423E)

    val LiveDot = Color(0xFFFF4D3D)
    val StatusOnline = Color(0xFF2ECC71)
}

/**
 * Draws AuraAmp's signature frameless backdrop:
 * Top horizontal forest-green sweep (#062922 -> #072722 -> #082922) blending vertically to #0D0D0F.
 */
fun Modifier.auraBackdrop(): Modifier = drawBehind {
    // Base horizontal forest-green top band
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.0f to AuraColors.BgTopLeft,
                0.5f to AuraColors.BgTopCenter,
                1.0f to AuraColors.BgTopRight,
            )
        )
    )
    // Vertical fade down into #0D0D0F across the lower canvas
    drawRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to Color.Transparent,
                0.38f to AuraColors.BgBottom.copy(alpha = 0.58f),
                0.72f to AuraColors.BgBottom.copy(alpha = 0.92f),
                1.0f to AuraColors.BgBottom,
            )
        )
    )
    // Subtle ambient top-center atmospheric glow for depth without boxes
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(
                Color(0xFF0B3B31).copy(alpha = 0.24f),
                Color.Transparent,
            ),
            center = Offset(size.width * 0.28f, size.height * 0.08f),
            radius = size.width * 0.65f,
        )
    )
}

private val AuraDarkScheme = darkColorScheme(
    primary = AuraColors.Accent,
    onPrimary = Color(0xFF14110E),
    secondary = AuraColors.TextSecondary,
    background = AuraColors.BgBottom,
    surface = AuraColors.CardSurface,
    onBackground = AuraColors.TextPrimary,
    onSurface = AuraColors.TextPrimary,
    outline = AuraColors.Hairline,
)

private val AuraTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 58.sp,
        lineHeight = 56.sp,
        letterSpacing = (-1.6).sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 48.sp,
        lineHeight = 50.sp,
        letterSpacing = (-1.2).sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 24.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 19.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        letterSpacing = 0.9.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 10.sp,
        letterSpacing = 1.0.sp,
    ),
)

@Composable
fun AuraAmpDesktopTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = AuraDarkScheme,
        typography = AuraTypography,
        content = content,
    )
}
