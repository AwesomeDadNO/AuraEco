package com.aura.amp.data

import com.aura.amp.i18n.tr

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

data class ImportSummary(val imported: Int, val skipped: Int)

/**
 * App-managed copies of user-selected audio files. Source documents are never modified.
 *
 * Metadata (title, artist, album, cover art, lyrics) lives in the app, not in the file's tags: it is read from the
 * file's embedded tags on import and can then be edited freely. Cover images are copied next to the audio.
 */
object LocalAudioManager {
    private const val PREFS = "aura_local_audio"
    private const val KEY_TRACKS = "tracks"
    private const val KEY_LYRICS = "lyrics"
    private const val DIR = "local_audio"
    private const val MAX_COVER_BYTES = 20L * 1024L * 1024L
    private val lock = Any()
    @Volatile private var initialized = false
    private val _localTracks = MutableStateFlow<List<Track>>(emptyList())
    val localTracks: StateFlow<List<Track>> = _localTracks.asStateFlow()

    /** trackId -> lyrics text (plain, or LRC with [mm:ss.xx] timestamps). */
    private val _lyrics = MutableStateFlow<Map<String, String>>(emptyMap())
    val lyrics: StateFlow<Map<String, String>> = _lyrics.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            val app = context.applicationContext
            val dir = localDir(app)
            dir.listFiles()?.filter { it.name.endsWith(".part") }?.forEach(File::delete)
            val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val stored = try {
                val array = JSONArray(prefs.getString(KEY_TRACKS, "[]") ?: "[]")
                (0 until array.length()).map { trackFromJson(array.getJSONObject(it)) }
            } catch (_: Exception) { emptyList() }
            _localTracks.value = stored.filter { localFile(app, it.id)?.isFile == true }
            _lyrics.value = try {
                val o = JSONObject(prefs.getString(KEY_LYRICS, "{}") ?: "{}")
                o.keys().asSequence().associateWith { o.optString(it) }.filterValues { it.isNotBlank() }
            } catch (_: Exception) { emptyMap() }
            persist(app)
            initialized = true
        }
    }

    suspend fun importFiles(context: Context, uris: List<Uri>): ImportSummary = withContext(Dispatchers.IO) {
        init(context)
        val app = context.applicationContext
        var imported = 0
        var skipped = 0
        for (uri in uris.distinct()) {
            val name = displayName(app, uri)
            if (name == null) {
                skipped++
                continue
            }
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (extension !in setOf("mp3", "wav", "m4a")) {
                skipped++
                continue
            }
            val id = "local:${sha256(uri.toString()).take(24)}"
            if (_localTracks.value.any { it.id == id } && localFile(app, id)?.isFile == true) {
                skipped++
                continue
            }
            val target = File(localDir(app), "${safe(id)}.$extension")
            val temp = File(target.parentFile, "${target.name}.part")
            try {
                app.contentResolver.openInputStream(uri)?.use { input ->
                    temp.outputStream().buffered().use { output -> input.copyTo(output) }
                } ?: throw IllegalStateException("Selected file is no longer accessible")
                if (temp.length() <= 0L || !temp.renameTo(target)) throw IllegalStateException("Could not save selected file")
                val tags = readTags(app, target, id)
                val track = Track(
                    id = id,
                    title = tags.title ?: name.substringBeforeLast('.', name).ifBlank { "Local audio" },
                    artist = tags.artist ?: tr("Local file"),
                    album = tags.album ?: tr("Local Files"),
                    coverUrl = tags.coverUrl,
                    streamUrl = target.absolutePath,
                    origin = "local",
                    durationSeconds = tags.durationSeconds,
                )
                synchronized(lock) {
                    _localTracks.value = (_localTracks.value.filterNot { it.id == id } + track).sortedBy { it.title.lowercase() }
                    persist(app)
                }
                imported++
            } catch (_: Exception) {
                temp.delete()
                skipped++
            }
        }
        ImportSummary(imported, skipped)
    }

    fun localFile(context: Context, trackId: String): File? {
        if (!trackId.startsWith("local:")) return null
        val base = File(localDir(context.applicationContext), safe(trackId))
        return sequenceOf("mp3", "wav", "m4a").map { File("${base.path}.$it") }.firstOrNull { it.isFile }
    }

    fun track(trackId: String): Track? = _localTracks.value.firstOrNull { it.id == trackId }

    fun lyricsFor(trackId: String): String? = _lyrics.value[trackId]?.takeIf { it.isNotBlank() }

    /**
     * Save edited metadata. [coverUri] = a newly picked image, [removeCover] drops the current one; neither = keep.
     * Copies of the song in playlists and Liked Songs are updated too. Returns the updated track, or null.
     */
    suspend fun updateMetadata(
        context: Context,
        trackId: String,
        title: String,
        artist: String,
        album: String,
        lyrics: String,
        coverUri: Uri? = null,
        removeCover: Boolean = false,
    ): Track? = withContext(Dispatchers.IO) {
        init(context)
        val app = context.applicationContext
        val current = track(trackId) ?: return@withContext null
        val newCover = when {
            coverUri != null -> copyCover(app, trackId, coverUri) ?: return@withContext null
            removeCover -> ""
            else -> current.coverUrl
        }
        if (newCover != current.coverUrl) deleteCoverFile(app, current.coverUrl)
        val updated = current.copy(
            title = title.trim().ifBlank { current.title },
            artist = artist.trim().ifBlank { "Unknown artist" },
            album = album.trim(),
            coverUrl = newCover,
        )
        synchronized(lock) {
            _localTracks.value = _localTracks.value.map { if (it.id == trackId) updated else it }.sortedBy { it.title.lowercase() }
            _lyrics.value = if (lyrics.isBlank()) _lyrics.value - trackId else _lyrics.value + (trackId to lyrics.trim())
            persist(app)
        }
        withContext(Dispatchers.Main) { PlaylistManager.replaceTrackEverywhere(app, updated) }
        updated
    }

    /** Delete the app's copy of the file, its cover and lyrics, and take it out of every playlist and Liked Songs. */
    fun remove(context: Context, trackId: String) {
        val app = context.applicationContext
        synchronized(lock) {
            track(trackId)?.let { deleteCoverFile(app, it.coverUrl) }
            localFile(app, trackId)?.delete()
            _localTracks.value = _localTracks.value.filterNot { it.id == trackId }
            _lyrics.value = _lyrics.value - trackId
            persist(app)
        }
        PlaylistManager.removeTrackEverywhere(app, trackId)
    }

    // ---- tags & covers -------------------------------------------------------------------------------------

    private data class Tags(val title: String?, val artist: String?, val album: String?, val durationSeconds: Int, val coverUrl: String)

    private fun readTags(context: Context, file: File, trackId: String): Tags {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            fun meta(key: Int) = r.extractMetadata(key)?.trim()?.takeIf { it.isNotBlank() }
            val cover = r.embeddedPicture?.takeIf { it.size in 1..MAX_COVER_BYTES }?.let { bytes ->
                val target = File(coverDir(context), "${safe(trackId)}-${UUID.randomUUID()}.jpg")
                runCatching { target.writeBytes(bytes); Uri.fromFile(target).toString() }.getOrNull()
            }.orEmpty()
            Tags(
                title = meta(MediaMetadataRetriever.METADATA_KEY_TITLE),
                artist = meta(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: meta(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                album = meta(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                durationSeconds = (meta(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L).div(1000).toInt(),
                coverUrl = cover,
            )
        } catch (_: Exception) {
            Tags(null, null, null, 0, "")
        } finally {
            runCatching { r.release() }
        }
    }

    private fun copyCover(context: Context, trackId: String, source: Uri): String? {
        val ext = when (context.contentResolver.getType(source)?.lowercase(Locale.ROOT)) {
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> "jpg"
        }
        val target = File(coverDir(context), "${safe(trackId)}-${UUID.randomUUID()}.$ext")
        val temp = File(target.parentFile, "${target.name}.part")
        return try {
            context.contentResolver.openInputStream(source)?.use { input ->
                temp.outputStream().buffered().use { output -> input.copyTo(output) }
            } ?: return null
            if (temp.length() !in 1..MAX_COVER_BYTES || !temp.renameTo(target)) { temp.delete(); return null }
            Uri.fromFile(target).toString()
        } catch (_: Exception) {
            temp.delete(); null
        }
    }

    /** Only ever deletes files inside our own cover folder. */
    private fun deleteCoverFile(context: Context, coverUrl: String) {
        if (!coverUrl.startsWith("file://")) return
        val file = runCatching { File(Uri.parse(coverUrl).path.orEmpty()).canonicalFile }.getOrNull() ?: return
        val dir = runCatching { coverDir(context).canonicalFile }.getOrNull() ?: return
        if (file.parentFile == dir) file.delete()
    }

    // ---- storage -------------------------------------------------------------------------------------------

    private fun localDir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }
    private fun coverDir(context: Context): File = File(localDir(context), "covers").apply { mkdirs() }

    private fun displayName(context: Context, uri: Uri): String? {
        var name: String? = null
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val column = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (column >= 0) name = cursor.getString(column)?.takeIf { it.isNotBlank() }
            }
        }
        if (name.isNullOrBlank()) name = uri.lastPathSegment?.substringAfterLast('/')
        val cleanName = name?.takeIf { it.isNotBlank() } ?: return null
        if (cleanName.contains('.')) return cleanName
        val extension = when (context.contentResolver.getType(uri)?.lowercase(Locale.ROOT)) {
            "audio/mpeg", "audio/mp3" -> "mp3"
            "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
            "audio/mp4", "audio/x-m4a" -> "m4a"
            else -> return null
        }
        return "$cleanName.$extension"
    }

    private fun persist(context: Context) {
        val array = JSONArray().apply { _localTracks.value.forEach { put(trackToJson(it)) } }
        val lyricsJson = JSONObject().apply { _lyrics.value.forEach { (k, v) -> put(k, v) } }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_TRACKS, array.toString())
            .putString(KEY_LYRICS, lyricsJson.toString())
            .apply()
    }

    private fun trackToJson(track: Track) = JSONObject().apply {
        put("id", track.id); put("title", track.title); put("artist", track.artist); put("album", track.album)
        put("coverUrl", track.coverUrl); put("duration", track.durationSeconds)
    }

    private fun trackFromJson(json: JSONObject) = Track(
        id = json.optString("id"), title = json.optString("title"), artist = json.optString("artist", "Local file"),
        album = json.optString("album", "Local Files"), coverUrl = json.optString("coverUrl", ""),
        durationSeconds = json.optInt("duration", 0), origin = "local",
    )

    private fun safe(value: String) = value.replace(Regex("[^A-Za-z0-9._-]"), "_")
    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
