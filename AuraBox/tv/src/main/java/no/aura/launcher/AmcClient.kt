package no.aura.launcher

import no.aura.box.t

import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URI

internal val LocalAmc = staticCompositionLocalOf<AmcConnection?> { null }

internal data class AmcServer(val id: String, val name: String, val baseUrl: String)
internal data class AmcRelease(val id: String, val title: String, val artist: String, val year: String,
    val type: String, val cover: String?, val inLibrary: String? = null) {
    val subtitle get() = listOf(year, type).filter(String::isNotBlank).joinToString(" · ")
}
internal data class AmcSong(val id: String, val title: String, val artist: String, val album: String,
    val releaseId: String, val year: String, val cover: String?, val inLibrary: String?)
internal data class AmcMusicStatus(val discover: Boolean, val download: Boolean, val canDownload: Boolean,
    val service: String, val sources: List<String>)
internal data class AmcMusicSearch(val library: List<AmpTrack>, val albums: List<AmcRelease>,
    val songs: List<AmcSong>, val error: String? = null,
    /** A newer search from this device replaced this one on AMC: ignore it. */
    val superseded: Boolean = false)
internal data class AmcDownload(val id: String, val artist: String, val album: String, val state: String,
    val status: String, val progress: Float, val albumIds: List<String>, val mine: Boolean, val error: String)
internal enum class AmcEventKind { HELLO, LIBRARY, DOWNLOAD, IGNORE }
internal fun amcEventKind(name: String) = when (name) {
    "hello" -> AmcEventKind.HELLO
    "library" -> AmcEventKind.LIBRARY
    "download" -> AmcEventKind.DOWNLOAD
    else -> AmcEventKind.IGNORE
}

internal fun parseAmcMusicStatus(root: JSONObject) = AmcMusicStatus(
    discover = root.optBoolean("discover"),
    download = root.optBoolean("download"),
    canDownload = root.optBoolean("can_download"),
    service = root.optString("service"),
    sources = root.optJSONArray("search_sources")?.let { rows ->
        (0 until rows.length()).mapNotNull { rows.optString(it).takeIf(String::isNotBlank) }
    }.orEmpty(),
)

internal fun parseAmcDiscovery(message: String, host: String): AmcServer? {
    if (!message.startsWith("AURA-HERE|")) return null
    val fields = message.removePrefix("AURA-HERE|").split('|').map(::decodeAuraField)
    if (fields.size != 5 || fields[0] != "1" || fields[3] != "SERVER") return null
    val id = fields[1].takeIf { it.matches(Regex("[A-Za-z0-9._:-]{1,128}")) } ?: return null
    val port = fields[4].toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
    val cleanHost = host.takeIf { it.matches(Regex("[0-9a-fA-F:.]{2,64}")) } ?: return null
    val bracketed = if (':' in cleanHost && !cleanHost.startsWith("[")) "[$cleanHost]" else cleanHost
    return AmcServer(id, fields[2].filterNot(Char::isISOControl).take(48), "http://$bracketed:$port")
}

private fun decodeAuraField(value: String) = value
    .replace("%0D", "\r", true).replace("%0A", "\n", true)
    .replace("%7C", "|", true).replace("%25", "%", true)

internal fun parseAmcTracks(root: JSONObject, baseUrl: String): List<AmpTrack> {
    val items = root.optJSONArray("items") ?: root.optJSONArray("tracks") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val row = items.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("id").takeIf { it.matches(Regex("[A-Za-z0-9._:-]{1,160}")) } ?: return@mapNotNull null
        val title = row.optString("title").trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val stream = resolveAmcUrl(baseUrl, row.optString("stream_url")) ?: return@mapNotNull null
        AmpTrack("amc:$id", title, row.optString("artist").trim(),
            cover = resolveAmcUrl(baseUrl, row.optString("cover_url")), directUrl = stream)
    }
}

internal fun parseAmcReleases(root: JSONObject): List<AmcRelease> {
    val items = root.optJSONArray("albums") ?: return emptyList()
    return (0 until items.length()).mapNotNull { index ->
        val row = items.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("id").takeIf { it.matches(Regex("[A-Za-z0-9-]{1,100}")) } ?: return@mapNotNull null
        val title = row.optString("title").trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
        AmcRelease(id, title, row.optString("artist").trim(), row.optString("year").trim(),
            row.optString("type").trim(), row.optString("cover_url").takeIf { it.startsWith("https://") },
            row.optString("in_library").takeIf(String::isNotBlank))
    }
}

