package no.aura.box.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import no.aura.box.t

enum class AuraAppearance(
    val label: String,
    val top: Color,
    val background: Color,
    val surface: Color,
    val panel: Color,
    val pill: Color,
    val menu: Color,
) {
    Classic("Classic", Color(0xFF072722), Color(0xFF0D0D0F), Color(0xFF242424),
        Color(0xFF322D2A), Color(0xFF242424), Color(0xFF322D2A)),
    Slate("Slate", Color(0xFF202B30), Color(0xFF0E1518), Color(0xFF242D31),
        Color(0xFF252E32), Color(0xFF2A2D2F), Color(0xFF0E1518));

    val splashBackdrop = Brush.verticalGradient(listOf(top, background, background))

    companion object {
        const val profileKey = "appearance"
        fun fromStored(value: String?): AuraAppearance? = entries.firstOrNull { it.name == value }
    }
}

val LocalAuraAppearance = staticCompositionLocalOf { AuraAppearance.Classic }

fun Modifier.auraBackdrop(appearance: AuraAppearance, topOnly: Boolean = false): Modifier = drawWithCache {
    val top = if (appearance == AuraAppearance.Classic) Brush.horizontalGradient(
        0f to Color(0xFF062922), .5f to appearance.top, 1f to Color(0xFF082922),
    ) else null
    val fade = Brush.verticalGradient(listOf(appearance.background.copy(alpha = 0f), appearance.background))
    onDrawBehind {
        if (top != null) {
            drawRect(top)
            if (!topOnly) drawRect(fade)
        } else if (topOnly) drawRect(appearance.top)
        else drawRect(appearance.splashBackdrop)
    }
}

@Composable
fun AuraAppearanceTheme(appearance: AuraAppearance, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val palette = if (appearance == AuraAppearance.Classic) {
        colors.copy(background = appearance.background, surface = appearance.surface,
            surfaceContainer = appearance.menu, surfaceContainerHigh = appearance.menu,
            surfaceContainerHighest = appearance.menu)
    } else colors.copy(background = appearance.background, surface = appearance.surface)
    CompositionLocalProvider(LocalAuraAppearance provides appearance) {
        MaterialTheme(colorScheme = palette, content = content)
    }
}

@Composable
fun ProfileAppearanceField(appearance: AuraAppearance, onChange: (AuraAppearance) -> Unit) {
    Text(t("Appearance"))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AuraAppearance.entries.forEach { option ->
            FilterButton(option.label, appearance == option) { onChange(option) }
        }
    }
}
