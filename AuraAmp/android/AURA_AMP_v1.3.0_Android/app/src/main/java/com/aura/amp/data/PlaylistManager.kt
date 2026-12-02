package com.aura.amp.data

import android.content.Context
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

object PlaylistManager {
    private const val PREF_FAVORITES = "aura_favorites_json"
    private const val PREF_PLAYLISTS = "aura_playlists_json"
    private const val PREF_PLAYLIST_TRACKS = "aura_playlist_tracks_json"

    private val scope = CoroutineScope(Dispatchers.IO)

    private val _likedTracks = MutableStateFlow<List<Track>>(emptyList())
    val likedTracks: StateFlow<List<Track>> = _likedTracks.asStateFlow()

    private val _userPlaylists = MutableStateFlow<List<Playlist>>(emptyList())
    val userPlaylists: StateFlow<List<Playlist>> = _userPlaylists.asStateFlow()

    // playlistId -> the tracks it contains
    private val _playlistTracks = MutableStateFlow<Map<String, List<Track>>>(emptyMap())
    val playlistTracks: StateFlow<Map<String, List<Track>>> = _playlistTracks.asStateFlow()

    fun init(context: Context) {
        loadFavorites(context)
        loadPlaylists(context)
        loadPlaylistTracks(context)

        // Automatically sync with AuraCore / AuraSync if connected
        if (UserPreferences.isAuraCoreConnected(context)) {
            scope.launch {
                AuraSyncManager.pullAndMerge(context)
            }
        }
    }

    /** Tracks currently in a playlist. */
    fun tracksOf(playlistId: String): List<Track> = _playlistTracks.value[playlistId] ?: emptyList()