internal fun parseAmcMusicSearch(root: JSONObject, baseUrl: String): AmcMusicSearch {
    val library = root.optJSONObject("library")?.let { parseAmcTracks(it, baseUrl) }.orEmpty()
    val albums = parseAmcReleases(root)
    val rows = root.optJSONArray("songs")
    val songs = if (rows == null) emptyList() else (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val title = row.optString("title").trim().takeIf(String::isNotEmpty) ?: return@mapNotNull null
        val releaseId = row.optString("release_id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        AmcSong(id, title, row.optString("artist").trim(), row.optString("album").trim(), releaseId,
            row.optString("year").trim(), row.optString("cover_url").takeIf { it.startsWith("https://") },
            row.optString("in_library").takeIf(String::isNotBlank))
    }
    return AmcMusicSearch(library, albums, songs, root.optString("error").takeIf(String::isNotBlank),
        superseded = root.optBoolean("superseded", false))
}

internal fun parseAmcDownloads(root: JSONObject): List<AmcDownload> {
    val rows = root.optJSONArray("items") ?: return emptyList()
    return (0 until rows.length()).mapNotNull { index ->
        val row = rows.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val albumIds = row.optJSONArray("album_ids")?.let { values ->
            (0 until values.length()).mapNotNull { values.optString(it).takeIf(String::isNotBlank) }
        }.orEmpty()
        AmcDownload(id, row.optString("artist"), row.optString("album"), row.optString("state"),
            row.optString("status"), row.optDouble("progress", 0.0).toFloat().coerceIn(0f, 1f), albumIds,
            row.optBoolean("mine"), row.optString("error"))
    }
}

private fun resolveAmcUrl(baseUrl: String, value: String): String? {
    if (value.isBlank()) return null
    val base = runCatching { URI(baseUrl.trimEnd('/') + "/") }.getOrNull() ?: return null
    val resolved = runCatching { base.resolve(value) }.getOrNull() ?: return null
    return resolved.toString().takeIf { resolved.host == base.host && resolved.port == base.port && resolved.scheme == base.scheme }
}

internal class AmcConnection(private val core: no.aura.corelink.AuraCoreClient) {
    // Music search asks MusicBrainz (one lookup a second, with retries when it
    // is busy), so AMC can take well over the default 12 s to answer.
    private val http = UrlConnectionMediaHttp(4 * 1024 * 1024, readTimeoutMs = 30_000)
    var tracks by mutableStateOf<List<AmpTrack>>(emptyList())
        private set
    var releases by mutableStateOf<List<AmcRelease>>(emptyList())
        private set
    var songs by mutableStateOf<List<AmcSong>>(emptyList())
        private set
    var musicStatus by mutableStateOf(AmcMusicStatus(false, false, false, "", emptyList()))
        private set
    var downloads by mutableStateOf<List<AmcDownload>>(emptyList())
        private set
    var message by mutableStateOf<String?>(null)
        private set
    private var rejected by mutableStateOf<no.aura.corelink.AuraCoreClient.Pairing?>(null)
    private val session get() = core.musicSession?.takeUnless { it === rejected }
    val connected get() = session != null
    val connection get() = core.musicSession
    val serverName get() = session?.server?.name

    suspend fun refresh(query: String = "") {
        val current = session ?: return
        val base = current.server.address
        val token = current.token
        val path = if (query.isBlank()) "/api/v1/library/tracks?limit=100" else "/api/v1/library/search?q=${Uri.encode(query)}&limit=100"
        val reply = http.send(MediaRequest("GET", base + path, mapOf("Authorization" to "Bearer $token")))
        if (session !== current) return
        if (reply.code == 401) {
            expirePairing(current)
            return
        }
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (reply.code in 200..299 && body != null) {
            tracks = parseAmcTracks(body, base)
            message = null
        } else message = "Kunne ikke hente musikkbiblioteket."
    }

    suspend fun discoverMusic(query: String) {
        val clean = query.trim()
        if (clean.length < 2) { releases = emptyList(); songs = emptyList(); return }
        val current = session ?: return
        val base = current.server.address
        val token = current.token
        val reply = http.send(MediaRequest("GET", "$base/api/v1/music/search?q=${Uri.encode(clean)}",
            mapOf("Authorization" to "Bearer $token")))
        if (session !== current) return
        if (reply.code == 401) { expirePairing(current); return }
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (reply.code in 200..299 && body != null) {
            val result = parseAmcMusicSearch(body, base)
            if (result.superseded) return
            tracks = result.library
            releases = result.albums
            songs = result.songs
            message = result.error
        } else {
            releases = emptyList()
            songs = emptyList()
            message = "Kunne ikke søke etter ny musikk via AMC."
        }
    }

