package com.aura.amp

import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import no.aura.cortex.AuraConnectCommandException
import no.aura.cortex.AuraConnectContract
import no.aura.cortex.AuraCortex
import no.aura.cortex.AuraPlayEvents
import no.aura.cortex.AuraPlaySource
import no.aura.cortex.AuraPlaybackCommandHandler
import no.aura.cortex.AuraPlaybackTarget
import no.aura.cortex.AuraTrackReference
import no.aura.cortex.CallError

/**
 * AuraPlay receiver on the phone: a paired pad, desktop or TV can cast music here and control the phone's player
 * (AuraPlay is any-to-any). Commands arrive on the main thread (AuraConnect's callback executor), like Media3 wants.
 */
object AuraPlayReceiver {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var watcher: Job? = null
    private var events: AuraPlayEvents? = null

    fun start() {
        if (events != null) return
        val connect = AuraCortex.connect
        val handler = AuraPlaybackCommandHandler { target }
        AuraPlaybackCommandHandler.PLAYBACK_OPERATIONS.forEach { op ->
            connect.registerSimpleCommand(op, AuraConnectContract.permissionFor(op)) { ctx -> handler.execute(ctx) }
        }
        events = AuraPlayEvents(connect, { target.snapshot() }).also { it.register() }
        watcher = scope.launch {
            combine(AudioPlayerManager.currentTrack, AudioPlayerManager.isPlaying, AudioPlayerManager.queue,
                AudioPlayerManager.shuffle, AudioPlayerManager.repeatMode) { t, p, q, s, r -> listOf(t?.id, p, q.size, s, r) }
                .distinctUntilChanged()
                .collect { events?.changed(target.snapshot()) }
        }
        scope.launch {
            while (isActive) {
                delay(5_000)
                if (AudioPlayerManager.isPlaying.value) events?.changed(target.snapshot())
            }
        }
    }

    private val target = object : AuraPlaybackTarget {
        override fun resume() { if (!AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause() }
        override fun pause() { if (AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause() }
        override fun next() = AudioPlayerManager.next()
        override fun previous() = AudioPlayerManager.previous()
        override fun seek(positionMs: Long) {
            val d = AudioPlayerManager.durationMs.value
            if (d > 0) AudioPlayerManager.seekToFraction((positionMs.toFloat() / d).coerceIn(0f, 1f))
        }
        override fun setShuffle(on: Boolean?) {
            if (on == null || on != AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
        }
        override fun setRepeat(on: Boolean?) {
            val next = when (on) {
                true -> RepeatMode.ALL
                false -> RepeatMode.OFF
                null -> when (AudioPlayerManager.repeatMode.value) {
                    RepeatMode.OFF -> RepeatMode.ALL
                    RepeatMode.ALL -> RepeatMode.ONE
                    RepeatMode.ONE -> RepeatMode.OFF
                }
            }
            AudioPlayerManager.setRepeatMode(next)
        }
        override fun setRepeatMode(mode: String) {
            AudioPlayerManager.setRepeatMode(RepeatMode.fromWire(mode, null))
        }
        override fun add(track: AuraTrackReference, position: String) {
            val t = track.toTrack()
            if (position == "next") AudioPlayerManager.playNext(t) else AudioPlayerManager.addToQueue(t)
        }
        override fun removeFromQueue(index: Int) =
            throw AuraConnectCommandException(CallError.UNKNOWN_OPERATION, "Not available on this phone yet")
        override fun moveInQueue(from: Int, to: Int) =
            throw AuraConnectCommandException(CallError.UNKNOWN_OPERATION, "Not available on this phone yet")
        override fun clearQueue() = AudioPlayerManager.clearQueue()
        override fun handoff(track: AuraTrackReference, upcoming: List<AuraTrackReference>, positionMs: Long) {
            // Something is cast to this phone: if the phone was itself casting elsewhere, it plays here again.
            if (AuraConnectManager.isCasting) AuraConnectManager.playOnPhone(handBack = false)
            AudioPlayerManager.playQueue((listOf(track) + upcoming).map { it.toTrack() }, 0, null, positionMs)
        }
        override fun snapshot(): Map<String, Any?> {
            val t = AudioPlayerManager.currentTrack.value
            val (upNext, _) = AudioPlayerManager.remainingQueue()
            val repeatMode = AudioPlayerManager.repeatMode.value
            return mapOf(
                "title" to t?.title.orEmpty(), "artist" to t?.artist.orEmpty(), "album" to t?.album.orEmpty(),
                "cover" to t?.coverUrl?.takeIf { it.startsWith("https://") }.orEmpty(),
                "playing" to AudioPlayerManager.isPlaying.value,
                "positionMs" to AudioPlayerManager.currentPositionMs(), "durationMs" to AudioPlayerManager.durationMs.value,
                "index" to 0, "queueOffset" to 0, "queueSize" to upNext.size,
                "shuffle" to AudioPlayerManager.shuffle.value,
                "repeat" to (repeatMode != RepeatMode.OFF),
                "repeatMode" to repeatMode.wireValue,
                "auraplay" to AuraConnectContract.AURAPLAY_VERSION,
                "queue" to upNext.take(40).map { mapOf("id" to it.wireId(), "title" to it.title, "artist" to it.artist,
                    "cover" to it.coverUrl.takeIf { c -> c.startsWith("https://") }.orEmpty()) },
            )
        }
    }

    /** Wire → phone track. Deezer plays by id; anything else is matched on Deezer by artist + title when played. */
    private fun AuraTrackReference.toTrack(): Track {
        val deezerId = (sourceRef ?: id.removePrefix("deezer:")).takeIf {
            (source == null || source == AuraPlaySource.DEEZER) && it.isNotEmpty() && it.all(Char::isDigit)
        }
        return Track(
            id = deezerId ?: "cast:${source ?: "catalog"}:$id", title = title, artist = artist, album = album.orEmpty(),
            coverUrl = cover.orEmpty(), origin = "deezer", durationSeconds = (durationMs / 1000).toInt(),
        )
    }

    /** The id a controller sees for a phone track (matches AuraBox's convention for Deezer). */
    private fun Track.wireId() = if (origin == "deezer" && id.all(Char::isDigit)) "deezer:$id" else id
}
