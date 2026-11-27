package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.ArtistEvent
import com.aura.amp.data.ArtistInfo
import com.aura.amp.data.ArtistLinks
import com.aura.amp.data.MusicVideo
import com.aura.amp.data.RelatedArtist
import com.aura.amp.data.Release
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/** Everything the artist page shows from Deezer. */
data class ArtistPage(
    val info: ArtistInfo?,
    val top: List<Track>,
    val releases: List<Release>,
    val related: List<RelatedArtist>
)

/**
 * Loads artist-page data and keeps it in memory for the session, so the "Show all" sub-pages and going back and
 * forth between artist and album pages are instant.
 */
object ArtistRepository {
    private val pages = ConcurrentHashMap<String, ArtistPage>()
    private val videos = ConcurrentHashMap<String, List<MusicVideo>>()
    private val events = ConcurrentHashMap<String, List<ArtistEvent>>()
    private val links = ConcurrentHashMap<String, ArtistLinks>()

    private fun key(name: String, artistId: String = "") =
        if (artistId.isNotBlank()) "deezer:$artistId" else "name:${name.trim().lowercase()}"

    fun cachedPage(name: String, artistId: String = ""): ArtistPage? = pages[key(name, artistId)]
    fun cachedVideos(name: String): List<MusicVideo>? = videos[key(name)]
    fun cachedEvents(name: String): List<ArtistEvent>? = events[key(name)]
    fun cachedLinks(name: String): ArtistLinks? = links[key(name)]

    suspend fun page(name: String, artistId: String = ""): ArtistPage = pages[key(name, artistId)] ?: withContext(Dispatchers.IO) {
        val id = artistId.takeIf { it.isNotBlank() } ?: DeezerApi.findArtistId(name)
        if (id == null) ArtistPage(null, emptyList(), emptyList(), emptyList())
        else {
            val info = DeezerApi.artistInfo(id)
            val displayName = info?.name ?: name
            ArtistPage(
                info = info,
                top = DeezerApi.artistTop(id, 50),
                releases = DeezerApi.artistReleases(id, displayName),
                related = DeezerApi.relatedArtists(id)
            ).also {
                if (info != null) {
                    pages[key(name, id)] = it
                    if (artistId.isBlank()) pages[key(name)] = it
                }
            }
        }
    }

    suspend fun videos(context: Context, name: String): List<MusicVideo> = videos[key(name)] ?: withContext(Dispatchers.IO) {
        ArtistExtrasApi.musicVideos(context, name).also { if (it.isNotEmpty()) videos[key(name)] = it }
    }

    suspend fun events(context: Context, name: String): List<ArtistEvent> = events[key(name)] ?: withContext(Dispatchers.IO) {
        ArtistExtrasApi.events(context, name).also { if (it.isNotEmpty()) events[key(name)] = it }
    }

    suspend fun links(context: Context, name: String): ArtistLinks = links[key(name)] ?: withContext(Dispatchers.IO) {
        ArtistExtrasApi.links(context, name).also { links[key(name)] = it }
    }
}
