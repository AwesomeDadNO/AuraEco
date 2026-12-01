package no.aura.box.jvm

import kotlinx.coroutines.IO

import no.aura.box.t
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import no.aura.cortex.AuraTrackReference
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.ServerAddress
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp
import no.aura.compat.JSONObject
import no.aura.compat.URI
import no.aura.compat.URLEncoder

// AuraAmp's music sources and player, from the TV app's AmpMusic.kt. The only change: the
// player talks to an AudioBackend (Media3 on Android, an external player on desktop), and
// Plex/Jellyfin/Emby music is not wired up because AuraBox has no media-server accounts yet.

internal data class AmpTrack(
    val id: String, val title: String, val artist: String, val cover: String? = null,
    val preview: String? = null, val directUrl: String? = null,
    /** A track on Plex/Jellyfin/Emby: its stream is opened (through the local relay) when it plays. */
    val server: Pair<no.aura.os.v2.mediaserver.ServerAccount, no.aura.os.v2.mediaserver.MediaEntry>? = null,
    val album: String? = null,
    val durationSec: Int? = null,
    /** Deezer artist id (for the artist page). */
    val artistId: String? = null,
    val albumId: String? = null,
    val releaseDate: String? = null,
    /** Cast here with AuraPlay v2: where the audio lives, resolved by [AmpPlayer]'s resolver when it plays. */
    val cast: CastRef? = null,
)

/**
 * Player track → wire track for casting from this device (AuraPlay v2): identifiers only, never a URL or token.
 * Deezer and AMC ids, Plex/Jellyfin/Emby items (with their server id) and tracks that were cast here keep their source;
 * anything else is matched by the receiver on artist + title.
 */
internal fun AmpTrack.toReference(): AuraTrackReference {
    val s = server
    val c = cast
    val (source, ref, srv) = when {
        id.startsWith("deezer:") -> Triple(no.aura.cortex.AuraPlaySource.DEEZER, id.removePrefix("deezer:"), null)
        id.startsWith("amc:") -> Triple(no.aura.cortex.AuraPlaySource.AMC, id.removePrefix("amc:"), null)
        s != null -> Triple(s.first.kind.name.lowercase(), s.second.id, s.first.serverId)
        c != null && c.source != no.aura.cortex.AuraPlaySource.LOCAL -> Triple(c.source, c.ref, c.server)
        else -> Triple(no.aura.cortex.AuraPlaySource.CATALOG, null, null)
    }
    return AuraTrackReference(id, title, artist, (durationSec ?: 0) * 1000L, c?.isrc, cover, album, source, ref, srv)
}

/** AuraPlay v2 source of a cast track: who sent it and which source/id/server it points at (never a URL). */
internal data class CastRef(val senderId: String?, val source: String, val ref: String?, val server: String?, val isrc: String?)

/**
 * Wire track → player track. Deezer songs keep their numeric id (played with this device's ARL). Everything else gets
 * a non-numeric id, so if its own source can't be opened here, the player falls back to a Deezer match on artist + title.
 */
internal fun AuraTrackReference.toAmpTrack(senderId: String? = null): AmpTrack {
    val src = source ?: no.aura.cortex.AuraPlaySource.DEEZER.takeIf { id.removePrefix("deezer:").matches(Regex("[0-9]{1,18}")) }
    val deezerId = sourceRef?.takeIf { src == no.aura.cortex.AuraPlaySource.DEEZER && it.matches(Regex("[0-9]{1,18}")) }
        ?: id.removePrefix("deezer:").takeIf { src == no.aura.cortex.AuraPlaySource.DEEZER && it.matches(Regex("[0-9]{1,18}")) }
    return AmpTrack(
        id = if (deezerId != null) "deezer:$deezerId" else "cast:${src ?: "catalog"}:$id",
        title = title, artist = artist, cover = cover?.takeIf { it.startsWith("https://") }, album = album,
        durationSec = (durationMs / 1000).toInt().takeIf { it > 0 },
        cast = if (deezerId == null && src != null) CastRef(senderId, src, sourceRef, sourceServer, isrc) else null,
    )
}

internal suspend fun ampJson(url: String, headers: Map<String, String> = emptyMap()): JSONObject? {
    return try {
        val reply = UrlConnectionMediaHttp(maxBody = 2 * 1024 * 1024).send(MediaRequest("GET", url, headers))
        if (reply.code in 200..299) JSONObject(reply.body.orEmpty()) else null
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null
    }
}

