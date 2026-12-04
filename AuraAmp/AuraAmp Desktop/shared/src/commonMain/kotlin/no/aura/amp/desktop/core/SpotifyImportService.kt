package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.TrackItem

data class SpotifyAuthStatus(
    val connected: Boolean = false,
    val userName: String = "",
    val redirectUri: String = SPOTIFY_DESKTOP_REDIRECT_URI,
    val statusMessage: String = "Koble til Spotify for å importere spillelister",
)

data class SpotifyPlaylistSummary(
    val id: String,
    val name: String,
    val trackCount: Int,
    val coverUrl: String = "",
    val importable: Boolean = true,
    val note: String = "",
)

data class SpotifyImportResult(
    val playlistName: String,
    val tracks: List<TrackItem>,
    val totalInSpotify: Int,
    val matchedCount: Int,
)

const val SPOTIFY_CLIENT_ID = "a9afa6f845ee4b99b0e903186d7e03e3"
const val SPOTIFY_DESKTOP_REDIRECT_URI = "http://127.0.0.1:47139/callback"

interface SpotifyImportGateway {
    val authStatus: StateFlow<SpotifyAuthStatus>
    val playlists: StateFlow<List<SpotifyPlaylistSummary>>

    suspend fun startOAuthLogin(): Result<SpotifyAuthStatus>
    suspend fun fetchPlaylists(): Result<List<SpotifyPlaylistSummary>>
    suspend fun importPlaylist(
        playlistIdOrUrl: String,
        fallbackName: String = "Spotify-spilleliste",
        catalog: CatalogGateway,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<SpotifyImportResult>
    suspend fun importLikedSongs(
        catalog: CatalogGateway,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): Result<SpotifyImportResult>
    fun disconnect()
}

object NoOpSpotifyImportGateway : SpotifyImportGateway {
    private val _status = MutableStateFlow(SpotifyAuthStatus())
    override val authStatus: StateFlow<SpotifyAuthStatus> = _status.asStateFlow()
    private val _playlists = MutableStateFlow<List<SpotifyPlaylistSummary>>(emptyList())
    override val playlists: StateFlow<List<SpotifyPlaylistSummary>> = _playlists.asStateFlow()

    override suspend fun startOAuthLogin(): Result<SpotifyAuthStatus> =
        Result.failure(UnsupportedOperationException("Ingen Spotify-klient i forhåndsvisningsmodus"))
    override suspend fun fetchPlaylists(): Result<List<SpotifyPlaylistSummary>> = Result.success(emptyList())
    override suspend fun importPlaylist(
        playlistIdOrUrl: String,
        fallbackName: String,
        catalog: CatalogGateway,
        onProgress: (Int, Int) -> Unit,
    ): Result<SpotifyImportResult> = Result.failure(UnsupportedOperationException("Ikke tilgjengelig"))
    override suspend fun importLikedSongs(
        catalog: CatalogGateway,
        onProgress: (Int, Int) -> Unit,
    ): Result<SpotifyImportResult> = Result.failure(UnsupportedOperationException("Ikke tilgjengelig"))
    override fun disconnect() = Unit
}
