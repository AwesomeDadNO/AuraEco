package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.TrackItem

data class EclipseStatus(
    val connected: Boolean = false,
    val maskedToken: String = "",
    val statusMessage: String = "Ingen Deezer ARL tilkoblet (30s forhåndsvisning aktiv)",
)

data class ArtistShowcaseData(
    val artistId: String,
    val name: String,
    val imageUrl: String,
    val fansCount: Long = 0L,
    val newRelease: TrackItem? = null,
    val topTracks: List<TrackItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
)

data class CatalogSearchResults(
    val tracks: List<TrackItem> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
    val artists: List<ArtistSummary> = emptyList(),
)

interface CatalogGateway {
    val eclipseStatus: StateFlow<EclipseStatus>

    suspend fun validateAndSaveArl(arlToken: String): Result<EclipseStatus>
    suspend fun clearArl()
    suspend fun resolveStreamUrl(track: TrackItem): String
    suspend fun loadArtistShowcase(artistName: String, artistId: String = ""): ArtistShowcaseData?
    suspend fun loadAlbumTracks(albumId: String, albumTitle: String, artistName: String, fallbackCover: String = ""): List<TrackItem>
    suspend fun fetchItunesTopSongs(country: String = "no", limit: Int = 20): List<TrackItem>
    suspend fun fetchItunesTopAlbums(country: String = "no", limit: Int = 12): List<AlbumItem>
    suspend fun searchCatalog(query: String): CatalogSearchResults
}

object NoOpCatalogGateway : CatalogGateway {
    private val _eclipse = MutableStateFlow(EclipseStatus())
    override val eclipseStatus: StateFlow<EclipseStatus> = _eclipse.asStateFlow()

    override suspend fun validateAndSaveArl(arlToken: String): Result<EclipseStatus> =
        Result.failure(UnsupportedOperationException("Ingen Eclipse-klient i forhåndsvisningsmodus"))

    override suspend fun clearArl() = Unit
    override suspend fun resolveStreamUrl(track: TrackItem): String =
        track.streamUrl.ifBlank { track.previewUrl }

    override suspend fun loadArtistShowcase(artistName: String, artistId: String): ArtistShowcaseData? = null
    override suspend fun loadAlbumTracks(albumId: String, albumTitle: String, artistName: String, fallbackCover: String): List<TrackItem> = emptyList()
    override suspend fun fetchItunesTopSongs(country: String, limit: Int): List<TrackItem> = emptyList()
    override suspend fun fetchItunesTopAlbums(country: String, limit: Int): List<AlbumItem> = emptyList()
    override suspend fun searchCatalog(query: String): CatalogSearchResults = CatalogSearchResults()
}
