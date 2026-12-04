package no.aura.box.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import no.aura.box.t

data class EpisodeChapter(val startMs: Long, val endMs: Long, val title: String)

private enum class CuePhase { Waiting, Visible, Finished }

internal fun EpisodeChapter.isSkipChapter(): Boolean =
    introNames.matches(title.trim().lowercase()) || recapNames.matches(title.trim().lowercase())

private val introNames = Regex("(?:intro|opening|opening credits|title sequence|åpning)(?: [0-9]+)?")
private val recapNames = Regex("recap|previously|previously on .+|oppsummering|tidligere")

internal fun nextEpisodeWindow(positionMs: Long, durationMs: Long, creditsStartMs: Long?): Boolean {
    if (durationMs <= 0) return false
    val end = creditsStartMs?.takeIf { it in 1 until durationMs } ?: durationMs
    val start = (end - 15_000L).coerceAtLeast(0L)
    return positionMs in start..minOf(durationMs, start + 30_000L)
}

@Composable
fun rememberNextEpisodeCue(
    episodeKey: Any,
    positionMs: Long,
    durationMs: Long,
    available: Boolean,
    chapters: List<EpisodeChapter> = emptyList(),
): Boolean {
    val credits = chapters.firstOrNull {
        it.title.trim().lowercase() in setOf("credits", "end credits", "closing credits", "rulletekst")
    }?.startMs
    val inWindow = available && nextEpisodeWindow(positionMs, durationMs, credits)
    var phase by remember(episodeKey) { mutableStateOf(CuePhase.Waiting) }
    LaunchedEffect(episodeKey, inWindow) {
        if (inWindow && phase == CuePhase.Waiting) phase = CuePhase.Visible
    }
    LaunchedEffect(episodeKey, phase) {
        if (phase == CuePhase.Visible) {
            delay(30_000L)
            phase = CuePhase.Finished
        }
    }
    return available && inWindow && phase == CuePhase.Visible
}

@Composable
fun EpisodeActionButtons(
    positionMs: Long,
    durationMs: Long,
    chapters: List<EpisodeChapter>,
    seek: (Long) -> Unit,
    playNext: (() -> Unit)?,
    modifier: Modifier = Modifier,
    nextModifier: Modifier = Modifier,
) {
    val skip = chapters.firstOrNull {
        it.isSkipChapter() && it.startMs >= 0 && it.endMs <= durationMs && positionMs in it.startMs until it.endMs
    }
    if (skip == null && playNext == null) return
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (skip != null) {
            val label = if (introNames.matches(skip.title.trim().lowercase())) "Skip intro" else "Skip recap"
            Pill(t(label)) { seek(skip.endMs) }
        }
        if (playNext != null) Pill(t("Play next episode"), Icons.Outlined.PlayArrow,
            modifier = nextModifier, playback = true, onClick = playNext)
    }
}
