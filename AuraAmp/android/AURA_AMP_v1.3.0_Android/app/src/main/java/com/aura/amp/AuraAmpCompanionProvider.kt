package com.aura.amp

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.aura.amp.player.AudioPlayerManager
import java.util.concurrent.atomic.AtomicReference

/** Playback snapshot and transport for AuraBox apps signed with the same certificate. */
class AuraAmpCompanionProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (uri != playbackUri) return null
        return MatrixCursor(columns, 1).apply {
            snapshot.get()?.let { state ->
                val row = mutableListOf<Any?>(
                    state.title,
                    state.artist,
                    if (state.playing) 1 else 0,
                    state.artwork,
                    1,
                    state.playlist,
                    state.positionMs,
                    state.durationMs,
                    state.playlistCount,
                )
                repeat(2) { index ->
                    val track = state.upcoming.getOrNull(index)
                    row.addAll(listOf(track?.first, track?.second, track?.third, 0L))
                }
                addRow(row)
            }
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = context ?: return Bundle.EMPTY
        val trusted = app.packageManager.checkSignatures(Binder.getCallingUid(), app.applicationInfo.uid) == PackageManager.SIGNATURE_MATCH
        if (!trusted || method !in actions || snapshot.get() == null) return Bundle.EMPTY
        Handler(Looper.getMainLooper()).post {
            if (snapshot.get() != null) when (method) {
                "play" -> if (!AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause() else Unit
                "pause" -> if (AudioPlayerManager.isPlaying.value) AudioPlayerManager.togglePlayPause() else Unit
                "previous" -> AudioPlayerManager.previous()
                "next" -> AudioPlayerManager.next()
                else -> Unit
            }
        }
        return Bundle().apply { putBoolean("accepted", true) }
    }

    override fun getType(uri: Uri): String? =
        if (uri == playbackUri) "vnd.android.cursor.item/vnd.com.aura.amp.playback" else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private data class Playback(
            val title: String,
            val artist: String,
            val playing: Boolean,
            val artwork: String,
            val upcoming: List<Triple<String, String, String>>,
            val playlist: String?,
            val positionMs: Long,
            val durationMs: Long,
            val playlistCount: Int,
        )

        private val columns = arrayOf(
            "title", "artist", "playing", "artwork", "transport", "playlist",
            "position_ms", "duration_ms", "playlist_count",
            "next1_title", "next1_artist", "next1_artwork", "next1_duration_ms",
            "next2_title", "next2_artist", "next2_artwork", "next2_duration_ms",
        )

        private val playbackUri = Uri.parse("content://com.aura.amp.companion/playback")
        private val actions = setOf("play", "pause", "previous", "next")
        private val snapshot = AtomicReference<Playback?>()

        @JvmStatic
        @JvmOverloads
        fun publish(
            title: String?,
            artist: String?,
            playing: Boolean,
            artwork: String? = null,
            upcoming: List<Triple<String, String, String>>? = null,
            playlist: String? = null,
            positionMs: Long = -1L,
            durationMs: Long = -1L,
            playlistCount: Int = -1,
        ) {
            snapshot.updateAndGet { previous ->
                title?.trim()?.take(256)?.takeIf(String::isNotBlank)?.let {
                    val matching = previous?.takeIf { state -> state.title == it }
                    Playback(
                        title = it,
                        artist = artist.orEmpty().trim().take(256),
                        playing = playing,
                        artwork = artwork?.take(2048) ?: matching?.artwork.orEmpty(),
                        upcoming = upcoming ?: matching?.upcoming.orEmpty(),
                        playlist = if (upcoming != null) playlist?.take(256) else matching?.playlist,
                        positionMs = if (positionMs >= 0L) positionMs else (matching?.positionMs ?: 0L),
                        durationMs = if (durationMs > 0L) durationMs else (matching?.durationMs ?: 0L),
                        playlistCount = if (playlistCount >= 0) playlistCount else (matching?.playlistCount ?: 0),
                    )
                }
            }
        }
    }
}
