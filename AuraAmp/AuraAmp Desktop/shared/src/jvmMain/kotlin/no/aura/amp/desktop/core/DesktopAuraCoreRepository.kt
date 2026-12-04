package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.cortex.AuraFollowedArtistWire
import no.aura.cortex.AuraGuard
import no.aura.cortex.AuraPlaylistReference
import no.aura.cortex.AuraProfileBundle
import no.aura.cortex.AuraTrackReference
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder

/**
 * Desktop port of AuraAmp Android's AmcManager + AuraSyncManager + AuraMusicEngine client:
 *  - UDP LAN server discovery (`AURA-DISCOVER|1` on port 47132)
 *  - 6-digit pairing via `POST /api/link/claim` with automatic TLS-pinned HTTPS upgrade (`AuraCoreTls`)
 *  - AuraMusicEngine status (`/api/music/status`), live SSE events (`/api/events`), FLAC streams, albums & search
 *  - Bidirectional AuraSync (`/api/v1/sync/state`, `/likes`, `/playlists`, `/items`, `/progress`)
 *  - Shared AuraBox / AuraCore profiles (`/api/v1/profiles`)
 */
class DesktopAuraCoreRepository(
    private val vault: AuraGuard.SecureStorage = DesktopStorage.vault("auracore"),
) : AuraCoreRepository {

    private val _connectionInfo = MutableStateFlow(loadSavedInfo())
    override val connectionInfo: StateFlow<AuraCoreConnectionInfo> = _connectionInfo.asStateFlow()

    private val _syncSnapshot = MutableStateFlow(AuraSyncSnapshot())
    override val syncSnapshot: StateFlow<AuraSyncSnapshot> = _syncSnapshot.asStateFlow()

    @Volatile private var activeSyncProfileId: String = "p_admin"

    override fun setActiveProfileId(profileId: String) {
        activeSyncProfileId = canonicalProfileId(profileId)
    }

    private fun canonicalProfileId(raw: String): String {
        val t = raw.trim()
        return if (t.isBlank() || t == "main" || t == "default") "p_admin" else t
    }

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
                "Ikke tilkoblet AuraCore / AuraMusicEngine"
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
            val targets = buildList {
                runCatching {
                    NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().forEach { ni ->
                        if (ni.isUp && !ni.isLoopback) {
                            ni.interfaceAddresses.forEach { ia ->
                                val bcast = ia.broadcast
                                if (bcast is Inet4Address) add(bcast)
                            }
                        }
                    }
                }
                add(InetAddress.getByName("255.255.255.255"))
            }.distinctBy { it.hostAddress }
            targets.forEach { addr ->
                runCatching { socket.send(DatagramPacket(probe, probe.size, addr, DISCOVERY_PORT)) }
            }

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

            var twin = AuraCoreTls.encryptedTwin(normalizedInput)
            twin?.let { AuraCoreTls.trust(it.pin) }
            var cleanUrl = twin?.url ?: normalizedInput

            val body = JSONObject().apply {
                put("code", cleanCode)
                put("device_id", "auraamp_" + (System.currentTimeMillis() % 1000000))
                put("name", deviceName.ifBlank { DesktopStorage.deviceName })
                put("type", "DESKTOP")
            }

            fun postClaim(base: String, path: String): Pair<Int, String> {
                val conn = (URI("$base$path").toURL().openConnection() as HttpURLConnection).apply {
                    AuraCoreTls.applyTo(this)
                    requestMethod = "POST"
                    connectTimeout = 8_000
                    readTimeout = 8_000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Accept", "application/json")
                    doOutput = true
                    outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                }
                val rc = conn.responseCode
                val text = runCatching {
                    (if (rc in 200..299) conn.inputStream else conn.errorStream)
                        ?.bufferedReader()?.use { it.readText() }.orEmpty()
                }.getOrDefault("")
                conn.disconnect()
                return rc to text
            }

            var (responseCode, responseText) = runCatching {
                postClaim(cleanUrl, "/api/v1/link/claim")
            }.getOrElse {
                // If TLS twin port wasn't reachable, fall back cleanly to plain HTTP input
                if (cleanUrl != normalizedInput) {
                    cleanUrl = normalizedInput
                    twin = null
                    postClaim(cleanUrl, "/api/v1/link/claim")
                } else {
                    throw it
                }
            }
            if (responseCode == 404) {
                val fallback = postClaim(cleanUrl, "/api/link/claim")
                responseCode = fallback.first
                responseText = fallback.second
            }
            // Handle 426 tls_required by extracting the TLS twin from the response and retrying over pinned HTTPS
            if (responseCode == 426) {
                val tlsObj = runCatching { JSONObject(responseText).optJSONObject("tls") }.getOrNull()
                val pin = tlsObj?.optString("pin")?.takeIf(AuraCoreTls::validPin)
                val port = tlsObj?.optInt("port")?.takeIf { it in 1..65535 }
                val host = runCatching { URI(normalizedInput).host }.getOrNull()
                if (pin != null && port != null && !host.isNullOrBlank()) {
                    val literal = if (':' in host && !host.startsWith("[")) "[$host]" else host
                    twin = AuraCoreTls.Encrypted("https://$literal:$port", pin, "")
                    AuraCoreTls.trust(pin)
                    cleanUrl = twin!!.url
                    val retry = postClaim(cleanUrl, "/api/v1/link/claim")
                    responseCode = retry.first
                    responseText = retry.second
                }
            }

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

            // 1. AuraMusicEngine capabilities (/api/music/status)
            val musicEngineStatus = httpGet(baseUrl, "/api/music/status", token)?.let { raw ->
                runCatching {
                    val obj = JSONObject(raw)
                    AuraMusicEngineStatus(
                        available = true,
                        discover = obj.optBoolean("discover", false),
                        sources = obj.optBoolean("sources", false),
                        download = obj.optBoolean("download", false),
                        service = obj.optString("service", "AuraMusicEngine"),
                    )
                }.getOrNull()
            } ?: AuraMusicEngineStatus(available = true, service = "AuraMusicEngine")

            // 2. Library summary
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

            // 3. Resolve granted profile via /api/v1/link/me + AuraSync unified state (with X-Profile-ID + 409 redirect!)
            httpGet(baseUrl, "/api/v1/link/me", token)?.let { meRaw ->
                runCatching {
                    val root = JSONObject(meRaw)
                    val dev = root.optJSONObject("device") ?: root
                    val granted = dev.optJSONArray("sync_profiles")
                    if (granted != null && granted.length() > 0) {
                        val ids = (0 until granted.length()).mapNotNull { i ->
                            granted.optString(i).takeIf { it.isNotBlank() }?.let(::canonicalProfileId)
                        }
                        if (ids.isNotEmpty() && activeSyncProfileId !in ids) {
                            activeSyncProfileId = ids.first()
                        }
                    }
                }
            }

            val likedIds = mutableSetOf<String>()
            val likedTracks = mutableListOf<TrackItem>()
            val followedArtists = mutableListOf<FollowedArtist>()
            val playlists = mutableListOf<AuraCorePlaylist>()
            var syncActive = false

            var stateResult = httpGetStatus(baseUrl, "/api/v1/sync/state", token, profileId = activeSyncProfileId)
            if (stateResult.first == 409 && stateResult.second.isNotBlank()) {
                val canonical = runCatching { JSONObject(stateResult.second).optString("canonical_profile_id") }.getOrNull()
                if (!canonical.isNullOrBlank()) {
                    activeSyncProfileId = canonicalProfileId(canonical)
                    stateResult = httpGetStatus(baseUrl, "/api/v1/sync/state", token, profileId = activeSyncProfileId)
                }
            }
            if (stateResult.first !in 200..299 && activeSyncProfileId != "p_admin") {
                activeSyncProfileId = "p_admin"
                stateResult = httpGetStatus(baseUrl, "/api/v1/sync/state", token, profileId = activeSyncProfileId)
            }
            stateResult.second.takeIf { stateResult.first in 200..299 && it.isNotBlank() }?.let { raw ->
                runCatching {
                    syncActive = true
                    val root = JSONObject(raw)
                    val likesObj = root.optJSONObject("likes")
                    val likedArr = likesObj?.optJSONArray("tracks") ?: JSONArray()
                    for (i in 0 until likedArr.length()) {
                        val item = likedArr.optJSONObject(i) ?: continue
                        val id = item.optString("entity_id").ifBlank { item.optString("id") }
                        if (id.isBlank()) continue
                        likedIds.add(id)
                        val title = item.optString("title").ifBlank { "Ukjent spor" }
                        val artist = item.optString("artist").ifBlank { item.optString("subtitle", "Ukjent artist") }
                        val album = item.optString("album", "")
                        val cover = buildCoverUrl(mediaBase, item.optString("image_url").ifBlank { item.optString("cover", "") })
                        likedTracks.add(
                            TrackItem(
                                id = id,
                                number = i + 1,
                                title = title,
                                artist = artist,
                                album = album,
                                durationSec = (item.optLong("duration_ms", 0L) / 1000L).toInt().coerceAtLeast(180),
                                qualityLabel = "AuraSync • Likte spor",
                                isLiked = true,
                                artwork = paletteForKey("$artist|$album"),
                                coverUrl = cover,
                                origin = if (id.startsWith("amc:")) "amc" else if (id.startsWith("deezer:")) "deezer" else "catalog",
                                sourceRef = id.removePrefix("amc:").removePrefix("deezer:"),
                            )
                        )
                    }
                    val artistArr = likesObj?.optJSONArray("artists") ?: JSONArray()
                    for (i in 0 until artistArr.length()) {
                        val item = artistArr.optJSONObject(i) ?: continue
                        val eid = item.optString("entity_id")
                        val name = item.optString("title").ifBlank { eid.removePrefix("name:") }
                        if (name.isBlank()) continue
                        followedArtists.add(
                            FollowedArtist(
                                name = name,
                                imageUrl = resolveUrl(mediaBase, item.optString("image_url", "")),
                                artistId = if (eid.startsWith("name:")) "" else eid,
                            )
                        )
                    }
                    val plArr = root.optJSONArray("playlists") ?: JSONArray()
                    for (i in 0 until plArr.length()) {
                        val plObj = plArr.optJSONObject(i) ?: continue
                        val kind = plObj.optString("kind", "music")
                        if (kind.equals("video", ignoreCase = true)) continue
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
                            val tCover = buildCoverUrl(mediaBase, itObj.optString("image_url").ifBlank { itObj.optString("cover", "") })
                            plTracks.add(
                                TrackItem(
                                    id = mid,
                                    number = j + 1,
                                    title = tTitle,
                                    artist = tArtist,
                                    album = tAlbum,
                                    durationSec = (itObj.optLong("duration_ms", 0L) / 1000L).toInt().coerceAtLeast(180),
                                    qualityLabel = "AuraSync • Spilleliste",
                                    isLiked = mid in likedIds,
                                    artwork = paletteForKey("$tArtist|$tAlbum"),
                                    coverUrl = tCover,
                                    origin = if (mid.startsWith("amc:")) "amc" else if (mid.startsWith("deezer:")) "deezer" else "catalog",
                                    sourceRef = mid.removePrefix("amc:").removePrefix("deezer:"),
                                )
                            )
                        }
                        playlists.add(AuraCorePlaylist(plId, title, desc, cover, plTracks))
                    }
                }
            }

            // 4. Shared AuraBox / AuraCore profiles (/api/v1/profiles)
            val remoteProfiles = mutableListOf<UserProfile>()
            httpGet(baseUrl, "/api/v1/profiles", token)?.let { raw ->
                runCatching {
                    val arr = if (raw.trimStart().startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("profiles") ?: JSONArray()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val pid = obj.optString("profile_id").ifBlank { obj.optString("id") }
                        val pname = obj.optString("name").ifBlank { continue }
                        val localId = if (pid in setOf("p_admin", "main", "default")) "main" else pid.ifBlank { "prof_$i" }
                        val avatarRaw = obj.optString("avatar", "")
                        val parsedAvatarIdx = avatarRaw.filter { it.isDigit() }.toIntOrNull()
                            ?: obj.optInt("avatar", obj.optInt("avatar_index", 0))
                        remoteProfiles.add(
                            UserProfile(
                                id = localId,
                                name = pname,
                                avatarIndex = parsedAvatarIdx.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
                                customPhotoBase64 = obj.optString("photo", "").takeIf { it.isNotBlank() },
                                isKids = obj.optBoolean("child", obj.optBoolean("is_kids", false)),
                            )
                        )
                    }
                }
            }

            // 5. AuraMusicEngine library tracks (non-fatal if AuraMusicEngine is empty/disabled — never discard AuraSync!)
            val tracks = mutableListOf<TrackItem>()
            var offset = 0
            val pageSize = 500
            val maxTracks = 2500
            while (offset < maxTracks) {
                val tracksRaw = httpGet(baseUrl, "/api/library/tracks?limit=$pageSize&offset=$offset&sort=added_desc", token)
                    ?: break
                val tracksJson = runCatching { JSONObject(tracksRaw) }.getOrNull() ?: break
                val trackItems = tracksJson.optJSONArray("items") ?: JSONArray()
                if (trackItems.length() == 0) break
                for (i in 0 until trackItems.length()) {
                    val obj = trackItems.optJSONObject(i) ?: continue
                    parseAmcTrack(mediaBase, obj, tracks.size + 1, likedIds)?.let(tracks::add)
                }
                if (trackItems.length() < pageSize) break
                offset += pageSize
            }

            val tracksById = tracks.associateBy { it.id }
            val tracksByRawId = tracks.associateBy { it.id.removePrefix("amc:") }
            fun normKey(title: String, artist: String): String =
                "${title.trim().lowercase()}|${artist.substringBefore(",").trim().lowercase()}"
            val tracksByTitleArtist = tracks.associateBy { normKey(it.title, it.artist) }
            fun findLibraryMatch(t: TrackItem): TrackItem? =
                tracksById[t.id]
                    ?: tracksByRawId[t.id.removePrefix("amc:")]
                    ?: tracksByRawId[t.sourceRef]
                    ?: tracksByTitleArtist[normKey(t.title, t.artist)]

            val enrichedPlaylists = playlists.map { pl ->
                pl.copy(
                    tracks = pl.tracks.mapIndexed { idx, t ->
                        val matched = findLibraryMatch(t)
                        matched?.copy(number = idx + 1) ?: t
                    }
                )
            }
            val enrichedLikes = likedTracks.mapIndexed { idx, t ->
                val matched = findLibraryMatch(t)
                matched?.copy(number = idx + 1, isLiked = true) ?: t
            }

            // 6. Albums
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
                                format = "FLAC • AuraMusicEngine",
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
                musicEngine = musicEngineStatus,
                statusMessage = if (vault.get(AuraCoreTls.KEY_TLS_PIN).isNullOrBlank()) {
                    "AuraMusicEngine aktiv • ${tracks.size} spor"
                } else {
                    "AuraMusicEngine (TLS-pinned) • ${tracks.size} spor"
                },
            )
            _connectionInfo.value = updatedInfo
            _syncSnapshot.value = AuraSyncSnapshot(
                active = syncActive,
                lastSyncedMs = System.currentTimeMillis(),
                likesCount = likedIds.size,
                playlistsCount = enrichedPlaylists.size,
                followedCount = followedArtists.size,
                statusMessage = if (syncActive) {
                    "AuraSync aktiv • ${likedIds.size} likte, ${enrichedPlaylists.size} spillelister, ${followedArtists.size} fulgte artister"
                } else {
                    "AuraCore tilkoblet (AuraSync ikke rapportert)"
                },
            )

            // 7. AuraMediaEngine Music Videos (/api/v1/media/music-videos) — optional, tab appears only when non-empty
            val musicVideos = mutableListOf<MusicVideoItem>()
            httpGet(baseUrl, "/api/v1/media/music-videos?limit=200&offset=0", token)?.let { raw ->
                runCatching {
                    val items = JSONObject(raw).optJSONArray("items") ?: JSONArray()
                    for (i in 0 until items.length()) {
                        val obj = items.optJSONObject(i) ?: continue
                        val vid = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                        val vTitle = obj.optString("title").ifBlank { "Musikkvideo" }
                        val vArtist = obj.optString("artist").ifBlank { "AuraMediaEngine" }
                        val vQuality = obj.optString("quality", "").ifBlank {
                            val h = obj.optInt("height", 0)
                            when {
                                h >= 2000 -> "4K"
                                h >= 1000 -> "1080p"
                                h >= 700 -> "720p"
                                else -> obj.optString("container", "VIDEO").uppercase()
                            }
                        }
                        val streamRel = obj.optString("stream_url", "").ifBlank { "/api/v1/media/stream/$vid" }
                        val rawStream = resolveUrl(mediaBase, streamRel)
                        val proxiedStream = if (rawStream.isNotBlank()) AuraStreamProxy.proxyAuraCoreStream(rawStream, token) else ""
                        val posterRel = obj.optString("poster_url", "")
                        val posterUrl = if (posterRel.isNotBlank()) {
                            val rawPoster = resolveUrl(mediaBase, posterRel)
                            if (rawPoster.isNotBlank()) AuraStreamProxy.proxyAuraCoreStream(rawPoster, token) else ""
                        } else ""
                        musicVideos.add(
                            MusicVideoItem(
                                id = vid,
                                title = vTitle,
                                artist = vArtist,
                                quality = vQuality,
                                durationSec = (obj.optLong("duration_ms", 0L) / 1000L).toInt().coerceAtLeast(0),
                                width = obj.optInt("width", 0),
                                height = obj.optInt("height", 0),
                                container = obj.optString("container", "mp4"),
                                posterUrl = posterUrl,
                                streamUrl = proxiedStream,
                                artwork = paletteForKey("$vArtist|$vTitle"),
                            )
                        )
                    }
                }
            }

            Result.success(
                AuraCoreLibraryData(
                    tracks = tracks,
                    albums = albums,
                    playlists = enrichedPlaylists,
                    likedTracks = enrichedLikes,
                    likedTrackIds = likedIds,
                    followedArtists = followedArtists,
                    remoteProfiles = remoteProfiles,
                    musicVideos = musicVideos,
                    connectionInfo = updatedInfo,
                )
            )
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override fun isLiveProxyUrl(url: String): Boolean = AuraStreamProxy.isActiveProxyUrl(url)

    override suspend fun resolveTrackStreamUrl(track: TrackItem): String = withContext(Dispatchers.IO) {
        if (AuraStreamProxy.isActiveProxyUrl(track.streamUrl)) return@withContext track.streamUrl
        val (baseUrl, token) = activeCredentials() ?: return@withContext ""
        val plainUrl = vault.get(AuraCoreTls.KEY_PLAIN_URL)
        val mediaBase = AuraCoreTls.mediaBase(plainUrl, baseUrl)
        vault.get(AuraCoreTls.KEY_TLS_PIN)?.takeIf { it.isNotBlank() }?.let { AuraCoreTls.trust(it) }

        val isExplicitAmc = track.origin.equals("amc", ignoreCase = true) || track.id.startsWith("amc:")
        val rawId = track.sourceRef.ifBlank { track.id.removePrefix("amc:") }
        val nonStaleStream = track.streamUrl.takeUnless { it.startsWith("http://127.0.0.1:") }.orEmpty()
        val upstream = when {
            nonStaleStream.isNotBlank() -> resolveUrl(mediaBase, nonStaleStream)
            isExplicitAmc && rawId.isNotBlank() -> "${mediaBase.trimEnd('/')}/api/library/stream/$rawId"
            else -> {
                val q = "${track.artist.substringBefore(",").trim()} ${track.title.trim()}".trim()
                val found = if (q.isNotBlank()) search(q).getOrDefault(emptyList()) else emptyList()
                val exact = found.firstOrNull {
                    it.title.equals(track.title, ignoreCase = true) &&
                        it.artist.substringBefore(",").trim().equals(track.artist.substringBefore(",").trim(), ignoreCase = true)
                } ?: found.firstOrNull { it.title.equals(track.title, ignoreCase = true) }
                return@withContext exact?.streamUrl.orEmpty()
            }
        }
        AuraStreamProxy.proxyAuraCoreStream(upstream, token)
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
        val (baseUrl, token) = activeCredentials() ?: return@withContext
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
        if (httpSend(baseUrl, "/api/v1/sync/likes", if (isLiked) "POST" else "DELETE", token, body)) {
            val cur = _syncSnapshot.value
            _syncSnapshot.value = cur.copy(
                active = true,
                lastSyncedMs = System.currentTimeMillis(),
                likesCount = (cur.likesCount + if (isLiked) 1 else -1).coerceAtLeast(0),
            )
        }
    }

    override suspend fun syncFollow(artist: FollowedArtist, following: Boolean) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        if (artist.name.isBlank()) return@withContext
        val entityId = artist.artistId.takeIf { it.isNotBlank() } ?: "name:${artist.name.trim().lowercase()}"
        val body = JSONObject()
            .put("entity_type", "artist")
            .put("entity_id", entityId)
        if (following) {
            body.put("title", artist.name)
            body.put("image_url", artist.imageUrl)
        }
        if (httpSend(baseUrl, "/api/v1/sync/likes", if (following) "POST" else "DELETE", token, body)) {
            val cur = _syncSnapshot.value
            _syncSnapshot.value = cur.copy(
                active = true,
                lastSyncedMs = System.currentTimeMillis(),
                followedCount = (cur.followedCount + if (following) 1 else -1).coerceAtLeast(0),
            )
        }
    }

    override suspend fun syncPlaylist(playlist: UserPlaylist, isDelete: Boolean) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val path = if (isDelete) "/api/v1/sync/playlists/${URLEncoder.encode(playlist.id, "UTF-8")}" else "/api/v1/sync/playlists"
        val body = if (isDelete) null else JSONObject().apply {
            put("playlist_id", playlist.id)
            put("name", playlist.name)
            put("title", playlist.name)
            put("description", playlist.description)
            put("kind", "music")
            put("cover_url", playlist.tracks.firstOrNull()?.coverUrl.orEmpty())
        }
        if (httpSend(baseUrl, path, if (isDelete) "DELETE" else "POST", token, body)) {
            val cur = _syncSnapshot.value
            _syncSnapshot.value = cur.copy(active = true, lastSyncedMs = System.currentTimeMillis())
        }
    }

    override suspend fun syncPlaylistItem(playlistId: String, track: TrackItem, isDelete: Boolean) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val encPl = URLEncoder.encode(playlistId, "UTF-8")
        val path = if (isDelete) {
            "/api/v1/sync/playlists/$encPl/items/${URLEncoder.encode(track.id, "UTF-8")}"
        } else {
            "/api/v1/sync/playlists/$encPl/items"
        }
        val body = if (isDelete) null else JSONObject().apply {
            put("item_id", track.id)
            put("media_id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            put("subtitle", track.artist)
            put("album", track.album)
            put("image_url", track.coverUrl)
        }
        httpSend(baseUrl, path, if (isDelete) "DELETE" else "POST", token, body)
    }

    override suspend fun syncProgress(track: TrackItem, positionMs: Long, durationMs: Long, playing: Boolean) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val body = JSONObject().apply {
            put("media_id", track.id)
            put("media_type", "music")
            put("title", track.title)
            put("subtitle", track.artist)
            put("position_ms", positionMs.coerceAtLeast(0L))
            put("duration_ms", durationMs.coerceAtLeast(0L))
            put("status", if (playing) "PLAYING" else "PAUSED")
            put("poster_url", track.coverUrl)
        }
        httpSend(baseUrl, "/api/v1/sync/progress", "POST", token, body)
    }

    override suspend fun syncProfile(profile: UserProfile) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val remoteId = if (profile.id == "main") "p_admin" else profile.id
        val body = JSONObject().apply {
            put("profile_id", remoteId)
            put("name", profile.name)
            put("avatar", profile.avatarIndex)
            put("child", profile.isKids)
            profile.customPhotoBase64?.let { put("photo", it) }
        }
        httpSend(baseUrl, "/api/v1/profiles", "POST", token, body)
    }

    override suspend fun pushProfileBundle(bundle: AuraProfileBundle): Boolean = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext false
        activeSyncProfileId = bundle.canonicalProfileId
        val json = JSONObject().apply {
            put("bundle", mapToJsonObject(bundle.toWire()))
        }
        httpSend(baseUrl, "/api/v1/sync/bundle", "PUT", token, json)
    }

    override suspend fun pullProfileBundle(profileId: String): AuraProfileBundle? = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext null
        val pid = canonicalProfileId(profileId)
        val (code, raw) = httpGetStatus(baseUrl, "/api/v1/sync/bundle", token, profileId = pid)
        if (code !in 200..299 || raw.isBlank()) return@withContext null
        runCatching {
            val root = JSONObject(raw)
            val bundleObj = root.optJSONObject("bundle") ?: return@runCatching null
            AuraProfileBundle.fromWire(jsonObjectToMap(bundleObj))
        }.getOrNull()
    }

    private fun mapToJsonObject(map: Map<*, *>): JSONObject {
        val obj = JSONObject()
        map.forEach { (k, v) ->
            val key = k?.toString() ?: return@forEach
            when (v) {
                null -> Unit
                is Map<*, *> -> obj.put(key, mapToJsonObject(v))
                is List<*> -> obj.put(key, listToJsonArray(v))
                else -> obj.put(key, v)
            }
        }
        return obj
    }

    private fun listToJsonArray(list: List<*>): JSONArray {
        val arr = JSONArray()
        list.forEach { item ->
            when (item) {
                null -> Unit
                is Map<*, *> -> arr.put(mapToJsonObject(item))
                is List<*> -> arr.put(listToJsonArray(item))
                else -> arr.put(item)
            }
        }
        return arr
    }

    private fun jsonObjectToMap(obj: JSONObject): Map<String, Any?> {
        val out = linkedMapOf<String, Any?>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val v = obj.opt(k)
            out[k] = when (v) {
                JSONObject.NULL, null -> null
                is JSONObject -> jsonObjectToMap(v)
                is JSONArray -> jsonArrayToList(v)
                else -> v
            }
        }
        return out
    }

    private fun jsonArrayToList(arr: JSONArray): List<Any?> =
        (0 until arr.length()).map { idx ->
            when (val v = arr.opt(idx)) {
                JSONObject.NULL, null -> null
                is JSONObject -> jsonObjectToMap(v)
                is JSONArray -> jsonArrayToList(v)
                else -> v
            }
        }

    /** Connects to AuraCore AuraSync SSE (`/api/v1/sync/stream`) and library SSE (`/api/events`) for realtime updates. */
    override suspend fun observeEvents(onLibraryUpdated: () -> Unit) = withContext(Dispatchers.IO) {
        val (baseUrl, token) = activeCredentials() ?: return@withContext
        val syncJob = launch {
            while (isActive) {
                var conn: HttpURLConnection? = null
                try {
                    conn = (URI("${baseUrl.trimEnd('/')}/api/v1/sync/stream").toURL().openConnection() as HttpURLConnection).apply {
                        AuraCoreTls.applyTo(this)
                        requestMethod = "GET"
                        connectTimeout = 8_000
                        readTimeout = 0
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("X-Profile-ID", activeSyncProfileId)
                        setRequestProperty("Accept", "text/event-stream")
                    }
                    if (conn.responseCode in 200..299) {
                        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                        var currentEvent = ""
                        while (currentCoroutineContext().isActive) {
                            val line = reader.readLine() ?: break
                            when {
                                line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                                line.startsWith("data:") && currentEvent != "ping" -> {
                                    // Any realtime sync event (bundle, like, playlist, follow, etc.) triggers refresh
                                    if (currentEvent.isBlank() || currentEvent == "sync" || currentEvent == "bundle" || currentEvent == "event") {
                                        onLibraryUpdated()
                                    }
                                }
                                line.isBlank() -> currentEvent = ""
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { conn?.disconnect() }
                }
                delay(5_000L)
            }
        }
        var conn: HttpURLConnection? = null
        try {
            conn = (URI("${baseUrl.trimEnd('/')}/api/events").toURL().openConnection() as HttpURLConnection).apply {
                AuraCoreTls.applyTo(this)
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 0
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Accept", "text/event-stream")
            }
            if (conn.responseCode !in 200..299) {
                syncJob.join()
                return@withContext
            }
            val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
            var currentEvent = ""
            while (currentCoroutineContext().isActive) {
                val line = reader.readLine() ?: break
                when {
                    line.startsWith("event:") -> currentEvent = line.removePrefix("event:").trim()
                    line.isBlank() -> {
                        if (currentEvent == "library") {
                            onLibraryUpdated()
                        }
                        currentEvent = ""
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            runCatching { conn?.disconnect() }
            syncJob.cancel()
        }
    }

    override suspend fun unpair() = withContext(Dispatchers.IO) {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        if (baseUrl.isNotBlank() && token.isNotBlank()) {
            runCatching {
                val conn = (URI("${baseUrl.trimEnd('/')}/api/link/me").toURL().openConnection() as HttpURLConnection).apply {
                    AuraCoreTls.applyTo(this)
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
        _syncSnapshot.value = AuraSyncSnapshot()
    }

    private fun activeCredentials(): Pair<String, String>? {
        val baseUrl = vault.get(AuraCoreTls.KEY_SERVER_URL).orEmpty()
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        return if (baseUrl.isNotBlank() && token.isNotBlank()) baseUrl to token else null
    }

    private fun httpSend(baseUrl: String, path: String, method: String, token: String, body: JSONObject?): Boolean = runCatching {
        val conn = (URI("${baseUrl.trimEnd('/')}$path").toURL().openConnection() as HttpURLConnection).apply {
            AuraCoreTls.applyTo(this)
            requestMethod = method
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", activeSyncProfileId)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            if (body != null) doOutput = true
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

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
        val streamRel = item.optString("stream_url", "").ifBlank { "/api/library/stream/$rawId" }
        val rawStreamUrl = resolveUrl(mediaBase, streamRel)
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        // Route AuraMusicEngine audio through AuraStreamProxy so libVLC gets Range-206 HTTP with Bearer auth & pinned TLS!
        val streamUrl = if (rawStreamUrl.isNotBlank()) {
            AuraStreamProxy.proxyAuraCoreStream(rawStreamUrl, token)
        } else {
            ""
        }
        val durationMs = item.optLong("duration_ms", 0L)
        val format = item.optString("format", "").uppercase().ifBlank { "FLAC" }
        val bitrate = item.optInt("bitrate", 0)
        val sampleRate = item.optInt("sample_rate", 0)
        val quality = buildList {
            add(format)
            if (sampleRate > 0) add("${sampleRate / 1000} kHz")
            if (bitrate > 0) add("${bitrate / 1000} kbps")
        }.joinToString(" • ").ifBlank { "FLAC • AuraMusicEngine" }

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
        val sized = if ('?' in resolved) "$resolved&size=512" else "$resolved?size=512"
        val token = vault.get(AuraCoreTls.KEY_ACCESS_TOKEN).orEmpty()
        val isOwnServer = sized.startsWith(base.trimEnd('/'), ignoreCase = true) ||
            sized.contains("/api/library/", ignoreCase = true)
        return if (isOwnServer && token.isNotBlank()) {
            AuraStreamProxy.proxyAuraCoreStream(sized, token)
        } else {
            sized
        }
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
        val withScheme = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
        val uri = runCatching { URI(withScheme) }.getOrNull()
        val host = uri?.host.orEmpty()
        return if (uri != null && uri.port == -1 && host.isNotBlank() && !withScheme.startsWith("https://")) {
            "http://$host:8989"
        } else {
            withScheme
        }
    }

    private fun httpGetStatus(
        baseUrl: String,
        path: String,
        token: String,
        readTimeoutMs: Int = 8_000,
        profileId: String? = null,
    ): Pair<Int, String> = runCatching {
        val conn = (URI("${baseUrl.trimEnd('/')}$path").toURL().openConnection() as HttpURLConnection).apply {
            AuraCoreTls.applyTo(this)
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            if (!profileId.isNullOrBlank()) setRequestProperty("X-Profile-ID", profileId)
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to body
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(0 to "")

    private fun httpGet(baseUrl: String, path: String, token: String, readTimeoutMs: Int = 8_000): String? {
        val (code, body) = httpGetStatus(baseUrl, path, token, readTimeoutMs, profileId = activeSyncProfileId)
        return if (code in 200..299) body else null
    }

    companion object {
        private const val DISCOVERY_PORT = 47132
    }
}
