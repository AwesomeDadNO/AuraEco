package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.connect.storage.SecureStorage
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Desktop port of AuraAmp's Media Server integrations (Plex, Jellyfin, and Emby),
 * keeping each server's credentials isolated in [FileSecureStorage].
 */
class DesktopMediaServersGateway(
    private val vault: SecureStorage = DesktopStorage.vault("media_servers"),
) : MediaServersGateway {

    private val _plexStatus = MutableStateFlow(loadStatus(MediaServerKind.PLEX))
    override val plexStatus: StateFlow<MediaServerStatus> = _plexStatus.asStateFlow()

    private val _jellyfinStatus = MutableStateFlow(loadStatus(MediaServerKind.JELLYFIN))
    override val jellyfinStatus: StateFlow<MediaServerStatus> = _jellyfinStatus.asStateFlow()

    private val _embyStatus = MutableStateFlow(loadStatus(MediaServerKind.EMBY))
    override val embyStatus: StateFlow<MediaServerStatus> = _embyStatus.asStateFlow()

    private val _allTracks = MutableStateFlow<List<TrackItem>>(emptyList())
    override val allTracks: StateFlow<List<TrackItem>> = _allTracks.asStateFlow()

    private val tracksByKind = LinkedHashMap<MediaServerKind, List<TrackItem>>()

    private fun loadStatus(kind: MediaServerKind): MediaServerStatus {
        val prefix = kind.name.lowercase()
        val token = vault.get("$prefix.token").orEmpty()
        val url = vault.get("$prefix.url").orEmpty()
        val user = vault.get("$prefix.user").orEmpty()
        val connected = token.isNotBlank() && (kind == MediaServerKind.PLEX || url.isNotBlank())
        return MediaServerStatus(
            kind = kind,
            connected = connected,
            serverUrl = url,
            userName = user,
            statusMessage = if (connected) "Tilkoblet ${kind.label}${if (user.isNotBlank()) " ($user)" else ""}" else "Ikke tilkoblet",
        )
    }

    override suspend fun startPlexPin(): Result<PlexPinState> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URI("https://plex.tv/pins.json").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Plex-Product", "AURA AMP Desktop")
                setRequestProperty("X-Plex-Client-Identifier", PLEX_CLIENT_ID)
            }
            try {
                if (conn.responseCode !in 200..299) error("Plex svarte med HTTP ${conn.responseCode}")
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val pinObj = root.optJSONObject("pin") ?: root
                val id = pinObj.optLong("id", 0L)
                val code = pinObj.optString("code", "").uppercase()
                if (id <= 0L || code.isBlank()) error("Plex returnerte ingen PIN-kode.")
                PlexPinState(id, code)
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun pollPlexPin(pinId: Long): Result<MediaServerStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URI("https://plex.tv/pins/$pinId.json").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8_000
                readTimeout = 8_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("X-Plex-Client-Identifier", PLEX_CLIENT_ID)
            }
            val token = try {
                if (conn.responseCode !in 200..299) error("Plex svarte med HTTP ${conn.responseCode}")
                val root = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val pinObj = root.optJSONObject("pin") ?: root
                pinObj.optString("auth_token", "").ifBlank { pinObj.optString("authToken", "") }
            } finally {
                conn.disconnect()
            }
            if (token.isBlank() || token == "null") error("Venter på godkjenning på plex.tv/link…")

            vault.put("plex.token", token)
            vault.put("plex.user", "Plex")
            val tracks = fetchPlexTracks(token)
            tracksByKind[MediaServerKind.PLEX] = tracks
            rebuildTracks()
            val status = MediaServerStatus(
                kind = MediaServerKind.PLEX,
                connected = true,
                serverUrl = "plex.tv",
                userName = "Plex",
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Plex • ${tracks.size} lydspor",
            )
            _plexStatus.value = status
            status
        }
    }

    override suspend fun connectJellyfin(
        baseUrl: String,
        username: String,
        password: String,
    ): Result<MediaServerStatus> = withContext(Dispatchers.IO) {
        val cleanUrl = normalizeUrl(baseUrl)
        if (cleanUrl.isBlank() || username.isBlank()) {
            return@withContext Result.failure(Exception("Oppgi både Jellyfin-adresse og brukernavn."))
        }
        runCatching {
            val body = JSONObject().put("Username", username.trim()).put("Pw", password)
            val authJson = jellyfinRequest(cleanUrl, "/Users/AuthenticateByName", method = "POST", body = body) as? JSONObject
                ?: error("Jellyfin avviste innloggingen.")
            val user = authJson.optJSONObject("User") ?: error("Ugyldig svar fra Jellyfin.")
            val token = authJson.optString("AccessToken").takeIf { it.isNotBlank() } ?: error("Ingen token fra Jellyfin.")
            val userId = user.optString("Id")
            val userName = user.optString("Name", username.trim())

            vault.put("jellyfin.url", cleanUrl)
            vault.put("jellyfin.token", token)
            vault.put("jellyfin.userId", userId)
            vault.put("jellyfin.user", userName)

            val tracks = fetchJellyfinTracks(cleanUrl, userId, token)
            tracksByKind[MediaServerKind.JELLYFIN] = tracks
            rebuildTracks()
            val status = MediaServerStatus(
                kind = MediaServerKind.JELLYFIN,
                connected = true,
                serverUrl = cleanUrl,
                userName = userName,
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Jellyfin ($userName) • ${tracks.size} lydspor",
            )
            _jellyfinStatus.value = status
            status
        }
    }

    override suspend fun connectEmby(
        baseUrl: String,
        username: String,
        password: String,
    ): Result<MediaServerStatus> = withContext(Dispatchers.IO) {
        val cleanUrl = normalizeUrl(baseUrl)
        if (cleanUrl.isBlank() || username.isBlank()) {
            return@withContext Result.failure(Exception("Oppgi både Emby-adresse og brukernavn."))
        }
        runCatching {
            val body = JSONObject().put("Username", username.trim()).put("Pw", password)
            val authJson = embyRequest(cleanUrl, "/Users/AuthenticateByName", method = "POST", body = body) as? JSONObject
                ?: error("Emby avviste innloggingen.")
            val user = authJson.optJSONObject("User") ?: error("Ugyldig svar fra Emby.")
            val token = authJson.optString("AccessToken").takeIf { it.isNotBlank() } ?: error("Ingen token fra Emby.")
            val userId = user.optString("Id")
            val userName = user.optString("Name", username.trim())

            vault.put("emby.url", cleanUrl)
            vault.put("emby.token", token)
            vault.put("emby.userId", userId)
            vault.put("emby.user", userName)

            val tracks = fetchEmbyTracks(cleanUrl, userId, token)
            tracksByKind[MediaServerKind.EMBY] = tracks
            rebuildTracks()
            val status = MediaServerStatus(
                kind = MediaServerKind.EMBY,
                connected = true,
                serverUrl = cleanUrl,
                userName = userName,
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Emby ($userName) • ${tracks.size} lydspor",
            )
            _embyStatus.value = status
            status
        }
    }

    override suspend fun refreshConnectedServers(): List<TrackItem> = withContext(Dispatchers.IO) {
        vault.get("plex.token")?.takeIf { it.isNotBlank() }?.let { token ->
            val tracks = fetchPlexTracks(token)
            tracksByKind[MediaServerKind.PLEX] = tracks
            _plexStatus.value = _plexStatus.value.copy(
                connected = true,
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Plex • ${tracks.size} lydspor",
            )
        }
        val jfUrl = vault.get("jellyfin.url").orEmpty()
        val jfUserId = vault.get("jellyfin.userId").orEmpty()
        val jfToken = vault.get("jellyfin.token").orEmpty()
        if (jfUrl.isNotBlank() && jfUserId.isNotBlank() && jfToken.isNotBlank()) {
            val tracks = fetchJellyfinTracks(jfUrl, jfUserId, jfToken)
            tracksByKind[MediaServerKind.JELLYFIN] = tracks
            _jellyfinStatus.value = _jellyfinStatus.value.copy(
                connected = true,
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Jellyfin • ${tracks.size} lydspor",
            )
        }
        val embyUrl = vault.get("emby.url").orEmpty()
        val embyUserId = vault.get("emby.userId").orEmpty()
        val embyToken = vault.get("emby.token").orEmpty()
        if (embyUrl.isNotBlank() && embyUserId.isNotBlank() && embyToken.isNotBlank()) {
            val tracks = fetchEmbyTracks(embyUrl, embyUserId, embyToken)
            tracksByKind[MediaServerKind.EMBY] = tracks
            _embyStatus.value = _embyStatus.value.copy(
                connected = true,
                tracksCount = tracks.size,
                statusMessage = "Tilkoblet Emby • ${tracks.size} lydspor",
            )
        }
        rebuildTracks()
        _allTracks.value
    }

    override suspend fun disconnect(kind: MediaServerKind) = withContext(Dispatchers.IO) {
        val prefix = kind.name.lowercase()
        vault.remove("$prefix.url")
        vault.remove("$prefix.token")
        vault.remove("$prefix.userId")
        vault.remove("$prefix.user")
        tracksByKind.remove(kind)
        rebuildTracks()
        when (kind) {
            MediaServerKind.PLEX -> _plexStatus.value = MediaServerStatus(MediaServerKind.PLEX)
            MediaServerKind.JELLYFIN -> _jellyfinStatus.value = MediaServerStatus(MediaServerKind.JELLYFIN)
            MediaServerKind.EMBY -> _embyStatus.value = MediaServerStatus(MediaServerKind.EMBY)
        }
    }

    private fun rebuildTracks() {
        _allTracks.value = tracksByKind.values.flatten().distinctBy { it.id }
    }

    private fun fetchPlexTracks(token: String): List<TrackItem> = runCatching {
        val tracks = mutableListOf<TrackItem>()
        val resConn = (URI("https://plex.tv/api/v2/resources?includeHttps=1&X-Plex-Token=$token&X-Plex-Client-Identifier=$PLEX_CLIENT_ID")
            .toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/json")
        }
        val arr = try {
            if (resConn.responseCode != 200) return@runCatching emptyList()
            JSONArray(resConn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            resConn.disconnect()
        }
        for (i in 0 until arr.length()) {
            val server = arr.optJSONObject(i) ?: continue
            if (!server.optString("provides").contains("server")) continue
            val serverName = server.optString("name", "Plex Server")
            val connections = server.optJSONArray("connections") ?: continue
            val baseUri = (0 until connections.length())
                .mapNotNull { connections.optJSONObject(it)?.optString("uri")?.takeIf(String::isNotBlank) }
                .firstOrNull()?.trimEnd('/') ?: continue

            runCatching {
                val catConn = (URI("$baseUri/library/all?type=10&X-Plex-Token=$token").toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 8_000
                    readTimeout = 12_000
                    setRequestProperty("Accept", "application/json")
                }
                try {
                    if (catConn.responseCode != 200) return@runCatching
                    val metadata = JSONObject(catConn.inputStream.bufferedReader().use { it.readText() })
                        .optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: return@runCatching
                    for (m in 0 until metadata.length()) {
                        val el = metadata.optJSONObject(m) ?: continue
                        val partKey = el.optJSONArray("Media")?.optJSONObject(0)
                            ?.optJSONArray("Part")?.optJSONObject(0)?.optString("key", "").orEmpty()
                        val thumb = el.optString("thumb", "")
                        val ratingKey = el.optString("ratingKey", "px_$m")
                        val artist = el.optString("grandparentTitle", el.optString("originalTitle", serverName))
                        val album = el.optString("parentTitle", serverName)
                        tracks.add(
                            TrackItem(
                                id = "plex:$ratingKey",
                                number = m + 1,
                                title = el.optString("title", "Uten tittel"),
                                artist = artist,
                                album = album,
                                durationSec = (el.optInt("duration", 0) / 1000).coerceAtLeast(1),
                                qualityLabel = "Plex • $serverName",
                                artwork = paletteForKey("$artist|$album"),
                                coverUrl = if (thumb.isNotBlank()) "$baseUri$thumb?X-Plex-Token=$token" else "",
                                streamUrl = if (partKey.isNotBlank()) "$baseUri$partKey?X-Plex-Token=$token" else "",
                                origin = "plex",
                                sourceRef = ratingKey,
                            )
                        )
                    }
                } finally {
                    catConn.disconnect()
                }
            }
        }
        tracks.distinctBy { it.id }
    }.getOrDefault(emptyList())

    private fun fetchJellyfinTracks(baseUrl: String, userId: String, token: String): List<TrackItem> = runCatching {
        val rootViews = jellyfinRequest(baseUrl, "/Users/${enc(userId)}/Views", token = token) as? JSONObject
            ?: return@runCatching emptyList()
        val views = rootViews.optJSONArray("Items") ?: JSONArray()
        val tracks = mutableListOf<TrackItem>()
        for (i in 0 until views.length()) {
            val viewId = views.optJSONObject(i)?.optString("Id").orEmpty()
            if (viewId.isBlank()) continue
            val path = "/Users/${enc(userId)}/Items?ParentId=${enc(viewId)}&Recursive=true&IncludeItemTypes=Audio&Fields=MediaSources,Album,Artists&StartIndex=0&Limit=500"
            val page = jellyfinRequest(baseUrl, path, token = token) as? JSONObject ?: continue
            val items = page.optJSONArray("Items") ?: continue
            for (idx in 0 until items.length()) {
                val item = items.optJSONObject(idx) ?: continue
                val id = item.optString("Id").takeIf { it.isNotBlank() } ?: continue
                val artist = item.optJSONArray("Artists")?.optString(0)?.takeIf { it.isNotBlank() }
                    ?: item.optString("AlbumArtist", "Jellyfin")
                val album = item.optString("Album", "")
                val tokenQuery = "api_key=${enc(token)}"
                tracks.add(
                    TrackItem(
                        id = "jellyfin:$id",
                        number = tracks.size + 1,
                        title = item.optString("Name").ifBlank { "Uten tittel" },
                        artist = artist,
                        album = album,
                        durationSec = (item.optLong("RunTimeTicks", 0L) / 10_000_000L).toInt().coerceAtLeast(1),
                        qualityLabel = "Jellyfin • Direktestrøm",
                        artwork = paletteForKey("$artist|$album"),
                        coverUrl = "$baseUrl/Items/${enc(id)}/Images/Primary?maxWidth=480&$tokenQuery",
                        streamUrl = "$baseUrl/Audio/${enc(id)}/stream?Static=true&UserId=${enc(userId)}&$tokenQuery",
                        origin = "jellyfin",
                        sourceRef = id,
                    )
                )
            }
        }
        tracks.distinctBy { it.id }
    }.getOrDefault(emptyList())

    private fun fetchEmbyTracks(baseUrl: String, userId: String, token: String): List<TrackItem> = runCatching {
        val rootViews = embyRequest(baseUrl, "/Users/${enc(userId)}/Views", token = token) as? JSONObject
            ?: return@runCatching emptyList()
        val views = rootViews.optJSONArray("Items") ?: JSONArray()
        val api = embyApiBase(baseUrl)
        val tracks = mutableListOf<TrackItem>()
        for (i in 0 until views.length()) {
            val viewId = views.optJSONObject(i)?.optString("Id").orEmpty()
            if (viewId.isBlank()) continue
            val path = "/Users/${enc(userId)}/Items?ParentId=${enc(viewId)}&Recursive=true&IncludeItemTypes=Audio&Fields=MediaSources,Album,Artists&StartIndex=0&Limit=500"
            val page = embyRequest(baseUrl, path, token = token) as? JSONObject ?: continue
            val items = page.optJSONArray("Items") ?: continue
            for (idx in 0 until items.length()) {
                val item = items.optJSONObject(idx) ?: continue
                val id = item.optString("Id").takeIf { it.isNotBlank() } ?: continue
                val artist = item.optJSONArray("Artists")?.optString(0)?.takeIf { it.isNotBlank() }
                    ?: item.optString("AlbumArtist", "Emby")
                val album = item.optString("Album", "")
                val tokenQuery = "api_key=${enc(token)}"
                tracks.add(
                    TrackItem(
                        id = "emby:$id",
                        number = tracks.size + 1,
                        title = item.optString("Name").ifBlank { "Uten tittel" },
                        artist = artist,
                        album = album,
                        durationSec = (item.optLong("RunTimeTicks", 0L) / 10_000_000L).toInt().coerceAtLeast(1),
                        qualityLabel = "Emby • Direktestrøm",
                        artwork = paletteForKey("$artist|$album"),
                        coverUrl = "$api/Items/${enc(id)}/Images/Primary?maxWidth=480&$tokenQuery",
                        streamUrl = "$api/Audio/${enc(id)}/stream?Static=true&UserId=${enc(userId)}&$tokenQuery",
                        origin = "emby",
                        sourceRef = id,
                    )
                )
            }
        }
        tracks.distinctBy { it.id }
    }.getOrDefault(emptyList())

    private fun jellyfinRequest(
        baseUrl: String,
        path: String,
        token: String = "",
        method: String = "GET",
        body: JSONObject? = null,
    ): Any? = runCatching {
        val header = "MediaBrowser Client=\"AuraAmp\", Device=\"Desktop\", DeviceId=\"auraamp-desktop\", Version=\"2.0.0\"" +
            if (token.isBlank()) "" else ", Token=\"$token\""
        val conn = (URI("${baseUrl.trimEnd('/')}$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", header)
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            if (conn.responseCode !in 200..299) null else {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun embyRequest(
        baseUrl: String,
        path: String,
        token: String = "",
        method: String = "GET",
        body: JSONObject? = null,
    ): Any? = runCatching {
        val header = "Emby Client=\"AuraAmp\", Device=\"Desktop\", DeviceId=\"auraamp-desktop\", Version=\"2.0.0\"" +
            if (token.isBlank()) "" else ", Token=\"$token\""
        val conn = (URI("${embyApiBase(baseUrl)}$path").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 8_000
            readTimeout = 12_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", header)
            if (body != null) {
                doOutput = true
                outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
        }
        try {
            if (conn.responseCode !in 200..299) null else {
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun embyApiBase(baseUrl: String): String {
        val clean = baseUrl.trim().trimEnd('/')
        return if (clean.endsWith("/emby", ignoreCase = true)) clean else "$clean/emby"
    }

    private fun normalizeUrl(raw: String): String {
        val clean = raw.trim().trimEnd('/')
        if (clean.isBlank()) return ""
        return if (clean.startsWith("http://") || clean.startsWith("https://")) clean else "http://$clean"
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")

    companion object {
        private const val PLEX_CLIENT_ID = "aura_amp_v2_desktop_client"
    }
}
