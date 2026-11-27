package no.aura.box.jvm

import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readUTF8Line

import kotlinx.coroutines.IO

import no.aura.compat.System

import no.aura.box.t
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp
import no.aura.compat.JSONObject
import no.aura.compat.URI
import no.aura.compat.UUID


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
            cover = resolveAmcUrl(baseUrl, row.optString("cover_url")), directUrl = stream,
            album = row.optString("album").trim().ifBlank { null },
            durationSec = (row.optLong("duration_ms") / 1000).toInt().takeIf { it > 0 })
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

internal data class AmcArtist(val id: String, val name: String, val albums: Int, val tracks: Int, val image: String?)
internal data class AmcAlbum(val id: String, val title: String, val artist: String, val artistId: String, val year: Int?,
    val tracks: Int, val durationMs: Long, val cover: String?)

/** Sends [payload] as a UDP broadcast to [port] and collects (text, sender IP) answers for [windowMs]. */
internal expect suspend fun lanBroadcastProbe(payload: ByteArray, port: Int, windowMs: Long): List<Pair<String, String>>

internal class AmcConnection(env: JvmEnv) {
    private val vault = env.vault("aura_amc")
    private val deviceName = env.deviceName
    private val deviceType = env.deviceType.name // PHONE, TABLET, TV, DESKTOP: the types AMC accepts
    // Music search asks MusicBrainz (one lookup a second, with retries when it
    // is busy), so AMC can take well over the default 12 s to answer.
    private val http = UrlConnectionMediaHttp(4 * 1024 * 1024, readTimeoutMs = 30_000)
    private val deviceId = vault.get("device-id") ?: UUID.randomUUID().toString().also { vault.put("device-id", it) }
    var servers by mutableStateOf<List<AmcServer>>(emptyList())
        private set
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
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val connected get() = vault.get("token") != null && vault.get("base-url") != null
    val serverName get() = vault.get("server-name")

    suspend fun discover() {
        busy = true
        message = t("Searching for AuraMusic Companion …")
        val found = runCatching {
            val result = linkedMapOf<String, AmcServer>()
            lanBroadcastProbe("AURA-DISCOVER|1".encodeToByteArray(), 47132, 3_000).forEach { (text, host) ->
                parseAmcDiscovery(text, host)?.let { result[it.id] = it }
            }
            result.values.toList()
        }.getOrDefault(emptyList())
        servers = found
        message = if (found.isEmpty()) t("No server found automatically. You can type the address.") else null
        busy = false
    }

