package com.aura.amp.repository

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AuraSyncStatus(
    val active: Boolean = false,
    val serverUrl: String = "",
    val lastSyncedAt: Long = 0L,
    val likesCount: Int = 0,
    val playlistsCount: Int = 0,
    val message: String = ""
)

data class AuraCoreInfo(
    val serverId: String,
    val serverName: String,
    val version: String,
    val type: String
)

object AuraSyncManager {
    private val scope = CoroutineScope(Dispatchers.IO)

    private val _syncStatus = MutableStateFlow(AuraSyncStatus())
    val syncStatus: StateFlow<AuraSyncStatus> = _syncStatus.asStateFlow()

    @Volatile
    private var isSyncing = false

    /**
     * Checks AuraCore link info (/api/v1/link/info or /api/link/info).
     */
    suspend fun fetchCoreInfo(baseUrl: String): Result<AuraCoreInfo> = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = baseUrl.trim().trimEnd('/')
            val conn = (URL("$cleanUrl/api/v1/link/info").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code in 200..299 && text.isNotBlank()) {
                val json = JSONObject(text)
                Result.success(
                    AuraCoreInfo(
                        serverId = json.optString("server_id"),
                        serverName = json.optString("server_name"),
                        version = json.optString("version", "1.0.7-alpha"),
                        type = json.optString("type", "CORE")
                    )
                )
            } else {
                Result.failure(Exception("HTTP $code: $text"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Pulls the unified profile state from AuraCore (GET /api/v1/sync/state)
     * and merges remote likes and playlists with local data in PlaylistManager.
     */
    suspend fun pullAndMerge(context: Context): Result<Boolean> = withContext(Dispatchers.IO) {
        AuraCoreTls.upgrade(context) // a pairing from before AuraCore had HTTPS moves over to it
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(Exception("Not connected to AuraCore."))
        }

        if (isSyncing) {
            return@withContext Result.success(true)
        }
        isSyncing = true

        try {
            val cleanUrl = baseUrl.trim().trimEnd('/')
            val conn = (URL("$cleanUrl/api/v1/sync/state").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "application/json")
            }

            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299 || text.isBlank()) {
                isSyncing = false
                return@withContext Result.failure(Exception("AuraSync feilet (HTTP $code)"))
            }

            val root = JSONObject(text)

            // 1. Parse Liked Tracks
            val remoteLikes = mutableListOf<Track>()
            val likesObj = root.optJSONObject("likes")
            val tracksArr = likesObj?.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracksArr.length()) {
                val item = tracksArr.optJSONObject(i) ?: continue
                val id = item.optString("entity_id").ifBlank { item.optString("id") }
                if (id.isBlank()) continue
                val title = item.optString("title").ifBlank { "Unknown Title" }
                val artist = item.optString("artist").ifBlank { item.optString("subtitle", "Unknown Artist") }
                val album = item.optString("album", "")
                val coverUrl = item.optString("image_url").ifBlank { item.optString("cover", "") }
                remoteLikes.add(
                    Track(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        coverUrl = coverUrl,
                        isLiked = true
                    )
                )
            }

            // 2. Parse Playlists & Items
            val remotePlaylists = mutableListOf<Playlist>()
            val remoteTracksMap = mutableMapOf<String, List<Track>>()
            val plArr = root.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until plArr.length()) {
                val plObj = plArr.optJSONObject(i) ?: continue
                val plId = plObj.optString("playlist_id").ifBlank { plObj.optString("id") }
                if (plId.isBlank()) continue
                val name = plObj.optString("name").ifBlank { plObj.optString("title", "Spilleliste") }
                val desc = plObj.optString("description", "")
                val coverUrl = plObj.optString("cover_url", "")

                val itemsArr = plObj.optJSONArray("items") ?: JSONArray()
                val playlistTracks = mutableListOf<Track>()
                for (j in 0 until itemsArr.length()) {
                    val itObj = itemsArr.optJSONObject(j) ?: continue
                    val mediaId = itObj.optString("media_id").ifBlank { itObj.optString("id") }
                    if (mediaId.isBlank()) continue
                    val tTitle = itObj.optString("title").ifBlank { "Track" }
                    val tArtist = itObj.optString("artist").ifBlank { itObj.optString("subtitle", "") }
                    val tAlbum = itObj.optString("album", "")
                    val tCover = itObj.optString("image_url", "")
                    playlistTracks.add(
                        Track(
                            id = mediaId,
                            title = tTitle,
                            artist = tArtist,
                            album = tAlbum,
                            coverUrl = tCover
                        )
                    )
                }

                remotePlaylists.add(
                    Playlist(
                        id = plId,
                        name = name,
                        subtitle = if (desc.isNotBlank()) desc else "${playlistTracks.size} Songs",
                        trackCount = playlistTracks.size,
                        coverUrl = coverUrl
                    )
                )
                remoteTracksMap[plId] = playlistTracks
            }

            // 3. Followed artists (liked artists in AuraSync)
            val remoteFollows = mutableListOf<com.aura.amp.data.FollowedArtist>()
            val artistsArr = likesObj?.optJSONArray("artists") ?: JSONArray()
            for (i in 0 until artistsArr.length()) {
                val item = artistsArr.optJSONObject(i) ?: continue
                val id = item.optString("entity_id")
                val name = item.optString("title").ifBlank { id.removePrefix("name:") }
                if (id.isBlank() || name.isBlank()) continue
                remoteFollows.add(com.aura.amp.data.FollowedArtist(name, item.optString("image_url"), if (id.startsWith("name:")) "" else id))
            }

