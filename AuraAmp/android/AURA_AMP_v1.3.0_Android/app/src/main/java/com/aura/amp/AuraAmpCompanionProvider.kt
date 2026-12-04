package com.aura.amp

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import java.util.concurrent.atomic.AtomicReference

/** A read-only playback snapshot for AuraBox apps signed with the same certificate. */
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
        return MatrixCursor(arrayOf("title", "artist", "playing"), 1).apply {
            snapshot.get()?.let { state -> addRow(arrayOf<Any>(state.title, state.artist, if (state.playing) 1 else 0)) }
        }
    }

    override fun getType(uri: Uri): String? =
        if (uri == playbackUri) "vnd.android.cursor.item/vnd.com.aura.amp.playback" else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()

    companion object {
        private data class Playback(val title: String, val artist: String, val playing: Boolean)

        private val playbackUri = Uri.parse("content://com.aura.amp.companion/playback")
        private val snapshot = AtomicReference<Playback?>()

        @JvmStatic
        fun publish(title: String?, artist: String?, playing: Boolean) {
            snapshot.set(title?.trim()?.take(256)?.takeIf(String::isNotBlank)?.let {
                Playback(it, artist.orEmpty().trim().take(256), playing)
            })
        }
    }
}
