package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.connect.storage.SecureStorage
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Desktop Spotify OAuth 2.0 (Authorization Code + PKCE S256) playlist importer:
 *  - Client ID: `a9afa6f845ee4b99b0e903186d7e03e3`
 *  - Loopback callback: `http://127.0.0.1:47139/callback`
 *  - Uses Spotify's 2026 `/playlists/{id}/items` endpoint (with `/tracks` fallback) and matches tracks
 *    via ISRC / title+artist to playable Deezer/Eclipse tracks.
 */
class DesktopSpotifyImportGateway(
    private val vault: SecureStorage = DesktopStorage.vault("spotify"),
) : SpotifyImportGateway {
    private val refreshLock = Mutex()
    private val random = SecureRandom()

    private val _authStatus = MutableStateFlow(loadSavedStatus())
    override val authStatus: StateFlow<SpotifyAuthStatus> = _authStatus.asStateFlow()

    private val _playlists = MutableStateFlow<List<SpotifyPlaylistSummary>>(emptyList())
    override val playlists: StateFlow<List<SpotifyPlaylistSummary>> = _playlists.asStateFlow()

    private fun loadSavedStatus(): SpotifyAuthStatus {
        val hasRefresh = !vault.get(KEY_REFRESH).isNullOrBlank()
        val user = vault.get(KEY_USER_NAME).orEmpty()
        return if (hasRefresh) {
            SpotifyAuthStatus(
                connected = true,
                userName = user,
                statusMessage = if (user.isNotBlank()) "Tilkoblet Spotify ($user)" else "Tilkoblet Spotify",
            )
        } else {
            SpotifyAuthStatus()
        }
    }

    override suspend fun startOAuthLogin(): Result<SpotifyAuthStatus> = withContext(Dispatchers.IO) {
        val verifier = randomUrlSafe(32)
        val state = randomUrlSafe(16)
        val challenge = codeChallenge(verifier)
        val authUrl = "https://accounts.spotify.com/authorize" +
            "?client_id=$SPOTIFY_CLIENT_ID" +
            "&response_type=code" +
            "&redirect_uri=${enc(SPOTIFY_DESKTOP_REDIRECT_URI)}" +
            "&scope=${enc(SCOPES)}" +
            "&state=$state" +
            "&code_challenge_method=S256" +
            "&code_challenge=$challenge"

        val server = runCatching {
            ServerSocket(CALLBACK_PORT, 4, InetAddress.getByName("127.0.0.1")).apply {
                soTimeout = 180_000
            }
        }.getOrElse { err ->
            return@withContext Result.failure(Exception("Kunne ikke starte lokal OAuth-callback på port $CALLBACK_PORT: ${err.message}"))
        }

        _authStatus.value = _authStatus.value.copy(
            statusMessage = "Åpnet nettleser for Spotify-innlogging… (Redirect URI: $SPOTIFY_DESKTOP_REDIRECT_URI)",
        )

        DesktopStorage.openExternalUrl(authUrl).onFailure { err ->
            runCatching { server.close() }
            return@withContext Result.failure(Exception("Kunne ikke åpne nettleser for Spotify: ${err.message}"))
        }

        val callbackParams = try {
            server.use { srv ->
                srv.accept().use { sock ->
                    val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8))
                    val reqLine = reader.readLine().orEmpty()
                    val query = reqLine.split(" ").getOrNull(1)?.substringAfter('?', "").orEmpty()
                    val params = parseQuery(query)
                    val ok = !params["code"].isNullOrBlank() && params["state"] == state
                    val html = if (ok) {
                        "<html><body style='background:#0D0D0F;color:#EEF3F5;font-family:-apple-system,sans-serif;text-align:center;padding:60px'>" +
                            "<h2 style='color:#FF7A00'>AuraAmp Desktop er tilkoblet Spotify!</h2>" +
                            "<p>Du kan nå lukke denne fanen og gå tilbake til AuraAmp Desktop.</p></body></html>"
                    } else {
                        "<html><body style='background:#0D0D0F;color:#EEF3F5;font-family:-apple-system,sans-serif;text-align:center;padding:60px'>" +
                            "<h2>Innlogging avbrutt</h2><p>Gå tilbake til AuraAmp Desktop og prøv igjen.</p></body></html>"
                    }
                    val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nConnection: close\r\n\r\n$html"
                    sock.getOutputStream().write(resp.toByteArray(Charsets.UTF_8))
                    sock.getOutputStream().flush()
                    params
                }
            }
        } catch (e: Exception) {
            return@withContext Result.failure(Exception("Spotify-innlogging tidsavbrutt eller avbrutt."))
        }

        val code = callbackParams["code"]
        if (code.isNullOrBlank() || callbackParams["state"] != state) {
            return@withContext Result.failure(Exception("Spotify returnerte ingen gyldig autorisasjonskode."))
        }

        val body = "grant_type=authorization_code&code=${enc(code)}&redirect_uri=${enc(SPOTIFY_DESKTOP_REDIRECT_URI)}" +
            "&client_id=$SPOTIFY_CLIENT_ID&code_verifier=$verifier"
        if (!exchangeToken(body)) {
            return@withContext Result.failure(Exception("Kunne ikke hente Spotify-token (sjekk at $SPOTIFY_DESKTOP_REDIRECT_URI er lagt til i Spotify Dashboard)."))
        }

        val token = accessToken()
        val displayName = if (token != null) {
            spotifyGet("$API/me", token)?.optString("display_name")?.ifBlank { null }
                ?: spotifyGet("$API/me", token)?.optString("id").orEmpty()
        } else {
            ""
        }
        if (displayName.isNotBlank()) vault.put(KEY_USER_NAME, displayName)
        val status = loadSavedStatus()
        _authStatus.value = status
        fetchPlaylists()
        Result.success(status)
    }

    override suspend fun fetchPlaylists(): Result<List<SpotifyPlaylistSummary>> = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext Result.failure(Exception("Ikke tilkoblet Spotify."))
        val me = spotifyGet("$API/me", token)
        val myId = me?.optString("id").orEmpty()
        val out = mutableListOf<SpotifyPlaylistSummary>()
        var url: String? = "$API/me/playlists?limit=50"
        while (url != null) {
            val json = spotifyGet(url, token) ?: break
            val items = json.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val pl = items.optJSONObject(i) ?: continue
                val id = pl.optString("id").takeIf { it.isNotBlank() } ?: continue
                val total = (pl.optJSONObject("items") ?: pl.optJSONObject("tracks"))?.optInt("total", 0) ?: 0
                val owner = pl.optJSONObject("owner")?.optString("id").orEmpty()
                val importable = pl.optBoolean("collaborative", false) || myId.isBlank() || owner == myId
                out.add(
                    SpotifyPlaylistSummary(
                        id = id,
                        name = pl.optString("name", "Spotify-spilleliste"),
                        trackCount = total,
                        coverUrl = pl.optJSONArray("images")?.optJSONObject(0)?.optString("url").orEmpty(),
                        importable = importable,
                        note = if (importable) "" else "Fulgt liste (Spotify begrenser eksport)",
                    )
                )
            }
            url = json.optString("next", "").takeIf { it.startsWith("http") }
        }
        _playlists.value = out
        Result.success(out)
    }

    override suspend fun importPlaylist(
        playlistIdOrUrl: String,
        fallbackName: String,
        catalog: CatalogGateway,
        onProgress: (Int, Int) -> Unit,
    ): Result<SpotifyImportResult> = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext Result.failure(Exception("Logg inn på Spotify først."))
        val playlistId = extractPlaylistId(playlistIdOrUrl)
            ?: return@withContext Result.failure(Exception("Ugyldig Spotify-spillelistelenke eller ID."))

        val resolvedName = spotifyGet("$API/playlists/$playlistId?fields=name", token)
            ?.optString("name")?.takeIf { it.isNotBlank() } ?: fallbackName

        val rawTracks = fetchPagedTracks(token, "$API/playlists/$playlistId/items?limit=50&additional_types=track")
            .ifEmpty { fetchPagedTracks(token, "$API/playlists/$playlistId/tracks?limit=50") }
        if (rawTracks.isEmpty()) {
            return@withContext Result.failure(Exception("Fant ingen spor i Spotify-spillelisten «$resolvedName»."))
        }

        val matched = matchSpotifyTracks(rawTracks, catalog, onProgress)
        Result.success(
            SpotifyImportResult(
                playlistName = resolvedName,
                tracks = matched,
                totalInSpotify = rawTracks.size,
                matchedCount = matched.size,
            )
        )
    }

    override suspend fun importLikedSongs(
        catalog: CatalogGateway,
        onProgress: (Int, Int) -> Unit,
    ): Result<SpotifyImportResult> = withContext(Dispatchers.IO) {
        val token = accessToken() ?: return@withContext Result.failure(Exception("Logg inn på Spotify først."))
        val rawTracks = fetchPagedTracks(token, "$API/me/tracks?limit=50")
        if (rawTracks.isEmpty()) {
            return@withContext Result.failure(Exception("Fant ingen likte sanger i Spotify-kontoen."))
        }
        val matched = matchSpotifyTracks(rawTracks, catalog, onProgress)
        Result.success(
            SpotifyImportResult(
                playlistName = "Spotify • Likte sanger",
                tracks = matched,
                totalInSpotify = rawTracks.size,
                matchedCount = matched.size,
            )
        )
    }

    override fun disconnect() {
        vault.remove(KEY_REFRESH)
        vault.remove(KEY_ACCESS)
        vault.remove(KEY_EXPIRES)
        vault.remove(KEY_USER_NAME)
        _playlists.value = emptyList()
        _authStatus.value = loadSavedStatus()
    }

    private data class RawSpotifyTrack(
        val id: String,
        val title: String,
        val artist: String,
        val album: String,
        val durationSec: Int,
        val isrc: String,
        val coverUrl: String,
    )

    private fun fetchPagedTracks(token: String, firstUrl: String): List<RawSpotifyTrack> {
        val out = mutableListOf<RawSpotifyTrack>()
        var url: String? = firstUrl
        while (url != null && out.size < 300) {
            val json = spotifyGet(url, token) ?: break
            val items = json.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val t = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                if (t.optString("type", "track") != "track" || t.optBoolean("is_local", false)) continue
                val title = t.optString("name").takeIf { it.isNotBlank() } ?: continue
                val artistsArr = t.optJSONArray("artists")
                val artist = (0 until (artistsArr?.length() ?: 0))
                    .mapNotNull { artistsArr?.optJSONObject(it)?.optString("name")?.takeIf { n -> n.isNotBlank() } }
                    .joinToString(", ")
                    .ifBlank { "Ukjent artist" }
                val albumObj = t.optJSONObject("album")
                out.add(
                    RawSpotifyTrack(
                        id = t.optString("id"),
                        title = title,
                        artist = artist,
                        album = albumObj?.optString("name").orEmpty(),
                        durationSec = (t.optInt("duration_ms", 180_000) / 1000).coerceAtLeast(1),
                        isrc = t.optJSONObject("external_ids")?.optString("isrc").orEmpty(),
                        coverUrl = albumObj?.optJSONArray("images")?.optJSONObject(0)?.optString("url").orEmpty(),
                    )
                )
            }
            url = json.optString("next", "").takeIf { it.startsWith("http") }
        }
        return out
    }

    private suspend fun matchSpotifyTracks(
        raw: List<RawSpotifyTrack>,
        catalog: CatalogGateway,
        onProgress: (Int, Int) -> Unit,
    ): List<TrackItem> {
        val out = mutableListOf<TrackItem>()
        raw.forEachIndexed { idx, st ->
            onProgress(idx + 1, raw.size)
            val matched = catalog.matchExternalTrack(st.isrc, st.title, st.artist, st.coverUrl)
            if (matched != null) {
                out.add(matched.copy(number = out.size + 1, coverUrl = matched.coverUrl.ifBlank { st.coverUrl }))
            } else {
                out.add(
                    TrackItem(
                        id = "spotify:${st.id.ifBlank { "${idx}_${st.title.hashCode()}" }}",
                        number = out.size + 1,
                        title = st.title,
                        artist = st.artist,
                        album = st.album,
                        durationSec = st.durationSec,
                        qualityLabel = "Spotify Import • Deezer",
                        artwork = paletteForKey("${st.artist}|${st.album}"),
                        coverUrl = st.coverUrl,
                        origin = "deezer",
                    )
                )
            }
        }
        return out.distinctBy { it.id }
    }

    private suspend fun accessToken(): String? = refreshLock.withLock {
        val existing = vault.get(KEY_ACCESS)
        val expiresAt = vault.get(KEY_EXPIRES)?.toLongOrNull() ?: 0L
        if (!existing.isNullOrBlank() && System.currentTimeMillis() < expiresAt - 60_000L) {
            return@withLock existing
        }
        val refresh = vault.get(KEY_REFRESH) ?: return@withLock null
        val ok = exchangeToken("grant_type=refresh_token&refresh_token=${enc(refresh)}&client_id=$SPOTIFY_CLIENT_ID")
        if (ok) vault.get(KEY_ACCESS) else null
    }

    private fun exchangeToken(body: String): Boolean = runCatching {
        val conn = (URI("https://accounts.spotify.com/api/token").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 8_000
            readTimeout = 8_000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        try {
            val code = conn.responseCode
            if (code in 200..299) {
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val access = json.optString("access_token")
                if (access.isBlank()) return@runCatching false
                val expiresIn = json.optLong("expires_in", 3600L)
                vault.put(KEY_ACCESS, access)
                vault.put(KEY_EXPIRES, (System.currentTimeMillis() + expiresIn * 1000L).toString())
                json.optString("refresh_token").takeIf { it.isNotBlank() }?.let { vault.put(KEY_REFRESH, it) }
                true
            } else {
                if (code == 400 || code == 401) disconnect()
                false
            }
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    private fun spotifyGet(url: String, token: String): JSONObject? = runCatching {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode in 200..299) {
                JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            } else {
                null
            }
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun parseQuery(query: String): Map<String, String> =
        query.split('&').mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null
            else URLDecoder.decode(part.substring(0, idx), "UTF-8") to URLDecoder.decode(part.substring(idx + 1), "UTF-8")
        }.toMap()

    private fun randomUrlSafe(bytes: Int): String {
        val b = ByteArray(bytes).also { random.nextBytes(it) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    }

    private fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest)
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    companion object {
        private const val API = "https://api.spotify.com/v1"
        private const val SCOPES = "playlist-read-private playlist-read-collaborative user-library-read"
        private const val CALLBACK_PORT = 47139
        private const val KEY_REFRESH = "spotify.refresh"
        private const val KEY_ACCESS = "spotify.access"
        private const val KEY_EXPIRES = "spotify.expires"
        private const val KEY_USER_NAME = "spotify.userName"

        fun extractPlaylistId(input: String): String? {
            val trimmed = input.trim()
            if (trimmed.isBlank()) return null
            Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?playlist/([A-Za-z0-9]{10,40})""").find(trimmed)
                ?.groupValues?.getOrNull(1)?.let { return it }
            Regex("""^spotify:playlist:([A-Za-z0-9]{10,40})$""").find(trimmed)
                ?.groupValues?.getOrNull(1)?.let { return it }
            if (trimmed.length in 16..30 && trimmed.all { it.isLetterOrDigit() }) return trimmed
            return null
        }
    }
}
