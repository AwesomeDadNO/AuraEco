package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.TrackItem

data class DiscoveredCoreServer(
    val serverId: String,
    val serverName: String,
    val baseUrl: String,
    val apiVersion: Int = 1,
)

data class AuraCoreConnectionInfo(
    val connected: Boolean = false,
    val serverId: String = "",
    val serverName: String = "",
    val baseUrl: String = "",
    val plainUrl: String = "",
    val tlsPinned: Boolean = false,
    val artistsCount: Int = 0,
    val albumsCount: Int = 0,
    val tracksCount: Int = 0,
    val statusMessage: String = "Ikke tilkoblet AuraCore",
)

data class AuraCorePlaylist(
    val id: String,
    val title: String,
    val description: String,
    val coverUrl: String,
    val tracks: List<TrackItem>,
)

data class AuraCoreLibraryData(
    val tracks: List<TrackItem>,
    val albums: List<AlbumItem>,
    val playlists: List<AuraCorePlaylist>,
    val likedTrackIds: Set<String>,
    val followedArtists: Set<String>,
    val connectionInfo: AuraCoreConnectionInfo,
)

interface AuraCoreRepository {
    val connectionInfo: StateFlow<AuraCoreConnectionInfo>

    suspend fun discoverServers(timeoutMs: Long = 3_000L): List<DiscoveredCoreServer>
    suspend fun claimCode(
        baseUrl: String,
        code: String,
        deviceName: String = "AuraAmp Desktop",
    ): Result<AuraCoreConnectionInfo>
    suspend fun loadLibrary(): Result<AuraCoreLibraryData>
    suspend fun search(query: String): Result<List<TrackItem>>
    suspend fun syncLike(track: TrackItem, isLiked: Boolean)
    suspend fun syncFollow(artistName: String, imageUrl: String, following: Boolean)
    suspend fun unpair()
}

object NoOpAuraCoreRepository : AuraCoreRepository {
    private val _info = MutableStateFlow(AuraCoreConnectionInfo())
    override val connectionInfo: StateFlow<AuraCoreConnectionInfo> = _info.asStateFlow()

    override suspend fun discoverServers(timeoutMs: Long): List<DiscoveredCoreServer> = emptyList()
    override suspend fun claimCode(baseUrl: String, code: String, deviceName: String): Result<AuraCoreConnectionInfo> =
        Result.failure(UnsupportedOperationException("Ingen AuraCore-klient i forhåndsvisningsmodus"))
    override suspend fun loadLibrary(): Result<AuraCoreLibraryData> =
        Result.failure(UnsupportedOperationException("Ikke tilkoblet"))
    override suspend fun search(query: String): Result<List<TrackItem>> = Result.success(emptyList())
    override suspend fun syncLike(track: TrackItem, isLiked: Boolean) = Unit
    override suspend fun syncFollow(artistName: String, imageUrl: String, following: Boolean) = Unit
    override suspend fun unpair() = Unit
}
