package com.aura.amp.ui.theme

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Switchable colour palettes. CLASSIC is the original AuraAmp look (kept unchanged so it can be restored from
 * Settings → Appearance without losing any feature); SLATE is the 2026-11 redesign and the default.
 */
enum class AuraPaletteId { SLATE, CLASSIC }

data class AuraPaletteColors(
    /** Three background layers: diagonal ↘ (opaque), diagonal ↙ and vertical ↓ (blended on top). */
    val diagonalStart: Color, val diagonalEnd: Color,
    val counterStart: Color, val counterEnd: Color, val counterAlpha: Float,
    val verticalTop: Color, val verticalBottom: Color, val verticalAlpha: Float,
    /** Floating nav / player dock pills. */
    val navPill: Color,
    /** Unselected filter / category pills. */
    val pill: Color,
    val statusBar: Color,
    val navigationBar: Color,
    val background: Color,
    /** Cards, lists, panels, sheets. */
    val card: Color = Color(0xFF242424),
    /** Deeper surfaces: selected rows, modals, search field. */
    val surfaceDeep: Color = Color(0xFF2B2B2B),
    /** Accent: play buttons, active pills, focus. */
    val accent: Color = Color(0xFFFE6800),
    /** Text / icons drawn on [accent]. */
    val onAccent: Color = Color.White,
    val textPrimary: Color = Color.White,
    val textSecondary: Color = Color(0xFF9094A6),
    /** Hairline around cards and rows (Slate: none — flat surfaces). */
    val border: Color = Color(0x1AFFFFFF),
    /** Outline of text fields (always visible). */
    val fieldBorder: Color = Color(0x33FFFFFF),
    /** "Connected" dot. */
    val statusGreen: Color = Color(0xFF2ECC71),
)

object AuraPalette {
    private const val PREFS = "aura_appearance"
    private const val KEY = "palette"

    val CLASSIC = AuraPaletteColors(
        diagonalStart = Color(0xFF07362B), diagonalEnd = Color(0xFF090909),
        counterStart = Color(0xFF071516), counterEnd = Color(0xFF111217), counterAlpha = 0.42f,
        verticalTop = Color(0xFF083128), verticalBottom = Color(0xFF0D0D0F), verticalAlpha = 0.36f,
        navPill = Color(0xFF322D2A),
        pill = Color(0xFF242424),
        statusBar = Color(0xFF083128),
        navigationBar = Color(0xFF0D0D0F),
        background = Color(0xFF0D0D0F),
    )

    /**
     * AuraBox / AuraAmp colour spec (shared across platforms):
     * canvas #1f2b2f → #0d1518 (↓, ↘, ↙), nav/dock #141c1f, inactive pills #2b2d2f, cards #192226 (deep #141c1f),
     * accent #FF7A00 with dark #0d1518 on it, text #eef3f5 / #8a9ba1, connected #22c55e, no decorative borders.
     */
    val SLATE = AuraPaletteColors(
        diagonalStart = Color(0xFF1F2B2F), diagonalEnd = Color(0xFF0D1518),
        counterStart = Color(0xFF1F2B2F), counterEnd = Color(0xFF0D1518), counterAlpha = 0.5f,
        verticalTop = Color(0xFF1F2B2F), verticalBottom = Color(0xFF0D1518), verticalAlpha = 0.5f,
        navPill = Color(0xFF141C1F),
        pill = Color(0xFF2B2D2F),
        statusBar = Color(0xFF1F2B2F),
        navigationBar = Color(0xFF0D1518),
        background = Color(0xFF0D1518),
        card = Color(0xFF192226),
        surfaceDeep = Color(0xFF141C1F),
        accent = Color(0xFFFF7A00),
        // Never black text: light text/icons on the orange accent too.
        onAccent = Color(0xFFEEF3F5),
        textPrimary = Color(0xFFEEF3F5),
        textSecondary = Color(0xFF8A9BA1),
        border = Color.Transparent,
        fieldBorder = Color(0xFF2B2D2F),
        statusGreen = Color(0xFF22C55E),
    )

    /** Compose state, so every screen recolours immediately when the palette is switched. */
    var id by mutableStateOf(AuraPaletteId.SLATE)
        private set

    val current: AuraPaletteColors get() = if (id == AuraPaletteId.CLASSIC) CLASSIC else SLATE

    fun init(context: Context) {
        val saved = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        id = AuraPaletteId.entries.firstOrNull { it.name == saved } ?: AuraPaletteId.SLATE
    }

    fun select(context: Context, newId: AuraPaletteId) {
        id = newId
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, newId.name).apply()
    }
}

// Palette-driven colours (read through the active palette).
val AuraBackgroundTop: Color get() = AuraPalette.current.statusBar
val AuraBackgroundBottom: Color get() = AuraPalette.current.navigationBar
val AuraNavPill: Color get() = AuraPalette.current.navPill
val AuraPill: Color get() = AuraPalette.current.pill
val AuraBackground: Color get() = AuraPalette.current.background
val AuraBackgroundGradient: Brush
    get() = Brush.linearGradient(colors = listOf(AuraPalette.current.diagonalStart, AuraPalette.current.diagonalEnd))

// Surfaces, accent and text — all from the active palette.
val AuraAccent: Color get() = AuraPalette.current.accent
val AuraNavActiveBtn: Color get() = AuraPalette.current.accent.copy(alpha = 0.7f)
val AuraCard: Color get() = AuraPalette.current.card
val AuraSurface: Color get() = AuraPalette.current.card
val AuraSurfaceCard: Color get() = AuraPalette.current.card
val AuraSurfaceVariant: Color get() = AuraPalette.current.surfaceDeep
val AuraOrange: Color get() = AuraPalette.current.accent
val AuraOrangeAccent: Color get() = AuraPalette.current.accent
/** Text and icons on an orange (accent) surface. */
val AuraOnAccent: Color get() = AuraPalette.current.onAccent
val AuraTextPrimary: Color get() = AuraPalette.current.textPrimary
val AuraTextSecondary: Color get() = AuraPalette.current.textSecondary
val AuraBorderGlass: Color get() = AuraPalette.current.border
val AuraFieldBorder: Color get() = AuraPalette.current.fieldBorder
val AuraStatusGreen: Color get() = AuraPalette.current.statusGreen

// Fixed colours shared by both palettes.
val AuraOrangeLight = Color(0xFFFF8533)
val AuraLime = Color(0xFFC4E879)

fun Modifier.auraBackground(): Modifier = drawBehind {
    val p = AuraPalette.current
    drawRect(
        Brush.linearGradient(
            colors = listOf(p.diagonalStart, p.diagonalEnd),
            start = Offset.Zero,
            end = Offset(size.width, size.height)
        )
    )
    drawRect(
        Brush.linearGradient(
            colors = listOf(p.counterStart, p.counterEnd),
            start = Offset(size.width, 0f),
            end = Offset(0f, size.height)
        ),
        alpha = p.counterAlpha
    )
    drawRect(
        Brush.verticalGradient(colors = listOf(p.verticalTop, p.verticalBottom)),
        alpha = p.verticalAlpha
    )
}
