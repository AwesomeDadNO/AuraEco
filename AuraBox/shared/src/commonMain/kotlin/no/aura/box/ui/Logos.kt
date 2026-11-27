package no.aura.box.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * The AuraBox mark, white: a ring (the screen, everything in one place) holding five sound bars whose heights draw a
 * play triangle — film and music in one sign.
 */
val AuraBoxMark: ImageVector by lazy {
    ImageVector.Builder("AuraBoxMark", 48.dp, 48.dp, 48f, 48f).apply {
        // Ring with a gap at the top right, like a play/refresh cue.
        path(stroke = SolidColor(Color.White), strokeLineWidth = 3.4f, strokeLineCap = StrokeCap.Round) {
            moveTo(37.6f, 9.6f)
            arcTo(20.5f, 20.5f, 0f, true, false, 44.0f, 22.0f)
        }
        path(fill = SolidColor(Color.White)) { addRoundRect(43.0f, 13.0f, 47.0f, 17.0f, 2.0f) }
        // Five bars: tall on the left, falling to a point on the right = ▶.
        val bars = listOf(15.0f to 22f, 20.5f to 17f, 26.0f to 12f, 31.5f to 7.5f, 37.0f to 3.5f)
        bars.forEach { (x, h) -> path(fill = SolidColor(Color.White)) { addRoundRect(x - 1.9f, 24f - h / 2, x + 1.9f, 24f + h / 2, 1.9f) } }
    }.build()
}

/** AuraAmp in the menu: a symmetric sound wave, filled like the other menu icons. */
val AuraAmpGlyph: ImageVector by lazy {
    ImageVector.Builder("AuraAmpGlyph", 24.dp, 24.dp, 24f, 24f).apply {
        val bars = listOf(3f to 6f, 6.5f to 11f, 10f to 16f, 13.5f to 20f, 17f to 13f, 20.5f to 7f)
        bars.forEach { (x, h) -> path(fill = SolidColor(Color.Black)) { addRoundRect(x - 1.25f, 12f - h / 2, x + 1.25f, 12f + h / 2, 1.25f) } }
    }.build()
}

private fun androidx.compose.ui.graphics.vector.PathBuilder.addRoundRect(l: Float, t: Float, r: Float, b: Float, rad: Float) {
    val rr = minOf(rad, (r - l) / 2, (b - t) / 2)
    moveTo(l + rr, t)
    lineTo(r - rr, t); arcTo(rr, rr, 0f, false, true, r, t + rr)
    lineTo(r, b - rr); arcTo(rr, rr, 0f, false, true, r - rr, b)
    lineTo(l + rr, b); arcTo(rr, rr, 0f, false, true, l, b - rr)
    lineTo(l, t + rr); arcTo(rr, rr, 0f, false, true, l + rr, t)
    close()
}

@Suppress("unused")
private val keepJoin = StrokeJoin.Round
