package no.aura.amp.tv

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
import java.util.concurrent.atomic.AtomicReference
import no.aura.amp.desktop.core.CompanionTrack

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
                    playlist,
                    state.positionMs,
                    state.durationMs,
                    playlistCount,
                )
                repeat(2) { index ->
                    val track = upcoming.getOrNull(index)
                    row.addAll(listOf(track?.title, track?.artist, track?.artwork, track?.durationMs ?: 0L))
                }
                addRow(row)
            }
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = context ?: return Bundle.EMPTY
        val trusted = app.packageManager.checkSignatures(Binder.getCallingUid(), app.applicationInfo.uid) == PackageManager.SIGNATURE_MATCH
        if (!trusted || method !in actions || snapshot.get() == null || handleAction == null) return Bundle.EMPTY
        Handler(Looper.getMainLooper()).post {
            if (snapshot.get() != null) handleAction?.invoke(method)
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
            val positionMs: Long,
            val durationMs: Long,
        )

        private val playbackUri = Uri.parse("content://no.aura.amp.tv.companion/playback")
        private val actions = setOf("play", "pause", "previous", "next")
        private val snapshot = AtomicReference<Playback?>()

        @Volatile var upcoming: List<CompanionTrack> = emptyList()
        @Volatile var playlist: String? = null
        @Volatile var playlistCount: Int = 0
        private val columns = arrayOf(
            "title", "artist", "playing", "artwork", "transport", "playlist",
            "position_ms", "duration_ms", "playlist_count",
            "next1_title", "next1_artist", "next1_artwork", "next1_duration_ms",
            "next2_title", "next2_artist", "next2_artwork", "next2_duration_ms",
        )
        var handleAction: ((String) -> Unit)? = null

        fun publish(
            title: String?,
            artist: String?,
            playing: Boolean,
            artwork: String? = null,
            positionMs: Long = 0L,
            durationMs: Long = 0L,
        ) {
            snapshot.set(title?.trim()?.take(256)?.takeIf(String::isNotBlank)?.let {
                Playback(
                    title = it,
                    artist = artist.orEmpty().trim().take(256),
                    playing = playing,
                    artwork = artwork.orEmpty().take(2048),
                    positionMs = positionMs.coerceAtLeast(0L),
                    durationMs = durationMs.coerceAtLeast(0L),
                )
            })
        }
    }
}
