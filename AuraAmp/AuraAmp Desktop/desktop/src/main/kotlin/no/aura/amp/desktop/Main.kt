package no.aura.amp.desktop

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopAuraPlayGateway
import no.aura.amp.desktop.core.DesktopLyricsFetcher
import no.aura.amp.desktop.core.LocalAudioLoader
import no.aura.amp.desktop.ui.AuraAmpApp

fun main() = application {
    val windowState = rememberWindowState(size = DpSize(1360.dp, 860.dp))
    val audioEngine = remember { VlcAudioEngine() }
    val auraCore = remember { DesktopAuraCoreRepository() }
    val auraPlay = remember { DesktopAuraPlayGateway() }
    val lyricsFetcher = remember { DesktopLyricsFetcher() }

    DisposableEffect(Unit) {
        onDispose {
            auraPlay.stop()
            audioEngine.release()
        }
    }

    Window(
        onCloseRequest = {
            auraPlay.stop()
            audioEngine.release()
            exitApplication()
        },
        state = windowState,
        title = "AuraAmp Desktop",
    ) {
        val localTrack by audioEngine.currentTrack.collectAsState()
        val localPos by audioEngine.positionMs.collectAsState()
        val localDur by audioEngine.durationMs.collectAsState()
        val localStatus by audioEngine.status.collectAsState()
        val connectedRemote by auraPlay.connectedDevice.collectAsState()
        val remoteState by auraPlay.remoteState.collectAsState()

        val isRemote = connectedRemote != null
        val nowTitle = if (isRemote) remoteState?.title.orEmpty() else localTrack?.title.orEmpty()
        val nowArtist = if (isRemote) remoteState?.artist.orEmpty() else localTrack?.artist.orEmpty()
        val nowDurationMs = if (isRemote) (remoteState?.durationMs ?: 0L) else localDur
        val nowPositionMs = if (isRemote) (remoteState?.positionMs ?: 0L) else localPos
        val nowPlaying = if (isRemote) {
            remoteState?.playing == true
        } else {
            localStatus == PlaybackStatus.PLAYING || localStatus == PlaybackStatus.BUFFERING
        }

        DesktopMediaKeys(
            title = nowTitle,
            artist = nowArtist,
            durationMs = nowDurationMs,
            positionMs = nowPositionMs,
            isPlaying = nowPlaying,
            onTogglePlay = { if (isRemote) auraPlay.togglePlay() else audioEngine.togglePlayPause() },
            onPlay = { if (isRemote) auraPlay.play() else audioEngine.play() },
            onPause = { if (isRemote) auraPlay.pause() else audioEngine.pause() },
            onNext = { if (isRemote) auraPlay.next() else audioEngine.next() },
            onPrevious = { if (isRemote) auraPlay.previous() else audioEngine.previous() },
        )

        AuraAmpApp(
            audioEngine = audioEngine,
            auraCore = auraCore,
            auraPlay = auraPlay,
            lyricsFetcher = lyricsFetcher,
            onPickLocalAudioFiles = LocalAudioLoader::pickLocalAudioFiles,
        )
    }
}
