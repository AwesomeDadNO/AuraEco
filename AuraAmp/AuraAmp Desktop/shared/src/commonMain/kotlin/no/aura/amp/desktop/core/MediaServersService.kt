package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.TrackItem

enum class MediaServerKind(val label: String) {
    PLEX("Plex"),
    JELLYFIN("Jellyfin"),
    EMBY("Emby"),
}

data class MediaServerStatus(
    val kind: MediaServerKind,
    val connected: Boolean = false,
    val serverUrl: String = "",
    val userName: String = "",
    val tracksCount: Int = 0,
    val statusMessage: String = "Ikke tilkoblet",
)

data class PlexPinState(
    val pinId: Long,
    val code: String,
)

interface MediaServersGateway {
    val plexStatus: StateFlow<MediaServerStatus>
    val jellyfinStatus: StateFlow<MediaServerStatus>
    val embyStatus: StateFlow<MediaServerStatus>
    val allTracks: StateFlow<List<TrackItem>>

    suspend fun startPlexPin(): Result<PlexPinState>
    suspend fun pollPlexPin(pinId: Long): Result<MediaServerStatus>
    suspend fun connectJellyfin(baseUrl: String, username: String, password: String): Result<MediaServerStatus>
    suspend fun connectEmby(baseUrl: String, username: String, password: String): Result<MediaServerStatus>
    suspend fun refreshConnectedServers(): List<TrackItem>
    suspend fun disconnect(kind: MediaServerKind)
}

object NoOpMediaServersGateway : MediaServersGateway {
    private val _plex = MutableStateFlow(MediaServerStatus(MediaServerKind.PLEX))
    override val plexStatus: StateFlow<MediaServerStatus> = _plex.asStateFlow()
    private val _jellyfin = MutableStateFlow(MediaServerStatus(MediaServerKind.JELLYFIN))
    override val jellyfinStatus: StateFlow<MediaServerStatus> = _jellyfin.asStateFlow()
    private val _emby = MutableStateFlow(MediaServerStatus(MediaServerKind.EMBY))
    override val embyStatus: StateFlow<MediaServerStatus> = _emby.asStateFlow()
    private val _tracks = MutableStateFlow<List<TrackItem>>(emptyList())
    override val allTracks: StateFlow<List<TrackItem>> = _tracks.asStateFlow()

    override suspend fun startPlexPin(): Result<PlexPinState> = Result.failure(UnsupportedOperationException())
    override suspend fun pollPlexPin(pinId: Long): Result<MediaServerStatus> = Result.failure(UnsupportedOperationException())
    override suspend fun connectJellyfin(baseUrl: String, username: String, password: String): Result<MediaServerStatus> =
        Result.failure(UnsupportedOperationException())
    override suspend fun connectEmby(baseUrl: String, username: String, password: String): Result<MediaServerStatus> =
        Result.failure(UnsupportedOperationException())
    override suspend fun refreshConnectedServers(): List<TrackItem> = emptyList()
    override suspend fun disconnect(kind: MediaServerKind) = Unit
}
