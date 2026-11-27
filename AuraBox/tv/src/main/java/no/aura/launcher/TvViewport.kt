package no.aura.launcher

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density

private const val DesignWidth = 1440f
private const val DesignHeight = 810f
private const val TvScale = 1.16f

internal fun tvViewportDensity(widthPx: Int, heightPx: Int, defaultDensity: Float): Float =
    if (widthPx > 0 && heightPx > 0) minOf(widthPx / DesignWidth, heightPx / DesignHeight) * TvScale
    else defaultDensity

/** Use a stable TV canvas even when Android reports a different display density or output resolution. */
@Composable
internal fun TvViewport(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val system = LocalDensity.current
        val density = if (constraints.hasBoundedWidth && constraints.hasBoundedHeight) {
            tvViewportDensity(constraints.maxWidth, constraints.maxHeight, system.density)
        } else system.density
        CompositionLocalProvider(LocalDensity provides Density(density, system.fontScale), content = content)
    }
}
