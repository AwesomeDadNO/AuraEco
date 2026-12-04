package no.aura.box

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import no.aura.box.ui.AuraAmpGlyph
import no.aura.box.ui.Brand

interface AuraAmpCompanion {
    suspend fun installed(): Boolean
    suspend fun widget(): AuraAmpWidgetState?
    fun open(): Boolean
}

@Immutable
data class AuraAmpWidgetState(val title: String, val artist: String, val playing: Boolean)

@Immutable
data class AuraAmpAvailability(val installed: Boolean = false, val playback: AuraAmpWidgetState? = null)

@Composable
fun rememberAuraAmp(companion: AuraAmpCompanion?, showPlayback: Boolean = false): AuraAmpAvailability =
    produceState(AuraAmpAvailability(), companion, showPlayback) {
        if (companion == null) {
            value = AuraAmpAvailability()
            return@produceState
        }
        while (true) {
            val installed = readCompanion { companion.installed() } == true
            val playback = if (installed && showPlayback) readCompanion { companion.widget() } else null
            value = AuraAmpAvailability(installed, playback)
            delay(if (installed && showPlayback) 3_000L else 8_000L)
        }
    }.value

private suspend fun <T> readCompanion(read: suspend () -> T): T? = try {
    read()
} catch (cancel: CancellationException) {
    throw cancel
} catch (_: Exception) {
    null
}

@Composable
fun AuraAmpHomeWidget(companion: AuraAmpCompanion, playback: AuraAmpWidgetState?, modifier: Modifier = Modifier) {
    val label = when (playback?.playing) {
        true -> t("Now playing")
        false -> t("Continue listening")
        null -> "AuraAmp"
    }
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = { companion.open() }, modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.hasFocus },
        shape = RoundedCornerShape(16.dp), border = if (focused) BorderStroke(2.dp, Brand) else null,
        color = MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(AuraAmpGlyph, contentDescription = null, tint = Brand)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(playback?.title ?: t("Open AuraAmp"), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                playback?.artist?.takeIf(String::isNotBlank)?.let {
                    Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