    suspend fun refreshMusicState() {
        val current = session ?: return
        val base = current.server.address
        val token = current.token
        val headers = mapOf("Authorization" to "Bearer $token")
        val statusReply = http.send(MediaRequest("GET", "$base/api/v1/music/status", headers))
        if (session !== current) return
        if (statusReply.code == 401) { expirePairing(current); return }
        if (statusReply.code == 404) { message = t("AMC is unavailable on this AuraCore server."); return }
        statusReply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { statusReply.code in 200..299 }?.let { musicStatus = parseAmcMusicStatus(it) }
        val downloadsReply = http.send(MediaRequest("GET", "$base/api/v1/music/downloads", headers))
        if (session !== current) return
        downloadsReply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { downloadsReply.code in 200..299 }?.let { downloads = parseAmcDownloads(it) }
        if (downloadsReply.code == 401) expirePairing(current)
    }

    suspend fun requestDownload(release: AmcRelease): Boolean {
        val current = session ?: return false
        val base = current.server.address
        val token = current.token
        val reply = http.send(MediaRequest("POST", "$base/api/v1/music/downloads",
            mapOf("Authorization" to "Bearer $token"), JsonOut.obj("release_id" to release.id)))
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (session !== current) return false
        if (reply.code == 401) { expirePairing(current); return false }
        val ok = reply.code in 200..299
        message = if (ok) "${release.title} er lagt i nedlastingskøen på AMC."
        else body?.optString("error")?.takeIf(String::isNotBlank) ?: "AMC kunne ikke starte nedlastingen."
        if (ok) refreshMusicState()
        return ok
    }

    suspend fun events() {
        while (connected) {
            try {
                readEventStream()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // A temporarily unavailable event stream is retried below.
            }
            if (connected) delay(5_000)
        }
    }

    private suspend fun readEventStream() = withContext(Dispatchers.IO) {
        val current = session ?: return@withContext
        val base = current.server.address
        val token = current.token
        val connection = (URI("$base/api/v1/events").toURL().openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = false
            requestMethod = "GET"
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "text/event-stream")
            connectTimeout = 10_000
            readTimeout = 70_000
        }
        try {
            if (connection.responseCode == 401) {
                withContext(Dispatchers.Main) { expirePairing(current) }
                return@withContext
            }
            if (connection.responseCode !in 200..299) return@withContext
            BufferedReader(InputStreamReader(connection.inputStream)).use { reader ->
                var event = ""
                var data = StringBuilder()
                while (true) {
                    val line = reader.readLine() ?: break
                    when {
                        line.startsWith("event:") -> event = line.substringAfter(':').trim()
                        line.startsWith("data:") -> data.append(line.substringAfter(':').trim())
                        line.isBlank() && event.isNotBlank() -> {
                            val name = event
                            val payload = data.toString()
                            withContext(Dispatchers.Main) { if (session === current) applyEvent(name, payload) }
                            event = ""
                            data = StringBuilder()
                        }
                    }
                }
            }
        } finally { connection.disconnect() }
    }

    private suspend fun applyEvent(name: String, payload: String) {
        val root = runCatching { JSONObject(payload) }.getOrNull() ?: return
        when (amcEventKind(name)) {
            AmcEventKind.HELLO -> {
                root.optJSONObject("music")?.let { musicStatus = parseAmcMusicStatus(it) }
                root.optJSONArray("downloads")?.let { downloads = parseAmcDownloads(JSONObject().put("items", it)) }
                refresh()
            }
            AmcEventKind.LIBRARY -> refresh()
            AmcEventKind.DOWNLOAD -> {
                val update = parseAmcDownloads(JSONObject().put("items", org.json.JSONArray().put(root))).firstOrNull()
                if (root.optString("state") == "removed") downloads = downloads.filterNot { it.id == root.optString("id") }
                else if (update != null) downloads = (listOf(update) + downloads.filterNot { it.id == update.id })
                if (root.optString("state") == "done") refresh()
            }
            AmcEventKind.IGNORE -> Unit
        }
    }

    private fun expirePairing(current: no.aura.corelink.AuraCoreClient.Pairing) {
        if (session !== current) return
        rejected = current
        reset()
        message = t("AuraCore pairing has expired. Pair again in Settings.")
    }

    fun reset() {
        tracks = emptyList()
        releases = emptyList()
        songs = emptyList()
        downloads = emptyList()
        musicStatus = AmcMusicStatus(false, false, false, "", emptyList())
        message = null
    }

}