    /** Add a track to a playlist (no duplicates). Updates the playlist's count + subtitle and persists. */
    fun addTrackToPlaylist(context: Context, playlistId: String, track: Track): Boolean {
        val map = _playlistTracks.value.toMutableMap()
        val existing = map[playlistId]?.toMutableList() ?: mutableListOf()
        if (existing.any { it.id == track.id }) return false
        existing.add(track)
        map[playlistId] = existing
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, existing.size)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylistItem(context, playlistId, track, isDelete = false)
        return true
    }

    /** Replace a playlist's tracks in one write (used by source imports, which can be thousands of songs). */
    fun setPlaylistTracks(context: Context, playlistId: String, tracks: List<Track>) {
        val distinct = tracks.distinctBy { it.id }
        val map = _playlistTracks.value.toMutableMap()
        map[playlistId] = distinct
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, distinct.size)
    }

    fun removeTrackFromPlaylist(context: Context, playlistId: String, trackId: String) {
        val map = _playlistTracks.value.toMutableMap()
        val existing = map[playlistId]?.toMutableList() ?: return
        val removed = existing.find { it.id == trackId }
        existing.removeAll { it.id == trackId }
        map[playlistId] = existing
        _playlistTracks.value = map
        savePlaylistTracks(context, map)
        updateCount(context, playlistId, existing.size)

        // Sync with AuraCore / AuraSync
        removed?.let { track ->
            AuraSyncManager.syncPlaylistItem(context, playlistId, track, isDelete = true)
        }
    }

    /** Swap in an edited copy of a track (same id) in every playlist and in Liked Songs. */
    fun replaceTrackEverywhere(context: Context, track: Track) {
        val map = _playlistTracks.value
        if (map.values.any { list -> list.any { it.id == track.id } }) {
            val updated = map.mapValues { (_, list) -> list.map { if (it.id == track.id) track else it } }
            _playlistTracks.value = updated
            savePlaylistTracks(context, updated)
        }
        if (_likedTracks.value.any { it.id == track.id }) {
            val liked = _likedTracks.value.map { if (it.id == track.id) track.copy(isLiked = true) else it }
            _likedTracks.value = liked
            saveFavorites(context, liked)
        }
    }

    /** Drop a track from every playlist and from Liked Songs (used when its local file is deleted). */
    fun removeTrackEverywhere(context: Context, trackId: String) {
        _playlistTracks.value.filterValues { list -> list.any { it.id == trackId } }.keys
            .forEach { removeTrackFromPlaylist(context, it, trackId) }
        if (_likedTracks.value.any { it.id == trackId }) {
            val liked = _likedTracks.value.filterNot { it.id == trackId }
            _likedTracks.value = liked
            saveFavorites(context, liked)
        }
    }

    private fun updateCount(context: Context, playlistId: String, count: Int) {
        val lists = _userPlaylists.value.toMutableList()
        val i = lists.indexOfFirst { it.id == playlistId }
        if (i >= 0) {
            lists[i] = lists[i].copy(trackCount = count, subtitle = "$count ${if (count == 1) "Song" else "Songs"}")
            _userPlaylists.value = lists
            savePlaylists(context, lists)
        }
    }

    fun isLiked(trackId: String): Boolean {
        return _likedTracks.value.any { it.id == trackId }
    }

    fun toggleLike(context: Context, track: Track): Boolean {
        val current = _likedTracks.value.toMutableList()
        val index = current.indexOfFirst { it.id == track.id }
        val newIsLiked: Boolean

        if (index >= 0) {
            current.removeAt(index)
            newIsLiked = false
        } else {
            current.add(0, track.copy(isLiked = true))
            newIsLiked = true
        }

        _likedTracks.value = current
        saveFavorites(context, current)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncLike(context, track, newIsLiked)
        com.aura.amp.AuraWidgetEngine.syncLike(context, track.id, newIsLiked)

        return newIsLiked
    }

    fun createPlaylist(context: Context, name: String, subtitle: String = "0 Songs"): Playlist {
        val id = "pl_" + System.currentTimeMillis()
        val newPlaylist = Playlist(id = id, name = name, subtitle = subtitle, trackCount = 0)
        val current = _userPlaylists.value.toMutableList()
        current.add(0, newPlaylist)
        _userPlaylists.value = current
        savePlaylists(context, current)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylist(context, newPlaylist, isDelete = false)

        return newPlaylist
    }

    fun updatePlaylist(context: Context, playlist: Playlist) {
        val current = _userPlaylists.value.toMutableList()
        val index = current.indexOfFirst { it.id == playlist.id }
        if (index < 0) return
        current[index] = playlist.copy(trackCount = tracksOf(playlist.id).size)
        _userPlaylists.value = current
        savePlaylists(context, current)

        // Sync with AuraCore / AuraSync
        AuraSyncManager.syncPlaylist(context, playlist, isDelete = false)
    }

    fun deletePlaylist(context: Context, playlistId: String) {
        val current = _userPlaylists.value.toMutableList()
        val toDelete = current.find { it.id == playlistId }
        current.removeAll { it.id == playlistId }
        _userPlaylists.value = current
        savePlaylists(context, current)
        // Drop its tracks too.
        val map = _playlistTracks.value.toMutableMap()
        if (map.remove(playlistId) != null) { _playlistTracks.value = map; savePlaylistTracks(context, map) }

        // Sync with AuraCore / AuraSync
        toDelete?.let { pl ->
            AuraSyncManager.syncPlaylist(context, pl, isDelete = true)
        }
    }

    /** Merge incoming likes from AuraCore without overwriting existing local ones. */
    fun mergeRemoteLikes(context: Context, remoteTracks: List<Track>) {
        if (remoteTracks.isEmpty()) return
        val current = _likedTracks.value.toMutableList()
        val currentIds = current.map { it.id }.toSet()
        var added = 0
        for (track in remoteTracks) {
            if (track.id !in currentIds) {
                current.add(track.copy(isLiked = true))
                added++
            }
        }
        if (added > 0) {
            _likedTracks.value = current
            saveFavorites(context, current)
        }
    }

    /** Merge incoming playlists and tracks from AuraCore. */
    fun mergeRemotePlaylists(
        context: Context,
        remotePlaylists: List<Playlist>,
        remoteTracksMap: Map<String, List<Track>>
    ) {
        if (remotePlaylists.isEmpty()) return
        val currentLists = _userPlaylists.value.toMutableList()
        val currentListIds = currentLists.map { it.id }.toSet()
        val currentMap = _playlistTracks.value.toMutableMap()
        var changed = false

        for (remotePl in remotePlaylists) {
            val tracks = remoteTracksMap[remotePl.id] ?: emptyList()
            if (remotePl.id !in currentListIds) {
                currentLists.add(remotePl.copy(trackCount = tracks.size))
                currentMap[remotePl.id] = tracks
                changed = true
            } else {
                val existingTracks = currentMap[remotePl.id] ?: emptyList()
                val existingIds = existingTracks.map { it.id }.toSet()
                val merged = existingTracks.toMutableList()
                var tracksAdded = 0
                for (t in tracks) {
                    if (t.id !in existingIds) {
                        merged.add(t)
                        tracksAdded++
                    }
                }
                if (tracksAdded > 0) {
                    currentMap[remotePl.id] = merged
                    val idx = currentLists.indexOfFirst { it.id == remotePl.id }
                    if (idx >= 0) {
                        currentLists[idx] = currentLists[idx].copy(trackCount = merged.size)
                    }
                    changed = true
                }
            }
        }

        if (changed) {
            _userPlaylists.value = currentLists
            _playlistTracks.value = currentMap
            savePlaylists(context, currentLists)
            savePlaylistTracks(context, currentMap)
        }
    }

    private fun trackToJson(t: Track): JSONObject = JSONObject().apply {
        put("id", t.id); put("title", t.title); put("artist", t.artist); put("album", t.album)
        put("coverUrl", t.coverUrl); put("previewUrl", t.previewUrl); put("streamUrl", t.streamUrl); put("origin", t.origin)
    }

    private fun trackFromJson(o: JSONObject): Track = Track(
        id = o.optString("id"), title = o.optString("title"), artist = o.optString("artist"),
        album = o.optString("album"), coverUrl = o.optString("coverUrl"), previewUrl = o.optString("previewUrl"),
        streamUrl = o.optString("streamUrl"), origin = o.optString("origin", "deezer")
    )

    private fun savePlaylistTracks(context: Context, map: Map<String, List<Track>>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val root = JSONObject()
        map.forEach { (id, tracks) -> root.put(id, JSONArray().apply { tracks.forEach { put(trackToJson(it)) } }) }
        prefs.edit().putString(PREF_PLAYLIST_TRACKS, root.toString()).apply()
    }

    private fun loadPlaylistTracks(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_PLAYLIST_TRACKS, "{}") ?: "{}"
        try {
            val root = JSONObject(str)
            val map = mutableMapOf<String, List<Track>>()
            root.keys().forEach { id ->
                val arr = root.optJSONArray(id) ?: JSONArray()
                map[id] = (0 until arr.length()).map { trackFromJson(arr.getJSONObject(it)) }
            }
            _playlistTracks.value = map
        } catch (_: Exception) {}
    }

    private fun saveFavorites(context: Context, tracks: List<Track>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        tracks.forEach { t ->
            val obj = JSONObject().apply {
                put("id", t.id)
                put("title", t.title)
                put("artist", t.artist)
                put("album", t.album)
                put("coverUrl", t.coverUrl)
                put("previewUrl", t.previewUrl)
            }
            arr.put(obj)
        }
        prefs.edit().putString(PREF_FAVORITES, arr.toString()).apply()
    }

    private fun loadFavorites(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_FAVORITES, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<Track>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    Track(
                        id = obj.optString("id"),
                        title = obj.optString("title"),
                        artist = obj.optString("artist"),
                        album = obj.optString("album"),
                        coverUrl = obj.optString("coverUrl"),
                        previewUrl = obj.optString("previewUrl"),
                        isLiked = true
                    )
                )
            }
            _likedTracks.value = list
        } catch (_: Exception) {}
    }

    private fun savePlaylists(context: Context, playlists: List<Playlist>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        playlists.forEach { p ->
            val obj = JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("subtitle", p.subtitle)
                put("trackCount", p.trackCount)
                put("coverUrl", p.coverUrl)
            }
            arr.put(obj)
        }
        prefs.edit().putString(PREF_PLAYLISTS, arr.toString()).apply()
    }

    private fun loadPlaylists(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_PLAYLISTS, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<Playlist>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    Playlist(
                        id = obj.optString("id"),
                        name = obj.optString("name"),
                        subtitle = obj.optString("subtitle"),
                        trackCount = obj.optInt("trackCount", 0),
                        coverUrl = obj.optString("coverUrl")
                    )
                )
            }
            _userPlaylists.value = list
        } catch (_: Exception) {}
    }
}
