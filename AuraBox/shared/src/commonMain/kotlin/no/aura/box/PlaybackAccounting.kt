package no.aura.box

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.delay
import kotlin.time.TimeSource

enum class PlaybackMedium { Movie, Series, Music }

val LocalPlaybackAccounting = staticCompositionLocalOf<((PlaybackMedium, Long) -> Unit)?> { null }

/** Count time spent playing, independently of seek position and duration metadata. */
@Composable
fun RecordPlayback(playing: Boolean, medium: PlaybackMedium?) {
    val record = LocalPlaybackAccounting.current ?: return
    LaunchedEffect(playing, medium, record) {
        if (!playing || medium == null) return@LaunchedEffect
        val start = TimeSource.Monotonic.markNow()
        var recorded = 0L
        fun flush() {
            val current = start.elapsedNow().inWholeSeconds
            if (current > recorded) {
                record(medium, current - recorded)
                recorded = current
            }
        }
        try {
            while (true) {
                delay(5_000)
                flush()
            }
        } finally {
            flush()
        }
    }
}
