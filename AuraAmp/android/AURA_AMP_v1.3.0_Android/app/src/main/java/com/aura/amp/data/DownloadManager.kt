package com.aura.amp.data

import android.content.Context
import androidx.core.content.ContextCompat
import com.aura.amp.repository.EclipseManager
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Offline downloads.
 *
 * - Single songs (context menu) and whole collections (album / playlist / liked songs, via an on/off switch) are
 *   queued here and downloaded one at a time by [DownloadService], a foreground service, so downloads keep running
 *   while the user does other things in the app or leaves it.
 * - Files are written to `<name>.part` and renamed when complete, so a half-finished file is never treated as
 *   downloaded.
 * - The queue, the offline collections and the metadata of every downloaded track are persisted, so the queue
 *   resumes after the app is killed and downloaded songs can be listed and played with no network.
 */
object DownloadManager {
    private const val DOWNLOAD_DIR = "offline_downloads"
    private const val PREFS = "aura_downloads"
    private const val KEY_TRACKS = "tracks"            // { trackId: trackJson }
    private const val KEY_SINGLES = "singles"          // [ trackId ] downloaded on their own
    private const val KEY_COLLECTIONS = "collections"  // { key: { name, ids: [trackId] } }
    private const val KEY_QUEUE = "queue"              // [ trackId ] still to download

    const val LIKED_KEY = "liked"
    fun playlistKey(playlistId: String) = "playlist:$playlistId"
    fun albumKey(artist: String, album: String) = "album:" + artist.trim().lowercase() + "|" + album.trim().lowercase()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** An album / playlist / liked songs that is kept offline. [key] is e.g. `playlist:<id>`, `album:<artist>|<name>`. */
    data class OfflineCollection(val key: String, val name: String, val trackIds: List<String>)

    private val lock = Any()
    @Volatile private var initialized = false

    private val _downloaded = MutableStateFlow<Set<String>>(emptySet())
    /** Ids of tracks that are fully downloaded. */
    val downloaded: StateFlow<Set<String>> = _downloaded.asStateFlow()

    private val _queue = MutableStateFlow<List<String>>(emptyList())
    /** Ids waiting to download (the first one is the one in progress while the service runs). */
    val queue: StateFlow<List<String>> = _queue.asStateFlow()

    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Progress 0..1 of the track currently downloading. */
    val progress: StateFlow<Map<String, Float>> = _progress.asStateFlow()

    private val _failed = MutableStateFlow<Set<String>>(emptySet())
    val failed: StateFlow<Set<String>> = _failed.asStateFlow()

    private val _collections = MutableStateFlow<Map<String, OfflineCollection>>(emptyMap())
    val collections: StateFlow<Map<String, OfflineCollection>> = _collections.asStateFlow()

    private val _singles = MutableStateFlow<Set<String>>(emptySet())
    val singles: StateFlow<Set<String>> = _singles.asStateFlow()

    private val _tracks = MutableStateFlow<Map<String, Track>>(emptyMap())
    /** Metadata for every track we know about (downloaded or queued). */
    val tracks: StateFlow<Map<String, Track>> = _tracks.asStateFlow()

    // ---------------------------------------------------------------------------------------------------------
    // Setup
    // ---------------------------------------------------------------------------------------------------------

