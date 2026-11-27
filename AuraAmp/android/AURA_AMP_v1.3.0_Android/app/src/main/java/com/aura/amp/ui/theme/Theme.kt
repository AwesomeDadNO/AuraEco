package com.aura.amp.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private fun darkScheme() = darkColorScheme(
    primary = AuraOrangeAccent,
    secondary = AuraOrangeLight,
    background = AuraBackground,
    surface = AuraSurfaceCard,
    onPrimary = AuraOnAccent,
    onSecondary = AuraTextPrimary,
    onBackground = AuraTextPrimary,
    onSurface = AuraTextPrimary,
)

@Composable
fun AuraAmpTheme(
    content: @Composable () -> Unit
) {
    val view = LocalView.current
    // Reading the palette id here recomposes the theme (and system bar colours) when it is switched.
    val paletteId = AuraPalette.id
    val DarkColorScheme = remember(paletteId) { darkScheme() }
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as Activity).window
            window.statusBarColor = AuraBackgroundTop.toArgb()
            window.navigationBarColor = AuraBackgroundBottom.toArgb()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.isNavigationBarContrastEnforced = false
            }
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = false
                isAppearanceLightNavigationBars = false
            }
        }
    }

    MaterialTheme(
        colorScheme = DarkColorScheme,
        typography = Typography,
        content = content
    )
}
