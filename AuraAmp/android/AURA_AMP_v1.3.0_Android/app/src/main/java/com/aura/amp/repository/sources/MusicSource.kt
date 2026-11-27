package com.aura.amp.repository.sources

import android.content.Context

/**
 * A streaming service used as a *catalog* source: it supplies the user's playlists and liked songs, and every song is
 * matched to Deezer by [DeezerMatcher] so it plays through the normal Media3 queue (Android Auto, Cast, AuraConnect,
 * downloads). None of these services gives third-party apps audio, so a source never returns stream URLs.
 */
interface MusicSource {
    /** Stable key, also used as the playlist subtitle tag and match-cache namespace: spotify | apple_music | youtube_music. */
    val key: String
    val displayName: String

    /** What [likedTracks] returns, as shown on the import button. */
    val likedLabel: String get() = "Liked songs"

    /** True when the account part (playlists / liked songs) can be read. Link import may work without it. */
    fun isConnected(context: Context): Boolean

    /** True when the build has the keys this source needs (client id, developer token, API key). */
    fun isConfigured(): Boolean

    suspend fun playlists(context: Context): SourceResult<List<SourcePlaylist>>
    suspend fun playlistTracks(context: Context, playlistId: String): SourceResult<List<SourceTrack>>
    suspend fun likedTracks(context: Context): SourceResult<List<SourceTrack>>

    /** The playlist id inside a share link for this service, or null when the link belongs to another service. */
    fun playlistIdFromLink(link: String): String?

    /** Name of a playlist reached through a share link (used as the local playlist name). */
    suspend fun playlistName(context: Context, playlistId: String): String? = null

    fun disconnect(context: Context)
}

/** A song as the source describes it, before matching. [isrc] is the strongest match key when present. */
data class SourceTrack(
    val sourceId: String,
    val title: String,
    val artist: String,
    val album: String = "",
    val durationSeconds: Int = 0,
    val isrc: String = "",
    val coverUrl: String = "",
)

data class SourcePlaylist(
    val id: String,
    val name: String,
    val trackCount: Int = 0,
    val coverUrl: String = "",
    /** False when the service refuses to hand this playlist's songs to the app (shown, but import disabled). */
    val importable: Boolean = true,
    val note: String = "",
)

sealed class SourceResult<out T> {
    data class Ok<T>(val value: T) : SourceResult<T>()
    data class Err(val reason: String) : SourceResult<Nothing>()
}

object MusicSources {
    val all: List<MusicSource> get() = listOf(SpotifySource, AppleMusicSource, YouTubeMusicSource)

    fun byKey(key: String): MusicSource? = all.firstOrNull { it.key == key }

    /** The source a pasted share link belongs to, with the playlist id it points at. */
    fun resolveLink(link: String): Pair<MusicSource, String>? {
        for (source in all) {
            val id = source.playlistIdFromLink(link.trim()) ?: continue
            return source to id
        }
        return null
    }
}