    /** Load state from disk and resume any unfinished queue. Safe to call repeatedly. */
    fun init(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            if (initialized) return
            initialized = true
            val dir = getDownloadDir(app)
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach { it.delete() }
            _downloaded.value = dir.listFiles()
                ?.filter { it.name.endsWith(".mp3") && it.length() > 0 }
                ?.map { it.name.removeSuffix(".mp3") }?.toSet() ?: emptySet()

            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            _tracks.value = try {
                val o = JSONObject(prefs.getString(KEY_TRACKS, "{}") ?: "{}")
                o.keys().asSequence().associateWith { trackFromJson(o.getJSONObject(it)) }
            } catch (_: Exception) { emptyMap() }
            _downloaded.value = _downloaded.value + _tracks.value.keys.filter { isDownloaded(app, it) }
            _singles.value = readIdArray(prefs.getString(KEY_SINGLES, "[]")).toSet()
            _collections.value = try {
                val o = JSONObject(prefs.getString(KEY_COLLECTIONS, "{}") ?: "{}")
                o.keys().asSequence().associateWith { k ->
                    val c = o.getJSONObject(k)
                    OfflineCollection(k, c.optString("name"), readIdArray(c.optJSONArray("ids")?.toString()))
                }
            } catch (_: Exception) { emptyMap() }

            // Files downloaded by older versions (no single/collection record) count as single downloads.
            _singles.value = _singles.value + (_downloaded.value - wantedIds())

            // Anything still wanted but not on disk goes (back) on the queue — this resumes after a kill / reboot.
            val wanted = wantedIds()
            val q = (readIdArray(prefs.getString(KEY_QUEUE, "[]")) + wanted)
                .distinct().filter { it in wanted && it !in _downloaded.value && _tracks.value.containsKey(it) }
            _queue.value = q
            persist(app)
        }
        if (_queue.value.isNotEmpty()) startService(app)
        watchLibrary(app)
    }

    /**
     * Keep offline Liked Songs and playlists in step with the library wherever the change happens (liking a song
     * from the player, adding to a playlist from search, deleting a playlist…).
     */
    private fun watchLibrary(app: Context) {
        PlaylistManager.init(app) // make sure the real lists are loaded before we compare against them
        scope.launch {
            PlaylistManager.likedTracks.collect { liked -> syncCollection(app, LIKED_KEY, "Liked Songs", liked) }
        }
        scope.launch {
            PlaylistManager.playlistTracks.collect { map ->
                val names = PlaylistManager.userPlaylists.value.associate { it.id to it.name }
                _collections.value.keys.filter { it.startsWith("playlist:") }.forEach { key ->
                    val id = key.removePrefix("playlist:")
                    val name = names[id]
                    if (name == null && !map.containsKey(id)) {
                        // Playlist deleted: stop keeping it offline.
                        setCollectionOffline(app, key, "", emptyList(), false)
                    } else {
                        syncCollection(app, key, name ?: _collections.value[key]?.name.orEmpty(), map[id] ?: emptyList())
                    }
                }
            }
        }
    }

    fun getDownloadDir(context: Context): File {
        val dir = File(context.filesDir, DOWNLOAD_DIR)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** The local file a track is (or would be) cached to. */
    fun localFile(context: Context, trackId: String): File = File(getDownloadDir(context), "${safe(trackId)}.mp3")

    fun isDownloaded(context: Context, trackId: String): Boolean {
        val file = localFile(context, trackId)
        return file.exists() && file.length() > 0
    }

    // ---------------------------------------------------------------------------------------------------------
    // Single songs
    // ---------------------------------------------------------------------------------------------------------

    /** Queue one song for download (runs in the background). */
    fun downloadSingle(context: Context, track: Track) {
        if (track.id.isBlank() || track.isAlbum) return
        init(context)
        synchronized(lock) {
            _singles.value = _singles.value + track.id
            remember(listOf(track))
            enqueueLocked(listOf(track.id))
            persist(context)
        }
        startService(context)
    }

    /** Remove a single-song download. Songs that belong to an offline collection are kept. */
    fun removeSingle(context: Context, trackId: String) {
        init(context)
        synchronized(lock) {
            _singles.value = _singles.value - trackId
            cleanupLocked(context, listOf(trackId))
            persist(context)
        }
    }

    /** Names of the offline collections a track belongs to (for "Downloaded via …" labels). */
    fun collectionsContaining(trackId: String): List<OfflineCollection> =
        _collections.value.values.filter { trackId in it.trackIds }

    // ---------------------------------------------------------------------------------------------------------
    // Collections (album / playlist / liked)
    // ---------------------------------------------------------------------------------------------------------

    fun isCollectionOffline(key: String): Boolean = _collections.value.containsKey(key)

    /** Stored tracks of an offline collection (lets an album open with no network). */
    fun collectionTracks(key: String): List<Track> =
        _collections.value[key]?.trackIds?.mapNotNull { _tracks.value[it] } ?: emptyList()

    /** Turn "available offline" on or off for a collection. Turning it off deletes songs nothing else needs. */
    fun setCollectionOffline(context: Context, key: String, name: String, tracks: List<Track>, enabled: Boolean) {
        init(context)
        val valid = tracks.filter { it.id.isNotBlank() && !it.isAlbum }
        synchronized(lock) {
            if (enabled) {
                _collections.value = _collections.value + (key to OfflineCollection(key, name, valid.map { it.id }.distinct()))
                remember(valid)
                enqueueLocked(valid.map { it.id })
            } else {
                val old = _collections.value[key] ?: return
                _collections.value = _collections.value - key
                cleanupLocked(context, old.trackIds)
            }
            persist(context)
        }
        if (enabled) startService(context)
    }

    /**
     * Keep an offline collection in step with its contents (e.g. songs added to / removed from a playlist, or
     * newly liked songs). Does nothing if the collection isn't offline.
     */
    fun syncCollection(context: Context, key: String, name: String, tracks: List<Track>) {
        init(context)
        val old = _collections.value[key] ?: return
        val valid = tracks.filter { it.id.isNotBlank() && !it.isAlbum }
        val newIds = valid.map { it.id }.distinct()
        // An empty list is far more likely "not loaded yet" than "user emptied it" — never wipe downloads on it.
        // (Turning the switch off is the explicit way to remove them.)
        if (newIds.isEmpty() && old.trackIds.isNotEmpty()) return
        if (newIds == old.trackIds && name == old.name) return
        synchronized(lock) {
            _collections.value = _collections.value + (key to OfflineCollection(key, name, newIds))
            remember(valid)
            enqueueLocked(newIds)
            cleanupLocked(context, old.trackIds - newIds.toSet())
            persist(context)
        }
        startService(context)
    }

    /** Re-queue songs that failed (e.g. after the network came back). */
    fun retryFailed(context: Context, ids: Collection<String>? = null) {
        init(context)
        synchronized(lock) {
            val toRetry = ids?.filter { it in _failed.value } ?: _failed.value.toList()
            _failed.value = _failed.value - toRetry.toSet()
            enqueueLocked(toRetry)
            persist(context)
        }
        startService(context)
    }

    // ---------------------------------------------------------------------------------------------------------
    // Used by DownloadService
    // ---------------------------------------------------------------------------------------------------------

    internal fun nextQueued(): Track? = synchronized(lock) {
        _queue.value.firstNotNullOfOrNull { _tracks.value[it] }
    }

    internal fun trackFinished(context: Context, trackId: String, ok: Boolean) = synchronized(lock) {
        _progress.value = _progress.value - trackId
        _queue.value = _queue.value - trackId
        if (ok) {
            _downloaded.value = _downloaded.value + trackId
            _failed.value = _failed.value - trackId
            // Unwanted while it was downloading (switch turned off / removed)? Delete it again.
            if (trackId !in wantedIds()) cleanupLocked(context, listOf(trackId))
        } else if (trackId in wantedIds()) {
            _failed.value = _failed.value + trackId
        }
        persist(context)
    }

    internal fun setProgress(trackId: String, fraction: Float) {
        _progress.value = _progress.value + (trackId to fraction.coerceIn(0f, 1f))
    }

    /** Download one track to disk, reporting progress. Returns true when the complete file is in place. */
    internal suspend fun performDownload(context: Context, track: Track, onProgress: (Float) -> Unit): Boolean =
        withContext(Dispatchers.IO) {
            val file = localFile(context, track.id)
            if (file.exists() && file.length() > 0) return@withContext true
            val part = File(file.parentFile, file.name + ".part")
            try {
                val fallback = track.streamUrl.ifBlank { track.previewUrl }
                val streamUrl = if (track.origin == "deezer") {
                    EclipseManager.resolveFullStreamUrl(context, track, fallback)
                } else fallback
                if (streamUrl.isBlank()) return@withContext false
                val conn = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15000; readTimeout = 30000
                    setRequestProperty("User-Agent", "AURA-AMP/2.0")
                }
                if (conn.responseCode !in 200..299) return@withContext false
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    part.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        var lastReport = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                            done += n
                            if (total > 0 && done - lastReport > 128 * 1024) {
                                lastReport = done
                                onProgress(done.toFloat() / total)
                            }
                        }
                    }
                }
                if (part.length() > 0 && (total <= 0 || part.length() >= total) && part.renameTo(file)) {
                    return@withContext true
                }
            } catch (_: Exception) {
            } finally {
                if (part.exists()) part.delete()
            }
            false
        }

    // ---------------------------------------------------------------------------------------------------------
    // Internals
    // ---------------------------------------------------------------------------------------------------------

    private fun wantedIds(): Set<String> = _singles.value + _collections.value.values.flatMap { it.trackIds }

    private fun remember(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        _tracks.value = _tracks.value + tracks.associateBy { it.id }
    }

    private fun enqueueLocked(ids: List<String>) {
        val add = ids.filter { it !in _downloaded.value && it !in _queue.value }
        if (add.isNotEmpty()) {
            _failed.value = _failed.value - add.toSet()
            _queue.value = _queue.value + add
        }
    }

    /** Delete files / queue entries for [ids] that no single or collection wants any more. */
    private fun cleanupLocked(context: Context, ids: Collection<String>) {
        val wanted = wantedIds()
        val drop = ids.filter { it !in wanted }.toSet()
        if (drop.isEmpty()) return
        // The track currently downloading (head of the queue) is left to finish; trackFinished deletes it.
        val head = _queue.value.firstOrNull()
        _queue.value = _queue.value.filter { it !in drop || it == head }
        _failed.value = _failed.value - drop
        drop.forEach { id -> if (id != head) localFile(context, id).delete() }
        _downloaded.value = _downloaded.value - (drop - setOfNotNull(head))
        _tracks.value = _tracks.value - (drop - setOfNotNull(head))
    }

    private fun persist(context: Context) {
        val tracksJson = JSONObject().apply { _tracks.value.forEach { (id, t) -> put(id, trackToJson(t)) } }
        val colJson = JSONObject().apply {
            _collections.value.forEach { (k, c) ->
                put(k, JSONObject().put("name", c.name).put("ids", JSONArray(c.trackIds)))
            }
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRACKS, tracksJson.toString())
            .putString(KEY_SINGLES, JSONArray(_singles.value.toList()).toString())
            .putString(KEY_COLLECTIONS, colJson.toString())
            .putString(KEY_QUEUE, JSONArray(_queue.value).toString())
            .apply()
    }

    private fun startService(context: Context) {
        if (_queue.value.isEmpty()) return
        try {
            ContextCompat.startForegroundService(context.applicationContext, android.content.Intent(context.applicationContext, DownloadService::class.java))
        } catch (_: Exception) {
            // Not allowed to start a foreground service right now (app in background) — it resumes on next launch.
        }
    }

    private fun readIdArray(s: String?): List<String> = try {
        val a = JSONArray(s ?: "[]"); (0 until a.length()).map { a.getString(it) }
    } catch (_: Exception) { emptyList() }

    private fun safe(id: String) = id.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun trackToJson(t: Track) = JSONObject().apply {
        put("id", t.id); put("title", t.title); put("artist", t.artist); put("album", t.album)
        put("coverUrl", t.coverUrl); put("previewUrl", t.previewUrl); put("streamUrl", t.streamUrl)
        put("origin", t.origin); put("durationSeconds", t.durationSeconds)
    }

    private fun trackFromJson(o: JSONObject) = Track(
        id = o.optString("id"), title = o.optString("title"), artist = o.optString("artist"),
        album = o.optString("album"), coverUrl = o.optString("coverUrl"), previewUrl = o.optString("previewUrl"),
        streamUrl = o.optString("streamUrl"), origin = o.optString("origin", "deezer"),
        durationSeconds = o.optInt("durationSeconds", 0)
    )
}