            // Apply merge into PlaylistManager on Main thread
            val unsentFollows = withContext(Dispatchers.Main) {
                PlaylistManager.mergeRemoteLikes(context, remoteLikes)
                PlaylistManager.mergeRemotePlaylists(context, remotePlaylists, remoteTracksMap)
                com.aura.amp.data.FollowManager.mergeRemote(context, remoteFollows)
            }
            unsentFollows.forEach { syncFollow(context, it, true) }

            _syncStatus.value = AuraSyncStatus(
                active = true,
                serverUrl = cleanUrl,
                lastSyncedAt = System.currentTimeMillis(),
                likesCount = PlaylistManager.likedTracks.value.size,
                playlistsCount = PlaylistManager.userPlaylists.value.size,
                message = tr("Profile synced")
            )

            isSyncing = false
            Result.success(true)
        } catch (e: Exception) {
            isSyncing = false
            _syncStatus.value = _syncStatus.value.copy(
                message = tr("Sync failed: %s", e.message)
            )
            Result.failure(e)
        }
    }

    /**
     * Syncs a like/unlike event with AuraCore.
     */
    fun syncLike(context: Context, track: Track, isLiked: Boolean) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return

        scope.launch {
            try {
                val cleanUrl = baseUrl.trim().trimEnd('/')
                val urlStr = "$cleanUrl/api/v1/sync/likes"
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = if (isLiked) "POST" else "DELETE"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                }

                val body = JSONObject().apply {
                    put("entity_type", "track")
                    put("entity_id", track.id)
                    put("id", track.id)
                    if (isLiked) {
                        put("title", track.title)
                        put("artist", track.artist)
                        put("subtitle", track.artist)
                        put("album", track.album)
                        put("image_url", track.coverUrl)
                    }
                }

                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                if (code in 200..299) {
                    _syncStatus.value = _syncStatus.value.copy(
                        lastSyncedAt = System.currentTimeMillis(),
                        likesCount = PlaylistManager.likedTracks.value.size
                    )
                }
            } catch (_: Exception) {}
        }
    }

    /** Follows and unfollows an artist in the profile on AuraCore (stored as a liked artist). */
    fun syncFollow(context: Context, artist: com.aura.amp.data.FollowedArtist, following: Boolean) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        scope.launch {
            runCatching {
                val conn = (URL("${baseUrl.trim().trimEnd('/')}/api/v1/sync/likes").openConnection() as HttpURLConnection).apply {
                    requestMethod = if (following) "POST" else "DELETE"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    doOutput = true
                }
                val body = JSONObject().put("entity_type", "artist").put("entity_id", com.aura.amp.data.FollowManager.syncId(artist))
                if (following) body.put("title", artist.name).put("image_url", artist.cover)
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                conn.responseCode
                conn.disconnect()
            }
        }
    }

    /**
     * Syncs a playlist create or delete event with AuraCore.
     */
    fun syncPlaylist(context: Context, playlist: Playlist, isDelete: Boolean = false) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return

        scope.launch {
            try {
                val cleanUrl = baseUrl.trim().trimEnd('/')
                val urlStr = if (isDelete) "$cleanUrl/api/v1/sync/playlists/${playlist.id}" else "$cleanUrl/api/v1/sync/playlists"
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = if (isDelete) "DELETE" else "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    if (!isDelete) doOutput = true
                }

                if (!isDelete) {
                    val body = JSONObject().apply {
                        put("playlist_id", playlist.id)
                        put("name", playlist.name)
                        put("title", playlist.name)
                        put("description", playlist.subtitle)
                        put("kind", "music")
                        put("cover_url", playlist.coverUrl)
                    }
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                conn.responseCode
            } catch (_: Exception) {}
        }
    }

    /**
     * Syncs adding or removing a track to/from a playlist with AuraCore.
     */
    fun syncPlaylistItem(context: Context, playlistId: String, track: Track, isDelete: Boolean = false) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return

        scope.launch {
            try {
                val cleanUrl = baseUrl.trim().trimEnd('/')
                val urlStr = if (isDelete) {
                    "$cleanUrl/api/v1/sync/playlists/$playlistId/items/${track.id}"
                } else {
                    "$cleanUrl/api/v1/sync/playlists/$playlistId/items"
                }

                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = if (isDelete) "DELETE" else "POST"
                    connectTimeout = 5000
                    readTimeout = 5000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    if (!isDelete) doOutput = true
                }

                if (!isDelete) {
                    val body = JSONObject().apply {
                        put("item_id", track.id)
                        put("media_id", track.id)
                        put("title", track.title)
                        put("artist", track.artist)
                        put("subtitle", track.artist)
                        put("album", track.album)
                        put("image_url", track.coverUrl)
                    }
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                conn.responseCode
            } catch (_: Exception) {}
        }
    }

    /**
     * Reports playback progress to AuraCore (POST /api/v1/sync/progress).
     */
    fun syncProgress(context: Context, track: Track, positionMs: Long, durationMs: Long, status: String = "PLAYING") {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return

        scope.launch {
            try {
                val cleanUrl = baseUrl.trim().trimEnd('/')
                val conn = (URL("$cleanUrl/api/v1/sync/progress").openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 4000
                    readTimeout = 4000
                    setRequestProperty("Authorization", "Bearer $token")
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                }

                val body = JSONObject().apply {
                    put("media_id", track.id)
                    put("media_type", "music")
                    put("title", track.title)
                    put("subtitle", track.artist)
                    put("position_ms", positionMs)
                    put("duration_ms", durationMs)
                    put("status", status)
                    put("poster_url", track.coverUrl)
                }

                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                conn.responseCode
            } catch (_: Exception) {}
        }
    }
}