internal suspend fun discoverMusic(term: String): List<AmpTrack> {
    val path = if (term.isBlank()) "chart/0/tracks?limit=20" else "search?limit=25&q=${URLEncoder.encode(term, "UTF-8")}"
    val items = ampJson("https://api.deezer.com/$path")?.optJSONArray("data") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return@mapNotNull null
        val title = item.optString("title").takeIf(String::isNotBlank) ?: return@mapNotNull null
        AmpTrack("deezer:$id", title, item.optJSONObject("artist")?.optString("name").orEmpty(),
            publicHttps(item.optJSONObject("album")?.optString("cover_medium")), publicHttps(item.optString("preview")),
            album = item.optJSONObject("album")?.optString("title"), durationSec = item.optInt("duration").takeIf { it > 0 },
            artistId = item.optJSONObject("artist")?.optString("id")?.takeIf { it.matches(Regex("[0-9]{1,18}")) },
            albumId = item.optJSONObject("album")?.optString("id")?.takeIf { it.matches(Regex("[0-9]{1,18}")) })
    }
}

/** A Deezer track row (chart, search, artist top, playlist): the same fields everywhere. */
internal fun deezerTrack(item: no.aura.compat.JSONObject, fallbackCover: String? = null, fallbackAlbum: String? = null): AmpTrack? {
    val id = item.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return null
    val title = item.optString("title").takeIf(String::isNotBlank) ?: return null
    val album = item.optJSONObject("album")
    return AmpTrack("deezer:$id", title, item.optJSONObject("artist")?.optString("name").orEmpty(),
        publicHttps(album?.optString("cover_medium")) ?: fallbackCover, publicHttps(item.optString("preview")),
        album = album?.optString("title") ?: fallbackAlbum, durationSec = item.optInt("duration").takeIf { it > 0 },
        artistId = item.optJSONObject("artist")?.optString("id")?.takeIf { it.matches(Regex("[0-9]{1,18}")) },
        albumId = album?.optString("id")?.takeIf { it.matches(Regex("[0-9]{1,18}")) },
        releaseDate = album?.optString("release_date")?.takeIf { it.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) })
}

/** Deezer chart tracks ordered by recent release date, so the row remains both current and popular. */
internal suspend fun discoverNewTrendingMusic(): List<AmpTrack> {
    val items = ampJson("https://api.deezer.com/chart/0/tracks?limit=100")?.optJSONArray("data") ?: return emptyList()
    val chart = (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let(::deezerTrack) }
    val recent = chart.filter { it.releaseDate != null }
    return if (recent.size >= 20) recent.sortedByDescending { it.releaseDate }.take(20) else chart.take(20)
}

internal data class DeezerArtist(val id: String, val name: String, val picture: String?, val fans: Int, val albums: Int, val link: String?)
internal data class DeezerAlbum(val id: String, val title: String, val artist: String, val cover: String?, val date: String?, val type: String)

