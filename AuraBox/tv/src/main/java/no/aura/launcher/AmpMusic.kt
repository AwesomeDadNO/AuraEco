package no.aura.launcher

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.AudioAttributes
import kotlinx.coroutines.CancellationException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.cortex.AuraTrackReference
import no.aura.os.v2.mediaserver.*
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder

internal data class AmpTrack(
    val id: String, val title: String, val artist: String, val cover: String? = null,
    val preview: String? = null, val server: ServerMatch? = null, val directUrl: String? = null,
)

internal fun AuraTrackReference.toAmpTrack() = AmpTrack(id, title, artist, cover)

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
            publicHttps(item.optJSONObject("album")?.optString("cover_medium")), publicHttps(item.optString("preview")))
    }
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
            release.cover, publicHttps(item.optString("preview")))
    }
}

private fun publicHttps(value: String?): String? {
    val url = runCatching { URI(value ?: return null) }.getOrNull() ?: return null
    val host = url.host ?: return null
    return value.takeIf {
        url.scheme == "https" && url.userInfo == null && host.contains('.') &&
            !ServerAddress.isLoopbackOrUnspecified(host) && !ServerAddress.isPrivateLan(host) && !ServerAddress.isLinkLocal(host)
    }
}

internal suspend fun musicLibraries(servers: MediaServers, account: ServerAccount): List<MediaLibrary> =
    (servers.service.libraryPlayback.libraries(ServerProfile, account) as? MediaResult.Ok)?.value.orEmpty()
        .filter { it.type == LibraryType.MUSIC }

internal suspend fun musicTracks(servers: MediaServers, account: ServerAccount, library: MediaLibrary, start: Int): MediaPage? =
    (servers.service.libraryPlayback.items(ServerProfile, account, library, start) as? MediaResult.Ok)?.value

internal fun ampServerTrack(account: ServerAccount, item: MediaEntry) =
    AmpTrack("${account.key}:${item.id}", item.title, item.artist.orEmpty(), server = ServerMatch(account, item))

@OptIn(UnstableApi::class)
internal class AmpPlayer(context: Context, private val servers: MediaServers, private val amp: AmpConnections) {
    private val player = ExoPlayer.Builder(context).setAudioAttributes(AudioAttributes.DEFAULT, true).build()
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
    var shuffle by mutableStateOf(false)
    var repeat by mutableStateOf(false)
    private var loadedRequest = -1

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) advance++
            }
            override fun onPlayerError(error: PlaybackException) { message = "Kunne ikke spille av sporet." }
        })
    }

    fun play(tracks: List<AmpTrack>, start: Int) {
        queue = tracks
        select(start)
    }

    fun add(track: AmpTrack) {
        if (queue.size < 2000) queue = queue + track
        if (index == -1) select(0)
    }

    fun select(position: Int) {
        if (position !in queue.indices) return
        player.stop()
        player.clearMediaItems()
        index = position
        message = "Henter lyd …"
        request++
    }

    fun position() = player.currentPosition.coerceAtLeast(0L)
    fun duration() = player.duration.coerceAtLeast(0L)
    fun seekBy(offset: Long) {
        if (player.isCurrentMediaItemSeekable) player.seekTo((position() + offset).coerceIn(0, duration()))
    }

    fun seekToFraction(fraction: Float) {
        if (player.isCurrentMediaItemSeekable) player.seekTo((duration() * fraction).toLong().coerceIn(0, duration()))
    }

    fun previous() { if (position() > 3_000 || index == 0) seekToFraction(0f) else select(index - 1) }

    fun next(automatic: Boolean = false) {
        if (index !in queue.indices) return
        when {
            automatic && repeat -> select(index)
            shuffle && queue.size > 1 -> select((index + (1 until queue.size).random()) % queue.size)
            index < queue.lastIndex -> select(index + 1)
            repeat -> select(0)
        }
    }

    fun pause() = player.pause()

    fun resume() {
        if (!playing) toggle()
    }

    fun remoteStatus(): Map<String, Any?> {
        val track = queue.getOrNull(index)
        return mapOf("title" to track?.title.orEmpty(), "artist" to track?.artist.orEmpty(),
            "cover" to track?.cover.orEmpty(), "playing" to playing,
            "positionMs" to player.currentPosition.coerceAtLeast(0), "durationMs" to player.duration.coerceAtLeast(0),
            "queue" to queue.drop(index.coerceAtLeast(0)).take(40).map { mapOf("title" to it.title, "artist" to it.artist) })
    }

    fun toggle() {
        if (loadedRequest != request || player.playerError != null) {
            if (message != "Henter lyd …") select(index)
            return
        }
        if (playing) player.pause() else {
            if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            player.play()
        }
    }

    suspend fun load(requestId: Int) {
        if (requestId == loadedRequest) return
        val track = queue.getOrNull(index) ?: return
        val server = track.server
        if (server != null) {
            val resolved = servers.open(listOf(server), null, null)
            if (request != requestId) return
            if (resolved == null) { message = "Sporet er ikke tilgjengelig fra serveren."; return }
            val (match, handle) = resolved
            val service = servers.service.libraryPlayback
            val source = DataSource.Factory {
                ConfinedPlayerSource(handle) {
                    ConfinedMediaDataSource(handle) { service.streamHeaders(ServerProfile, match.account, handle) }
                }
            }
            player.setMediaSource(ProgressiveMediaSource.Factory(source).createMediaSource(MediaItem.fromUri(handle.url)))
        } else {
            if (track.directUrl != null) {
                player.setMediaItem(MediaItem.fromUri(track.directUrl))
                loadedRequest = requestId
                message = null
                player.prepare()
                player.play()
                return
            }
            val deezerId = track.id.removePrefix("deezer:").takeIf { it.matches(Regex("[0-9]{1,18}")) }
            val arl = withContext(Dispatchers.IO) { amp.arl() }
            val exact = if (deezerId == null) discoverMusic("${track.artist} ${track.title}")
                .firstOrNull { it.title.equals(track.title, true) && it.artist.equals(track.artist, true) } else null
            val resolvedId = deezerId ?: exact?.id?.removePrefix("deezer:")
            val stream = if (arl != null && resolvedId != null) {
                publicHttps(ampJson("https://eclipse.ultramax.vip/$arl/stream/$resolvedId")?.optString("url"))
            } else null
            val url = stream ?: track.preview ?: exact?.preview ?: resolvedId?.let {
                publicHttps(ampJson("https://api.deezer.com/track/$it")?.optString("preview"))
            }
            if (request != requestId) return
            if (url == null) { message = "Sporet har ingen tilgjengelig lydkilde."; return }
            player.setMediaItem(MediaItem.fromUri(url))
        }
        loadedRequest = requestId
        message = null
        player.prepare()
        player.play()
    }

    fun release() = player.release()
}
