package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * "A video is on screen" for the whole app, whichever player shows it (AuraBox's own, the TV launcher's film/series
 * player …). Ambient mode never starts while this is active, and closes if a video starts.
 */
object VideoActivity {
    private var count by mutableIntStateOf(0)
    val active: Boolean get() = count > 0
    fun begin() { count++ }
    fun end() { count = (count - 1).coerceAtLeast(0) }
}