private fun artistOf(o: no.aura.compat.JSONObject) = o.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) }?.let {
    DeezerArtist(it, o.optString("name"), publicHttps(o.optString("picture_xl").ifBlank { o.optString("picture_big") }), o.optInt("nb_fan"), o.optInt("nb_album"),
        o.optString("link").takeIf { l -> l.startsWith("https://www.deezer.com/") })
}
private fun albumOf(o: no.aura.compat.JSONObject, artist: String = "") = o.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) }?.let {
    DeezerAlbum(it, o.optString("title"), o.optJSONObject("artist")?.optString("name") ?: artist, publicHttps(o.optString("cover_big").ifBlank { o.optString("cover_medium") }),
        o.optString("release_date").takeIf { d -> d.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")) }, o.optString("record_type"))
}
private fun no.aura.compat.JSONArray?.objs() = (0 until (this?.length() ?: 0)).mapNotNull { this?.optJSONObject(it) }

internal suspend fun deezerArtist(id: String): DeezerArtist? = if (!id.matches(Regex("[0-9]{1,18}"))) null else ampJson("https://api.deezer.com/artist/$id")?.let(::artistOf)
internal suspend fun deezerArtistTop(id: String): List<AmpTrack> = ampJson("https://api.deezer.com/artist/$id/top?limit=10")?.optJSONArray("data").objs().mapNotNull { deezerTrack(it) }
internal suspend fun deezerArtistAlbums(id: String, name: String): List<DeezerAlbum> =
    ampJson("https://api.deezer.com/artist/$id/albums?limit=50")?.optJSONArray("data").objs().mapNotNull { albumOf(it, name) }.sortedByDescending { it.date }
internal suspend fun deezerRelated(id: String): List<DeezerArtist> = ampJson("https://api.deezer.com/artist/$id/related?limit=20")?.optJSONArray("data").objs().mapNotNull(::artistOf)
internal suspend fun deezerAlbumTracks(album: DeezerAlbum): List<AmpTrack> =
    ampJson("https://api.deezer.com/album/${album.id}/tracks?limit=100")?.optJSONArray("data").objs().mapNotNull { deezerTrack(it, album.cover, album.title) }
internal suspend fun deezerSearchArtists(q: String): List<DeezerArtist> =
    ampJson("https://api.deezer.com/search/artist?limit=12&q=" + URLEncoder.encode(q, "UTF-8"))?.optJSONArray("data").objs().mapNotNull(::artistOf)
internal suspend fun deezerSearchAlbums(q: String): List<DeezerAlbum> =
    ampJson("https://api.deezer.com/search/album?limit=12&q=" + URLEncoder.encode(q, "UTF-8"))?.optJSONArray("data").objs().mapNotNull { albumOf(it) }

/** Deezer's chart playlists (picture, size) for "Spillelister for deg". */
internal data class DeezerPlaylist(val id: String, val title: String, val picture: String?, val tracks: Int)

internal suspend fun chartPlaylists(): List<DeezerPlaylist> {
    val items = ampJson("https://api.deezer.com/chart/0/playlists?limit=12")?.optJSONArray("data") ?: return emptyList()
    return (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let { o ->
        o.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) }?.let {
            DeezerPlaylist(it, o.optString("title"), publicHttps(o.optString("picture_xl").ifBlank { o.optString("picture_big") }), o.optInt("nb_tracks"))
        }
    } }
}

internal suspend fun playlistTracks(list: DeezerPlaylist): List<AmpTrack> {
    val items = ampJson("https://api.deezer.com/playlist/${list.id}/tracks?limit=100")?.optJSONArray("data") ?: return emptyList()
    return (0 until items.length()).mapNotNull { i -> items.optJSONObject(i)?.let { o ->
        o.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) }?.let {
            AmpTrack("deezer:$it", o.optString("title"), o.optJSONObject("artist")?.optString("name").orEmpty(),
                publicHttps(o.optJSONObject("album")?.optString("cover_medium")), publicHttps(o.optString("preview")),
                album = o.optJSONObject("album")?.optString("title"), durationSec = o.optInt("duration").takeIf { d -> d > 0 })
        }
    } }
}

internal suspend fun discoverReleases(): List<AmpTrack> {
    val items = ampJson("https://api.deezer.com/chart/0/albums?limit=12")?.optJSONArray("data") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return@mapNotNull null
        AmpTrack(id, item.optString("title"), item.optJSONObject("artist")?.optString("name").orEmpty(),
            publicHttps(item.optString("cover_medium")))
    }
}

internal suspend fun releaseTracks(release: AmpTrack): List<AmpTrack> {
    val items = ampJson("https://api.deezer.com/album/${release.id}/tracks?limit=100")?.optJSONArray("data") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val item = items.optJSONObject(index) ?: return@mapNotNull null
        val id = item.optString("id").takeIf { it.matches(Regex("[0-9]{1,18}")) } ?: return@mapNotNull null
        AmpTrack("deezer:$id", item.optString("title"), item.optJSONObject("artist")?.optString("name") ?: release.artist,
            release.cover, publicHttps(item.optString("preview")), album = release.title, durationSec = item.optInt("duration").takeIf { it > 0 })
    }
}

internal fun publicHttps(value: String?): String? {
    val url = runCatching { URI(value ?: return null) }.getOrNull() ?: return null
    val host = url.host ?: return null
    return value.takeIf {
        url.scheme == "https" && url.userInfo == null && host.contains('.') &&
            !ServerAddress.isLoopbackOrUnspecified(host) && !ServerAddress.isPrivateLan(host) && !ServerAddress.isLinkLocal(host)
    }
}

