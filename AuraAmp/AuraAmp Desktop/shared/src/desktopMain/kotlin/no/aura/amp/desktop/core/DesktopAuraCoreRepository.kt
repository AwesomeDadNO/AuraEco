package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.cortex.AuraGuard
import org.json.JSONArray
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder

/**
 * Desktop port of AuraAmp Android's AmcManager + AuraSyncManager:
 *  - UDP LAN server discovery (`AURA-DISCOVER|1` on port 47132)
 *  - 6-digit pairing via `POST /api/link/claim` with automatic TLS-pinned HTTPS upgrade (`AuraCoreTls`)
 *  - Library tracks, albums, synced playlists, likes, followed artists, search, and FLAC stream URLs
 */
class DesktopAuraCoreRepository(
    private val vault: AuraGuard.SecureStorage = DesktopStorage.vault("auracore"),
) : AuraCoreRepository {

    private val _connectionInfo = MutableStateFlow(loadSavedInfo())
    override val connectionInfo: StateFlow<AuraCoreConnectionInfo> = _connectionInfo.asStateFlow()

    init {
        vault.get(AuraCoreTls.KEY_TLS_PIN)?.takeIf { it.isNotBlank() }?.let { AuraCoreTls.trust(it) }
    }

    private fun loadSavedInfo(): AuraCoreConnectionInfo {
        val url = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val pin = vault.get(AuraCoreTls.KEY_TLS_PIN).orEmpty()
        val name = vault.get(AuraCoreTls.KEY_SERVER_NAME).orEmpty()
        val id = vault.get(AuraCoreTls.KEY_SERVER_ID).orEmpty()
        val plain = vault.get(AuraCoreTls.KEY_PLAIN_URL).orEmpty()
        val connected = url.isNotBlank() && token.isNotBlank()
        return AuraCoreConnectionInfo(
            connected = connected,
            serverId = id,
            serverName = name.ifBlank { if (connected) "AuraCore" else "" },
            baseUrl = url,
            plainUrl = plain,
            tlsPinned = pin.isNotBlank(),
            statusMessage = if (connected) {
                if (pin.isNotBlank()) "Tilkoblet (TLS-pinned HTTPS)" else "Tilkoblet AuraCore"
            } else {
                "Ikke tilkoblet AuraCore"
            },
        )
    }

    override suspend fun discoverServers(timeoutMs: Long): List<DiscoveredCoreServer> = withContext(Dispatchers.IO) {
        val servers = mutableListOf<DiscoveredCoreServer>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket()
            socket.broadcast = true
            socket.soTimeout = 700

            val probe = "AURA-DISCOVER|1".toByteArray(Charsets.UTF_8)
            val packet = DatagramPacket(probe, probe.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT)
            socket.send(packet)

            val buffer = ByteArray(2048)
            val startMs = System.currentTimeMillis()
            while (System.currentTimeMillis() - startMs < timeoutMs) {
                try {
                    val recv = DatagramPacket(buffer, buffer.size)
                    socket.receive(recv)
                    val msg = String(recv.data, 0, recv.length, Charsets.UTF_8).trim()
                    val parts = msg.split("|")
                    if (parts.size >= 6 && parts[0] == "AURA-HERE" && (parts[4] == "SERVER" || parts[4] == "CORE")) {
                        val apiVer = parts[1].toIntOrNull() ?: 1
                        val serverId = parts[2]
                        val serverName = parts[3]
                        val port = parts[5].toIntOrNull() ?: 8989
                        val ip = recv.address.hostAddress ?: continue
                        val baseUrl = "http://$ip:$port"
                        if (servers.none { it.serverId == serverId || it.baseUrl == baseUrl }) {
                            servers.add(DiscoveredCoreServer(serverId, serverName, baseUrl, apiVer))
                        }
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { socket?.close() }
        }
        servers
    }

    override suspend fun claimCode(
        baseUrl: String,
        code: String,
        deviceName: String,
    ): Result<AuraCoreConnectionInfo> = withContext(Dispatchers.IO) {
        try {
            val normalizedInput = normalizeBaseUrl(baseUrl)
            if (normalizedInput.isBlank()) return@withContext Result.failure(Exception("Oppgi serveradresse (f.eks. http://192.168.1.10:8989)."))
            val cleanCode = code.trim().replace(Regex("[^0-9]"), "")
            if (cleanCode.length != 6) return@withContext Result.failure(Exception("Paringskoden må bestå av 6 sifre."))

            val twin = AuraCoreTls.encryptedTwin(normalizedInput)
            twin?.let { AuraCoreTls.trust(it.pin) }
            val cleanUrl = twin?.url ?: normalizedInput

            val body = JSONObject().apply {
                put("code", cleanCode)
                put("device_id", "auraamp_desktop_" + (System.currentTimeMillis() % 100000))
                put("name", deviceName.ifBlank { DesktopStorage.deviceName })
                put("type", "DESKTOP")
            }

            val conn = (URI("$cleanUrl/api/link/claim").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Accept", "application/json")
                doOutput = true
                outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }

            val responseCode = conn.responseCode
            val responseText = runCatching {
                (if (responseCode in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
            }.getOrDefault("")
            conn.disconnect()

            if (responseCode !in 200..299) {
                val errMsg = runCatching { JSONObject(responseText).optString("error") }.getOrNull().orEmpty()
                val userMsg = when (errMsg) {
                    "wrong_code" -> "Feil eller utløpt paringskode."
                    "too_many_attempts" -> "For mange feil forsøk. Prøv igjen om litt."
                    "bad_device" -> "Ugyldig enhets-ID."
                    else -> "Paring feilet: ${errMsg.ifBlank { "HTTP $responseCode" }}"
                }
                return@withContext Result.failure(Exception(userMsg))
            }

            val json = JSONObject(responseText)
            val token = json.optString("token")
            val serverObj = json.optJSONObject("server")
            val serverId = serverObj?.optString("server_id")?.takeIf { it.isNotBlank() }
                ?: json.optString("server_id", "auracore")
            val serverName = serverObj?.optString("server_name")?.takeIf { it.isNotBlank() }
                ?: json.optString("server_name", "AuraCore")

            if (token.isBlank()) return@withContext Result.failure(Exception("AuraCore sendte ingen enhetstoken."))

            vault.put(AuraCoreTls.KEY_SERVER_URL, cleanUrl)
            vault.put(AuraCoreTls.KEY_ACCESS_TOKEN, token)
            vault.put(AuraCoreTls.KEY_SERVER_ID, serverId)
            vault.put(AuraCoreTls.KEY_SERVER_NAME, serverName)
            if (twin != null) {
                vault.put(AuraCoreTls.KEY_PLAIN_URL, normalizedInput)
                vault.put(AuraCoreTls.KEY_TLS_PIN, twin.pin)
            } else {
                vault.remove(AuraCoreTls.KEY_PLAIN_URL)
                vault.remove(AuraCoreTls.KEY_TLS_PIN)
            }

            val info = loadSavedInfo()
            _connectionInfo.value = info
            Result.success(info)
        } catch (e: Exception) {
            Result.failure(Exception("Kunne ikke koble til AuraCore: ${e.message}"))
        }
    }

    override suspend fun loadLibrary(): Result<AuraCoreLibraryData> = withContext(Dispatchers.IO) {
        AuraCoreTls.upgrade(vault)
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(Exception("Ikke tilkoblet AuraCore."))
        }
        vault.get(AuraCoreTls.KEY_TLS_PIN)?.takeIf { it.isNotBlank() }?.let { AuraCoreTls.trust(it) }

        try {
            val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)

            // 1. Library summary
            var artistsCount = 0
            var albumsCount = 0
            var tracksCount = 0
            httpGet(baseUrl, "/api/library", token)?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    artistsCount = obj.optInt("artists", 0)
                    albumsCount = obj.optInt("albums", 0)
                    tracksCount = obj.optInt("tracks", 0)
                }
            }

            // 2. Sync state (likes, playlists, followed artists)
            val likedIds = mutableSetOf<String>()
            val followedArtists = mutableSetOf<String>()
            val playlists = mutableListOf<AuraCorePlaylist>()
            httpGet(baseUrl, "/api/v1/sync/state", token)?.let { raw ->
                runCatching {
                    val root = JSONObject(raw)
                    val likesObj = root.optJSONObject("likes")
                    val likedArr = likesObj?.optJSONArray("tracks") ?: JSONArray()
                    for (i in 0 until likedArr.length()) {
                        val item = likedArr.optJSONObject(i) ?: continue
                        val id = item.optString("entity_id").ifBlank { item.optString("id") }
                        if (id.isNotBlank()) likedIds.add(id)
                    }
                    val artistArr = likesObj?.optJSONArray("artists") ?: JSONArray()
                    for (i in 0 until artistArr.length()) {
                        val item = artistArr.optJSONObject(i) ?: continue
                        val name = item.optString("title").ifBlank { item.optString("entity_id").removePrefix("name:") }
                        if (name.isNotBlank()) followedArtists.add(name)
                    }
                    val plArr = root.optJSONArray("playlists") ?: JSONArray()
                    for (i in 0 until plArr.length()) {
                        val plObj = plArr.optJSONObject(i) ?: continue
                        val plId = plObj.optString("playlist_id").ifBlank { plObj.optString("id") }
                        if (plId.isBlank()) continue
                        val title = plObj.optString("name").ifBlank { plObj.optString("title", "Spilleliste") }
                        val desc = plObj.optString("description", "")
                        val cover = resolveUrl(mediaBase, plObj.optString("cover_url", ""))
                        val itemsArr = plObj.optJSONArray("items") ?: JSONArray()
                        val plTracks = mutableListOf<TrackItem>()
                        for (j in 0 until itemsArr.length()) {
                            val itObj = itemsArr.optJSONObject(j) ?: continue
                            val mid = itObj.optString("media_id").ifBlank { itObj.optString("id") }
                            if (mid.isBlank()) continue
                            val tTitle = itObj.optString("title").ifBlank { "Ukjent spor" }
                            val tArtist = itObj.optString("artist").ifBlank { itObj.optString("subtitle", "Ukjent artist") }
                            val tAlbum = itObj.optString("album", "")
                            val tCover = resolveUrl(mediaBase, itObj.optString("image_url", ""))
                            plTracks.add(
                                TrackItem(
                                    id = mid,
                                    number = j + 1,
                                    title = tTitle,
                                    artist = tArtist,
                                    album = tAlbum,
                                    durationSec = (itObj.optLong("duration_ms", 0L) / 1000L).toInt().coerceAtLeast(180),
                                    qualityLabel = "FLAC • AuraCore",
                                    isLiked = mid in likedIds,
                                    artwork = paletteForKey("$tArtist|$tAlbum"),
                                    coverUrl = tCover,
                                    origin = if (mid.startsWith("amc:")) "amc" else "catalog",
                                    sourceRef = mid.removePrefix("amc:"),
                                )
                            )
                        }
                        playlists.add(AuraCorePlaylist(plId, title, desc, cover, plTracks))
                    }
                }
            }

            // 3. Tracks
            val tracks = mutableListOf<TrackItem>()
            val tracksRaw = httpGet(baseUrl, "/api/library/tracks?limit=500&offset=0&sort=added_desc", token)
                ?: return@withContext Result.failure(Exception("AuraCore svarte ikke på bibliotekforespørsel."))
            val tracksJson = JSONObject(tracksRaw)
            val trackItems = tracksJson.optJSONArray("items") ?: JSONArray()
            for (i in 0 until trackItems.length()) {
                val obj = trackItems.optJSONObject(i) ?: continue
                parseAmcTrack(mediaBase, obj, i + 1, likedIds)?.let(tracks::add)
            }

            // Enrich synced playlist tracks with real stream URLs from library tracks when matched by id
            val tracksById = tracks.associateBy { it.id }
            val enrichedPlaylists = playlists.map { pl ->
                pl.copy(
                    tracks = pl.tracks.mapIndexed { idx, t ->
                        tracksById[t.id]?.copy(number = idx + 1) ?: t
                    }
                )
            }

            // 4. Albums
            val albums = mutableListOf<AlbumItem>()
            httpGet(baseUrl, "/api/library/albums?sort=recent&limit=500", token)?.let { raw ->
                runCatching {
                    val items = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val title = obj.optString("title").ifBlank { "Uten tittel" }
                        val artist = obj.optString("artist").ifBlank { "Ukjent artist" }
                        val year = obj.optInt("year", 0).let { if (it > 0) it.toString() else "" }
                        val coverRel = obj.optString("cover_url", "")
                        val coverUrl = if (coverRel.isNotBlank()) buildCoverUrl(mediaBase, coverRel) else ""
                        albums.add(
                            AlbumItem(
                                id = "amc_alb:$id",
                                title = title,
                                artist = artist,
                                year = year.ifBlank { "FLAC" },
                                format = "FLAC • AuraCore",
                                artwork = paletteForKey("$artist|$title"),
                                coverUrl = coverUrl,
                                artistId = obj.optString("artist_id", ""),
                                trackCount = obj.optInt("track_count", 0),
                            )
                        )
                    }
                }
            }

            val updatedInfo = loadSavedInfo().copy(
                artistsCount = artistsCount.takeIf { it > 0 } ?: tracks.map { it.artist }.distinct().size,
                albumsCount = albumsCount.takeIf { it > 0 } ?: albums.size,
                tracksCount = tracksCount.takeIf { it > 0 } ?: tracks.size,
                statusMessage = if (vault.get(AuraCoreTls.KEY_TLS_PIN).isNullOrBlank()) {
                    "Tilkoblet AuraCore • ${tracks.size} spor synkronisert"
                } else {
                    "TLS-pinned HTTPS • ${tracks.size} spor synkronisert"
                },
            )
            _connectionInfo.value = updatedInfo
            Result.success(
                AuraCoreLibraryData(
                    tracks = tracks,
                    albums = albums,
                    playlists = enrichedPlaylists,
                    likedTrackIds = likedIds,
                    followedArtists = followedArtists,
                    connectionInfo = updatedInfo,
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun search(query: String): Result<List<TrackItem>> = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        if (baseUrl.isBlank() || token.isBlank() || query.isBlank()) return@withContext Result.success(emptyList())

        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val raw = httpGet(baseUrl, "/api/music/search?q=$encoded", token, readTimeoutMs = 15_000)
                ?: return@withContext Result.success(emptyList())
            val json = JSONObject(raw)
            if (json.optBoolean("superseded", false)) return@withContext Result.success(emptyList())
            val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)
            val libTracks = mutableListOf<TrackItem>()
            val tracksArr = json.optJSONObject("library")?.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracksArr.length()) {
                val obj = tracksArr.optJSONObject(i) ?: continue
                parseAmcTrack(mediaBase, obj, i + 1, emptySet())?.let(libTracks::add)
            }
            Result.success(libTracks.distinctBy { it.id })
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun syncLike(track: TrackItem, isLiked: Boolean) = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        if (baseUrl.isBlank() || token.isBlank()) return@withContext
        runCatching {
            val conn = (URI("${baseUrl.trimEnd('/')}/api/v1/sync/likes").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = if (isLiked) "POST" else "DELETE"
                connectTimeout = 5_000
                readTimeout = 5_000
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
            conn.responseCode
            conn.disconnect()
        }
        Unit
    }

    override suspend fun syncFollow(artistName: String, imageUrl: String, following: Boolean) = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        if (baseUrl.isBlank() || token.isBlank() || artistName.isBlank()) return@withContext
        runCatching {
            val conn = (URI("${baseUrl.trimEnd('/')}/api/v1/sync/likes").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = if (following) "POST" else "DELETE"
                connectTimeout = 5_000
                readTimeout = 5_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json")
                doOutput = true
            }
            val body = JSONObject()
                .put("entity_type", "artist")
                .put("entity_id", "name:${artistName.trim().lowercase()}")
            if (following) {
                body.put("title", artistName)
                body.put("image_url", imageUrl)
            }
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            conn.responseCode
            conn.disconnect()
        }
        Unit
    }

    override suspend fun unpair() = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        if (baseUrl.isNotBlank() && token.isNotBlank()) {
            runCatching {
                val conn = (URI("${baseUrl.trimEnd('/')}/api/link/me").toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 5_000
                    readTimeout = 5_000
                    setRequestProperty("Authorization", "Bearer $token")
                }
                conn.responseCode
                conn.disconnect()
            }
        }
        vault.remove(AuraCoreTls.KEY_SERVER_URL)
        vault.remove(AuraCoreTls.KEY_PLAIN_URL)
        vault.remove(AuraCoreTls.KEY_ACCESS_TOKEN)
        vault.remove(AuraCoreTls.KEY_SERVER_ID)
        vault.remove(AuraCoreTls.KEY_SERVER_NAME)
        vault.remove(AuraCoreTls.KEY_TLS_PIN)
        _connectionInfo.value = loadSavedInfo()
    }

    private fun parseAmcTrack(
        mediaBase: String,
        item: JSONObject,
        number: Int,
        likedIds: Set<String>,
    ): TrackItem? {
        val rawId = item.optString("id").takeIf { it.isNotBlank() } ?: return null
        val fullId = "amc:$rawId"
        val title = item.optString("title").ifBlank { "Uten tittel" }
        val artist = item.optString("artist").ifBlank { "Ukjent artist" }
        val album = item.optString("album", "")
        val coverRel = item.optString("cover_url", "")
        val coverUrl = if (coverRel.isNotBlank()) buildCoverUrl(mediaBase, coverRel) else ""
        val streamRel = item.optString("stream_url", "")
        val streamUrl = resolveUrl(mediaBase, streamRel)
        val durationMs = item.optLong("duration_ms", 0L)
        val format = item.optString("format", "").uppercase().ifBlank { "FLAC" }
        val bitrate = item.optInt("bitrate", 0)
        val sampleRate = item.optInt("sample_rate", 0)
        val quality = buildList {
            add(format)
            if (sampleRate > 0) add("${sampleRate / 1000} kHz")
            if (bitrate > 0) add("${bitrate / 1000} kbps")
        }.joinToString(" • ").ifBlank { "FLAC • AuraCore" }

        return TrackItem(
            id = fullId,
            number = item.optInt("track_number", number).takeIf { it > 0 } ?: number,
            title = title,
            artist = artist,
            album = album,
            durationSec = (durationMs / 1000L).toInt().coerceAtLeast(1),
            qualityLabel = quality,
            isLiked = fullId in likedIds || rawId in likedIds,
            artwork = paletteForKey("$artist|$album"),
            coverUrl = coverUrl,
            streamUrl = streamUrl,
            origin = "amc",
            sourceRef = rawId,
        )
    }

    private fun buildCoverUrl(base: String, rel: String): String {
        val resolved = resolveUrl(base, rel)
        if (resolved.isBlank()) return ""
        return if ('?' in resolved) "$resolved&size=512" else "$resolved?size=512"
    }

    private fun resolveUrl(base: String, rel: String): String {
        val trimmed = rel.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return "${base.trimEnd('/')}/${trimmed.trimStart('/')}"
    }

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }

    private fun httpGet(baseUrl: String, path: String, token: String, readTimeoutMs: Int = 8_000): String? = runCatching {
        val conn = (URI("${baseUrl.trimEnd('/')}$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    companion object {
        private const val DISCOVERY_PORT = 47132
    }
}