    suspend fun pair(rawAddress: String, code: String): Boolean {
        busy = true
        message = null
        val base = normalizeAddress(rawAddress)
        if (base == null || !code.trim().matches(Regex("[0-9]{6}"))) {
            message = t("Check the server address and the six-digit code.")
            busy = false
            return false
        }
        return try {
            val infoReply = http.send(MediaRequest("GET", "$base/api/link/info"))
            val info = infoReply.body?.let(::JSONObject)
            if (infoReply.code !in 200..299 || info?.optString("type") != "SERVER") {
                message = t("AuraMusic Companion was not found at this address.")
                false
            } else {
                val reply = http.send(MediaRequest("POST", "$base/api/link/claim", jsonBody = JsonOut.obj(
                    "code" to code.trim(), "device_id" to deviceId, "name" to deviceName, "type" to deviceType)))
                val body = reply.body?.let(::JSONObject)
                val token = body?.optString("token")?.takeIf(String::isNotBlank)
                if (reply.code !in 200..299 || token == null) {
                    message = if (reply.code == 403) t("Wrong or expired code.") else t("Could not connect to AMC.")
                    false
                } else {
                    val server = body.optJSONObject("server")
                    vault.put("base-url", base)
                    vault.put("token", token)
                    vault.put("server-name", server?.optString("server_name")?.takeIf(String::isNotBlank) ?: "AuraMusic Companion")
                    message = t("Connected to %s.", serverName)
                    refresh()
                    refreshMusicState()
                    true
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            message = t("AMC did not answer.")
            false
        } finally { busy = false }
    }

    suspend fun refresh(query: String = "") {
        val base = vault.get("base-url") ?: return
        val token = vault.get("token") ?: return
        val path = if (query.isBlank()) "/api/library/tracks?limit=100" else "/api/library/search?q=${enc(query)}&limit=100"
        val reply = http.send(MediaRequest("GET", base + path, mapOf("Authorization" to "Bearer $token")))
        if (reply.code == 401) {
            vault.remove("token")
            tracks = emptyList()
            message = t("The AMC pairing has expired. Connect again.")
            return
        }
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (reply.code in 200..299 && body != null) {
            tracks = parseAmcTracks(body, base)
            message = null
        } else message = t("Could not load the music library.")
    }

    suspend fun discoverMusic(query: String) {
        val clean = query.trim()
        if (clean.length < 2) { releases = emptyList(); songs = emptyList(); return }
        val base = vault.get("base-url") ?: return
        val token = vault.get("token") ?: return
        val reply = http.send(MediaRequest("GET", "$base/api/music/search?q=${enc(clean)}",
            mapOf("Authorization" to "Bearer $token")))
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
            message = t("Could not search for new music through AMC.")
        }
    }

    suspend fun refreshMusicState() {
        val base = vault.get("base-url") ?: return
        val token = vault.get("token") ?: return
        val headers = mapOf("Authorization" to "Bearer $token")
        val statusReply = http.send(MediaRequest("GET", "$base/api/music/status", headers))
        statusReply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { statusReply.code in 200..299 }?.let { musicStatus = parseAmcMusicStatus(it) }
        val downloadsReply = http.send(MediaRequest("GET", "$base/api/music/downloads", headers))
        downloadsReply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
            ?.takeIf { downloadsReply.code in 200..299 }?.let { downloads = parseAmcDownloads(it) }
        if (statusReply.code == 401 || downloadsReply.code == 401) expirePairing()
    }

    suspend fun requestDownload(release: AmcRelease): Boolean {
        val base = vault.get("base-url") ?: return false
        val token = vault.get("token") ?: return false
        val reply = http.send(MediaRequest("POST", "$base/api/music/downloads",
            mapOf("Authorization" to "Bearer $token"), JsonOut.obj("release_id" to release.id)))
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        val ok = reply.code in 200..299
        message = if (ok) t("%s is in the AMC download queue.", release.title)
        else body?.optString("error")?.takeIf(String::isNotBlank) ?: t("AMC could not start the download.")
        if (ok) refreshMusicState()
        return ok
    }

    /** Ask the connected AMC to resolve and queue a matching artist/album from its configured sources. */
    suspend fun requestDownload(artist: String, album: String): Boolean {
        val cleanArtist = artist.trim().take(160)
        val cleanAlbum = album.trim().take(200)
        if (!connected || !musicStatus.download || !musicStatus.canDownload || cleanArtist.isBlank() || cleanAlbum.isBlank()) {
            message = t("AMC downloads are unavailable for this account or album.")
            return false
        }
        val base = vault.get("base-url") ?: return false
        val token = vault.get("token") ?: return false
        val reply = http.send(MediaRequest("POST", "$base/api/music/downloads",
            mapOf("Authorization" to "Bearer $token"), JsonOut.obj("artist" to cleanArtist, "album" to cleanAlbum)))
        val body = reply.body?.let { runCatching { JSONObject(it) }.getOrNull() }
        val ok = reply.code in 200..299
        message = if (ok) t("%s — %s is in the AMC download queue.", cleanArtist, cleanAlbum)
        else body?.optString("error")?.takeIf(String::isNotBlank) ?: t("AMC could not start the download.")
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
                if (connected) delay(5_000)
            }
        }
    }

    private suspend fun readEventStream() {
        val base = vault.get("base-url") ?: return
        val token = vault.get("token") ?: return
        no.aura.compat.Http.client.prepareGet("$base/api/events") {
            header("Authorization", "Bearer $token")
            header("Accept", "text/event-stream")
            timeout { connectTimeoutMillis = 10_000; socketTimeoutMillis = 70_000; requestTimeoutMillis = Long.MAX_VALUE }
        }.execute { response ->
            if (response.status.value == 401) {
                withContext(Dispatchers.Main) { expirePairing() }
                return@execute
            }
            if (response.status.value !in 200..299) return@execute
            val channel = response.bodyAsChannel()
            var event = ""
            var data = StringBuilder()
            while (true) {
                val line = channel.readUTF8Line(64 * 1024) ?: break
                when {
                    line.startsWith("event:") -> event = line.substringAfter(':').trim()
                    line.startsWith("data:") -> data.append(line.substringAfter(':').trim())
                    line.isBlank() && event.isNotBlank() -> {
                        val name = event
                        val payload = data.toString()
                        withContext(Dispatchers.Main) { applyEvent(name, payload) }
                        event = ""
                        data = StringBuilder()
                    }
                }
            }
        }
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
                val update = parseAmcDownloads(JSONObject().put("items", no.aura.compat.JSONArray().put(root))).firstOrNull()
                if (root.optString("state") == "removed") downloads = downloads.filterNot { it.id == root.optString("id") }
                else if (update != null) downloads = (listOf(update) + downloads.filterNot { it.id == update.id })
                if (root.optString("state") == "done") refresh()
            }
            AmcEventKind.IGNORE -> Unit
        }
    }

    private fun expirePairing() {
        vault.remove("token")
        tracks = emptyList()
        releases = emptyList()
        songs = emptyList()
        downloads = emptyList()
        message = t("The AMC pairing has expired. Connect again.")
    }

    fun disconnect() {
        listOf("token", "base-url", "server-name").forEach(vault::remove)
        tracks = emptyList()
        releases = emptyList()
        songs = emptyList()
        downloads = emptyList()
        musicStatus = AmcMusicStatus(false, false, false, "", emptyList())
        servers = emptyList()
        message = null
    }

    // ---- Library browsing (GET /api/library/artists, /artists/{id}, /albums, /albums/{id}) ----

    private suspend fun libraryJson(path: String): JSONObject? {
        val base = vault.get("base-url") ?: return null
        val token = vault.get("token") ?: return null
        val reply = http.send(MediaRequest("GET", base + path, mapOf("Authorization" to "Bearer $token")))
        if (reply.code == 401) { expirePairing(); return null }
        return reply.body?.takeIf { reply.code in 200..299 }?.let { runCatching { JSONObject(it) }.getOrNull() }
    }

    private fun artistOf(o: JSONObject, base: String) = o.optString("id").takeIf(String::isNotBlank)?.let {
        AmcArtist(it, o.optString("name"), o.optInt("album_count"), o.optInt("track_count"), resolveAmcUrl(base, o.optString("image_url"))?.let { u -> "$u&size=512" })
    }
    private fun albumOf(o: JSONObject, base: String) = o.optString("id").takeIf(String::isNotBlank)?.let {
        AmcAlbum(it, o.optString("title"), o.optString("artist"), o.optString("artist_id"), o.optInt("year").takeIf { y -> y > 0 },
            o.optInt("track_count"), o.optLong("duration_ms"), resolveAmcUrl(base, o.optString("cover_url"))?.let { u -> "$u&size=512" })
    }

    suspend fun libraryArtists(offset: Int = 0): List<AmcArtist> {
        val base = vault.get("base-url") ?: return emptyList()
        val rows = libraryJson("/api/library/artists?offset=$offset&limit=500")?.optJSONArray("items") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let { o -> artistOf(o, base) } }
    }

    suspend fun libraryAlbums(sort: String = "recent", offset: Int = 0): List<AmcAlbum> {
        val base = vault.get("base-url") ?: return emptyList()
        val rows = libraryJson("/api/library/albums?sort=$sort&offset=$offset&limit=200")?.optJSONArray("items") ?: return emptyList()
        return (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let { o -> albumOf(o, base) } }
    }

    /** An artist and their albums (oldest first). */
    suspend fun libraryArtist(id: String): Pair<AmcArtist, List<AmcAlbum>>? {
        val base = vault.get("base-url") ?: return null
        if (!id.matches(Regex("[A-Za-z0-9._:-]{1,160}"))) return null
        val root = libraryJson("/api/library/artists/${enc(id)}") ?: return null
        val artist = root.optJSONObject("artist")?.let { artistOf(it, base) } ?: return null
        val albums = root.optJSONArray("albums")?.let { rows -> (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.let { o -> albumOf(o, base) } } }.orEmpty()
        return artist to albums
    }

    /** Library search: artists, albums and tracks on AMC (every word must match; accents ignored). */
    suspend fun librarySearch(q: String): Triple<List<AmcArtist>, List<AmcAlbum>, List<AmpTrack>> {
        val base = vault.get("base-url") ?: return Triple(emptyList(), emptyList(), emptyList())
        val root = libraryJson("/api/library/search?q=${enc(q.trim().take(120))}&limit=30") ?: return Triple(emptyList(), emptyList(), emptyList())
        val artists = root.optJSONArray("artists")?.let { r -> (0 until r.length()).mapNotNull { r.optJSONObject(it)?.let { o -> artistOf(o, base) } } }.orEmpty()
        val albums = root.optJSONArray("albums")?.let { r -> (0 until r.length()).mapNotNull { r.optJSONObject(it)?.let { o -> albumOf(o, base) } } }.orEmpty()
        val tracks = parseAmcTracks(JSONObject().put("items", root.optJSONArray("tracks") ?: no.aura.compat.JSONArray()), base)
        return Triple(artists, albums, tracks)
    }

    /** An album's tracks in disc/track order. */
    suspend fun libraryAlbum(id: String): Pair<AmcAlbum, List<AmpTrack>>? {
        val base = vault.get("base-url") ?: return null
        if (!id.matches(Regex("[A-Za-z0-9._:-]{1,160}"))) return null
        val root = libraryJson("/api/library/albums/${enc(id)}") ?: return null
        val album = root.optJSONObject("album")?.let { albumOf(it, base) } ?: return null
        val tracks = parseAmcTracks(JSONObject().put("items", root.optJSONArray("tracks") ?: no.aura.compat.JSONArray()), base)
            .map { it.copy(album = album.title, cover = it.cover?.let { c -> "$c&size=512" } ?: album.cover) }
        return album to tracks
    }

    private fun normalizeAddress(raw: String): String? {
        val text = raw.trim().let { if (it.startsWith("http://") || it.startsWith("https://")) it else "http://$it" }
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val host = uri.host
        if (uri.scheme !in setOf("http", "https") || uri.userInfo != null || uri.query != null || uri.fragment != null || host == null) return null
        return "${uri.scheme}://${if (':' in host) "[$host]" else host}${if (uri.port > 0) ":${uri.port}" else ""}"
    }
    private fun enc(text: String) = no.aura.compat.URLEncoder.encode(text, "UTF-8").replace("+", "%20")
}