internal class AmpPlayer(private val backend: AudioBackend, private val amp: AmpConnections, private var library: AmpLibrary,
    private val serverUrl: suspend (AmpTrack) -> String?) {
    var queue by mutableStateOf<List<AmpTrack>>(emptyList())
        private set
    var index by mutableIntStateOf(-1)
        private set
    var playing by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var advance by mutableIntStateOf(0)
        private set
    var request by mutableIntStateOf(0)
        private set
    private var shuffleOn by mutableStateOf(false)
    private var repeatModeState by mutableStateOf(no.aura.cortex.AuraRepeatMode.OFF)
    var shuffle: Boolean
        get() = shuffleOn
        set(value) { val r = remote; if (r != null) { r.shuffle(value); shuffleOn = value } else shuffleOn = value }
    var repeatMode: String
        get() = repeatModeState
        set(value) {
            val normalized = no.aura.cortex.AuraRepeatMode.normalize(value, null)
            val r = remote
            if (r != null) r.repeatMode(normalized)
            repeatModeState = normalized
        }
    var repeat: Boolean
        get() = repeatModeState != no.aura.cortex.AuraRepeatMode.OFF
        set(value) { repeatMode = if (value) no.aura.cortex.AuraRepeatMode.ALL else no.aura.cortex.AuraRepeatMode.OFF }
    fun cycleRepeat() {
        repeatMode = when (repeatModeState) {
            no.aura.cortex.AuraRepeatMode.OFF -> no.aura.cortex.AuraRepeatMode.ALL
            no.aura.cortex.AuraRepeatMode.ALL -> no.aura.cortex.AuraRepeatMode.ONE
            else -> no.aura.cortex.AuraRepeatMode.OFF
        }
    }
    private var loadedRequest = -1
    private var wantPlayback = false
    private var localCastLoaded = false
    private var localCastRetries = 0
    private var recoveringLocalCast = false
    val inApp get() = remote != null || backend.inApp

    // ---- AuraPlay: playing on another device ----------------------------------------------------------------
    // While [remote] is set this player shows the other device (song, queue, position …) and every action goes there;
    // the local queue is kept aside and comes back when playback returns to this device.
    var remote: no.aura.cortex.AuraPlayRemote? by mutableStateOf(null)
        private set
    var remoteName by mutableStateOf<String?>(null)
        private set
    private var remoteState by mutableStateOf<no.aura.cortex.AuraPlayRemote.State?>(null)
    private var localQueue: Pair<List<AmpTrack>, Int>? = null

    /** Start showing/controlling another device through [r] (already selected on that device). */
    fun attachRemote(r: no.aura.cortex.AuraPlayRemote, name: String) {
        if (remote == null) {
            localQueue = queue to index
            backend.pause()
        }
        remote = r
        remoteName = name
    }

    /** Called with each state the controlled device reports. */
    fun applyRemote(state: no.aura.cortex.AuraPlayRemote.State?) {
        if (remote == null || state == null) return
        remoteState = state
        queue = state.queue.map { AmpTrack(it.id.ifBlank { "remote:${it.title}|${it.artist}" }, it.title, it.artist, it.cover.takeIf { c -> c.startsWith("https://") }) }
        index = if (queue.isEmpty()) -1 else 0
        playing = state.playing
        shuffleOn = state.shuffle
        repeatModeState = no.aura.cortex.AuraRepeatMode.normalize(state.repeatMode, state.repeat)
        message = state.message
    }

    /** Back to this device. [resume] = the queue the other device had, continuing from [positionMs]. */
    fun detachRemote(resume: List<AmpTrack>? = null, positionMs: Long = 0L, play: Boolean = true) {
        remote = null
        remoteName = null
        remoteState = null
        val saved = localQueue
        localQueue = null
        playing = false
        if (!resume.isNullOrEmpty()) {
            play(resume, 0, positionMs)
            if (!play) wantPlayback = false
        } else if (saved != null) {
            queue = saved.first
            index = saved.second
            loadedRequest = -1
            message = null
        }
    }
    init {
        backend.listener = object : AudioBackend.Listener {
            override fun playingChanged(playing: Boolean) { if (remote == null) this@AmpPlayer.playing = playing }
            override fun ended() { if (remote == null) advance++ }
            override fun error() {
                if (remote != null || loadedRequest != request) return
                if (localCastLoaded && retryLocalCast(backend.position)) return
                message = t("Could not play the track.")
            }
        }
    }

    private fun retryLocalCast(positionMs: Long): Boolean {
        if (!wantPlayback || localCastRetries >= 4) return false
        localCastRetries++
        recoveringLocalCast = true
        pendingSeekMs = positionMs.coerceAtLeast(0L)
        message = t("Reconnecting audio …")
        request++
        return true
    }

    /** Seek to apply once the next load has started (AuraPlay handoff "continue where the phone was"). */
    private var pendingSeekMs = 0L

    fun play(tracks: List<AmpTrack>, start: Int, positionMs: Long = 0L) {
        remote?.let { r -> r.handoff((tracks.drop(start) + tracks.take(start)).map { it.toReference() }, positionMs); return }
        queue = tracks
        select(start)
        pendingSeekMs = positionMs.coerceAtLeast(0L)
    }

    fun add(track: AmpTrack) {
        remote?.let { it.add(track.toReference()); return }
        if (queue.size < 2000) queue = queue + track
        if (index == -1) select(0)
    }

    /** Insert right after the current song (AuraPlay "play next"). */
    fun insertNext(track: AmpTrack) {
        remote?.let { it.add(track.toReference(), next = true); return }
        if (queue.size >= 2000) return
        if (index == -1) { add(track); return }
        queue = queue.toMutableList().apply { add(index + 1, track) }
    }

    /** Remove the song at [position]; removing the current one moves on to the next. */
    fun removeAt(position: Int) {
        remote?.let { r -> r.remove((remoteState?.index ?: 0) + position); return }
        if (position !in queue.indices) return
        val wasCurrent = position == index
        queue = queue.toMutableList().apply { removeAt(position) }
        when {
            queue.isEmpty() -> { wantPlayback = false; index = -1; backend.stop() }
            wasCurrent -> select(position.coerceAtMost(queue.lastIndex))
            position < index -> index--
        }
    }

    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices || from == to) return
        val current = queue.getOrNull(index)
        queue = queue.toMutableList().apply { add(to, removeAt(from)) }
        index = queue.indexOfFirst { it === current }.takeIf { it >= 0 } ?: index
    }

    /** Clear everything after the current song. */
    fun clearUpcoming() {
        remote?.let { it.clearUpcoming(); return }
        if (index !in queue.indices) { queue = emptyList(); return }
        queue = queue.take(index + 1)
    }

    fun seekTo(positionMs: Long) {
        remote?.let { it.seek(positionMs); return }
        val ms = positionMs.coerceIn(0, duration().takeIf { it > 0 } ?: positionMs.coerceAtLeast(0))
        // Still loading this song: apply when it starts; otherwise seek now.
        if (loadedRequest != request) pendingSeekMs = ms else backend.seekTo(ms)
    }

    fun select(position: Int) {
        if (remote != null) return // jumping inside the other device's queue isn't part of AuraPlay yet
        if (position !in queue.indices) return
        localCastLoaded = false
        recoveringLocalCast = false
        localCastRetries = 0
        wantPlayback = true
        backend.stop()
        index = position
        message = t("Loading audio …")
        request++
    }

    fun position() = remoteState?.takeIf { remote != null }?.positionNowMs() ?: backend.position.coerceAtLeast(0L)
    fun duration() = remoteState?.takeIf { remote != null }?.durationMs ?: backend.duration.coerceAtLeast(0L)
    fun seekBy(offset: Long) { remote?.let { it.seek((position() + offset).coerceAtLeast(0)); return }; if (backend.seekable) backend.seekTo((position() + offset).coerceIn(0, duration())) }
    fun seekToFraction(fraction: Float) { remote?.let { it.seek((duration() * fraction).toLong()); return }; if (backend.seekable) backend.seekTo((duration() * fraction).toLong().coerceIn(0, duration())) }
    fun previous() { remote?.let { it.previous(); return }; if (position() > 3_000 || index == 0) seekToFraction(0f) else select(index - 1) }

    fun next(automatic: Boolean = false) {
        remote?.let { r -> if (!automatic) r.next(); return }
        if (index !in queue.indices) return
        when {
            automatic && repeatModeState == no.aura.cortex.AuraRepeatMode.ONE -> select(index)
            shuffle && queue.size > 1 -> select((index + (1 until queue.size).random()) % queue.size)
            index < queue.lastIndex -> select(index + 1)
            repeatModeState != no.aura.cortex.AuraRepeatMode.OFF -> select(0)
        }
    }

    fun selectLibrary(next: AmpLibrary) {
        if (library === next) return
        wantPlayback = false
        localCastLoaded = false
        backend.pause()
        remote = null
        remoteName = null
        remoteState = null
        localQueue = null
        queue = emptyList()
        index = -1
        playing = false
        message = null
        library = next
    }

    fun pause() {
        remote?.let { it.pause(); return }
        wantPlayback = false
        backend.pause()
    }
    var volume by mutableFloatStateOf(1f)
        private set
    fun changeVolume(value: Float) { volume = value.coerceIn(0f, 1f); backend.setVolume(volume) }
    fun resume() { remote?.let { it.play(); return }; if (!playing) toggle() }

    /** AuraPlay snapshot. "queue" keeps its v1 meaning (current song first, up to 40); v2 adds index/queueOffset. */
    fun remoteStatus(): Map<String, Any?> {
        val track = queue.getOrNull(index)
        val from = index.coerceAtLeast(0)
        return mapOf("title" to track?.title.orEmpty(), "artist" to track?.artist.orEmpty(),
            "album" to track?.album.orEmpty(), "cover" to track?.cover.orEmpty(), "playing" to playing,
            "positionMs" to position(), "durationMs" to duration(),
            "index" to index, "queueOffset" to from, "queueSize" to queue.size,
            "shuffle" to shuffle, "repeat" to repeat, "repeatMode" to repeatModeState, "message" to message,
            "auraplay" to no.aura.cortex.AuraConnectContract.AURAPLAY_VERSION,
            "queue" to queue.drop(from).take(40).map {
                mapOf("id" to it.id, "title" to it.title, "artist" to it.artist, "cover" to it.cover.orEmpty())
            })
    }

    fun toggle() {
        remote?.let { it.toggle(); return }
        if (loadedRequest != request || backend.failed) {
            if (message == t("Reconnecting audio …")) wantPlayback = !wantPlayback
            else if (message != t("Loading audio …")) select(index)
            return
        }
        if (playing) pause() else {
            wantPlayback = true
            if (backend.ended) backend.seekTo(0)
            backend.play()
        }
    }

    suspend fun load(requestId: Int) {
        if (remote != null) return
        if (requestId == loadedRequest) return
        val track = queue.getOrNull(index) ?: return
        val reconnecting = recoveringLocalCast
        if (reconnecting) delay(400L * localCastRetries) else library.played(track)
        if (request != requestId || remote != null) return
        // Cast tracks (AuraPlay v2) try their own source first; if this device can't open it, fall through to the
        // Deezer match below (their id is non-numeric, so that searches on artist + title).
        val castUrl = if (track.cast != null) serverUrl(track) else null
        if (request != requestId || remote != null || queue.getOrNull(index) !== track) return
        if (reconnecting && castUrl == null) {
            if (!retryLocalCast(pendingSeekMs)) message = t("Could not play the track.")
            return
        }
        val url = if (castUrl != null) castUrl else if (track.server != null || track.id.startsWith("amc:")) serverUrl(track) else if (track.directUrl != null) track.directUrl else {
            val deezerId = track.id.removePrefix("deezer:").takeIf { it.matches(Regex("[0-9]{1,18}")) }
            val arl = withContext(Dispatchers.IO) { amp.arl() }
            val exact = if (deezerId == null) discoverMusic("${track.artist} ${track.title}")
                .firstOrNull { it.title.equals(track.title, true) && it.artist.equals(track.artist, true) } else null
            val resolvedId = deezerId ?: exact?.id?.removePrefix("deezer:")
            val stream = if (arl != null && resolvedId != null) {
                publicHttps(ampJson("https://eclipse.ultramax.vip/$arl/stream/$resolvedId")?.optString("url"))
            } else null
            stream ?: track.preview ?: exact?.preview ?: resolvedId?.let {
                publicHttps(ampJson("https://api.deezer.com/track/$it")?.optString("preview"))
            }
        }
        if (request != requestId || remote != null || queue.getOrNull(index) !== track) return
        if (url == null) { message = t("The track has no available audio source."); return }
        localCastLoaded = castUrl?.startsWith("http://") == true && track.cast?.source == no.aura.cortex.AuraPlaySource.LOCAL
        recoveringLocalCast = false
        loadedRequest = requestId
        backend.load(url)
        if (request != requestId) return
        message = if (backend.inApp) null else t("Playing in an external player.")
        val startAt = pendingSeekMs
        pendingSeekMs = 0L
        if (startAt > 0) backend.seekTo(startAt)
        if (wantPlayback) backend.play()
    }

    fun release() = backend.release()
}
