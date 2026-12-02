package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.data.PlaylistManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Turns a source playlist (or the liked-songs list) into a local AuraAmp playlist of Deezer-matched tracks.
 * Re-importing the same source playlist updates the existing local playlist instead of creating a duplicate.
 */
object SourceImporter {
    private const val PREF = "aura_source_imports"

    sealed class Outcome {
        data class Done(val playlistName: String, val imported: Int, val total: Int, val unmatched: List<SourceTrack>) : Outcome()
        data class Failed(val reason: String) : Outcome()
    }

    const val LIKED_ID = "__liked__"

    suspend fun importPlaylist(
        context: Context,
        source: MusicSource,
        playlistId: String,
        playlistName: String,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): Outcome = withContext(Dispatchers.IO) {
        val fetched = if (playlistId == LIKED_ID) source.likedTracks(context) else source.playlistTracks(context, playlistId)
        val wanted = when (fetched) {
            is SourceResult.Err -> return@withContext Outcome.Failed(fetched.reason)
            is SourceResult.Ok -> fetched.value
        }
        if (wanted.isEmpty()) return@withContext Outcome.Failed("The playlist has no songs")

        val report = DeezerMatcher.matchAll(source.key, wanted, onProgress)
        if (report.matched.isEmpty()) {
            return@withContext Outcome.Failed("None of the ${wanted.size} songs were found on Deezer")
        }

        val localId = localPlaylistFor(context, source, playlistId, playlistName)
        // Mirror the source in its order (songs removed there disappear here too), in a single write.
        withContext(Dispatchers.Main) { PlaylistManager.setPlaylistTracks(context, localId, report.matched) }

        Outcome.Done(playlistName, report.matched.size, wanted.size, report.unmatched)
    }

    /** Import from a pasted Spotify / Apple Music / YouTube share link. */
    suspend fun importLink(context: Context, link: String, onProgress: (Int, Int) -> Unit = { _, _ -> }): Outcome {
        val (source, id) = MusicSources.resolveLink(link)
            ?: return Outcome.Failed("Not a Spotify, Apple Music or YouTube playlist link")
        if (!source.isConfigured()) return Outcome.Failed("${source.displayName} is not set up in this build")
        val name = source.playlistName(context, id) ?: "${source.displayName} playlist"
        return importPlaylist(context, source, id, name, onProgress)
    }

    private fun localPlaylistFor(context: Context, source: MusicSource, sourcePlaylistId: String, name: String): String {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val mapKey = "${source.key}:$sourcePlaylistId"
        val existing = prefs.getString(mapKey, null)
        if (existing != null && PlaylistManager.userPlaylists.value.any { it.id == existing }) return existing
        val title = if (sourcePlaylistId == LIKED_ID) tr("Liked on %s", source.displayName) else name
        val created = PlaylistManager.createPlaylist(context, title, "Imported from ${source.displayName}")
        prefs.edit().putString(mapKey, created.id).apply()
        return created.id
    }
}
