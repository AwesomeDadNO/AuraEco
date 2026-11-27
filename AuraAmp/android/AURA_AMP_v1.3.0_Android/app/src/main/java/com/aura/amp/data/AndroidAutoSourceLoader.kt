package com.aura.amp.data

import android.content.Context
import com.aura.amp.repository.EmbyManager
import com.aura.amp.repository.EclipseManager
import com.aura.amp.repository.JellyfinManager
import com.aura.amp.repository.MusicRepository
import com.aura.amp.repository.PlexManager
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Loads one source at a time for the Android Auto catalog; provider APIs and saved accounts remain separate. */
object AndroidAutoSourceLoader {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun load(context: Context, source: String, onLoaded: (List<Track>) -> Unit) {
        val app = context.applicationContext
        scope.launch {
            val tracks = try {
                when (source) {
                    "deezer" -> loadDeezer(app)
                    "plex" -> UserPreferences.getPlexAuthToken(app).takeIf { it.isNotBlank() }
                        ?.let { PlexManager.fetchPlexTracks(it) }.orEmpty()
                    "emby" -> if (UserPreferences.isEmbyConnected(app)) EmbyManager.fetchMusic(
                        UserPreferences.getEmbyServerUrl(app), UserPreferences.getEmbyUserId(app), UserPreferences.getEmbyAccessToken(app)
                    ) else emptyList()
                    "jellyfin" -> if (UserPreferences.isJellyfinConnected(app)) JellyfinManager.fetchMusic(
                        UserPreferences.getJellyfinServerUrl(app), UserPreferences.getJellyfinUserId(app), UserPreferences.getJellyfinAccessToken(app)
                    ) else emptyList()
                    else -> emptyList()
                }
            } catch (_: Exception) { emptyList() }
            onLoaded(tracks.filter { !it.isAlbum && it.streamUrl.isNotBlank() }.distinctBy { it.id })
        }
    }

    /** Resolve the tracks in one AuraAmp playlist without changing their individual source identities. */
    fun loadPlaylist(context: Context, playlistId: String, onLoaded: (List<Track>) -> Unit) {
        val app = context.applicationContext
        scope.launch {
            val tracks = try {
                PlaylistManager.init(app)
                PlaylistManager.tracksOf(playlistId).mapNotNull { track ->
                    if (track.origin == "local" || track.id.startsWith("local:")) return@mapNotNull track
                    if (DownloadManager.isDownloaded(app, track.id)) return@mapNotNull track
                    when (track.origin.lowercase()) {
                        "deezer" -> if (UserPreferences.getDeezerArlToken(app).isBlank()) null else {
                            val fullUrl = EclipseManager.resolveFullStreamUrl(app, track, track.streamUrl.ifBlank { track.previewUrl })
                            track.copy(streamUrl = fullUrl).takeIf { fullUrl.isNotBlank() }
                        }
                        "plex" -> track.takeIf { UserPreferences.getPlexAuthToken(app).isNotBlank() && it.streamUrl.isNotBlank() }
                        "emby" -> track.takeIf { UserPreferences.isEmbyConnected(app) && it.streamUrl.isNotBlank() }
                        "jellyfin" -> track.takeIf { UserPreferences.isJellyfinConnected(app) && it.streamUrl.isNotBlank() }
                        else -> null
                    }
                }
            } catch (_: Exception) { emptyList() }
            onLoaded(tracks)
        }
    }

    private suspend fun loadDeezer(context: Context): List<Track> {
        if (UserPreferences.getDeezerArlToken(context).isBlank()) return emptyList()
        val semaphore = Semaphore(5)
        return coroutineScope {
            MusicRepository.fetchTrendingTracks().take(50).map { track -> async {
                semaphore.withPermit {
                    val stream = EclipseManager.resolveFullStreamUrl(context, track, "")
                    stream.takeIf { it.isNotBlank() }?.let { track.copy(id = "deezer:${track.id}", streamUrl = it) }
                }
            } }.awaitAll().filterNotNull()
        }
    }
}
