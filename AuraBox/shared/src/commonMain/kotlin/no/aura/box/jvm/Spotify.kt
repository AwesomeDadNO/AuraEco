package no.aura.box.jvm


import no.aura.compat.System

import no.aura.box.t
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.aura.cortex.AuraPlaylistReference
import no.aura.cortex.AuraTrackReference
import no.aura.compat.JSONObject
import no.aura.compat.URI
import no.aura.compat.URLDecoder
import no.aura.compat.URLEncoder
import no.aura.compat.MessageDigest
import no.aura.compat.SecureRandom
import no.aura.compat.Base64

internal data class SpotifyPlaylist(val id: String, val name: String, val tracks: Int, val image: String?)

/**
 * Spotify playlist import via Authorization Code + PKCE (no client secret), ported from AuraMusicEngine's
 * SpotifyImport.java. Imported playlists become AuraAmp playlists and play through Deezer like the ones a
 * phone sends over AuraConnect. The session is stored in the encrypted connection vault.
 */
internal class SpotifyImport(private val redirect: SpotifyRedirect, private val amp: AmpConnections, private val vault: no.aura.cortex.AuraGuard.SecureStorage) {
    private val clientId = no.aura.box.AuraKeys.SPOTIFY_CLIENT_ID
    val configured get() = clientId.matches(Regex("[a-fA-F0-9]{32}"))
    private val random = SecureRandom()
    private var accessToken by mutableStateOf("")
    private var refreshToken = ""
    private var expiresAt by mutableStateOf(0L)
    init { vault.get("session")?.let(::restoreSession) }

    fun sessionSnapshot(): String? = if (configured && (connected || refreshToken.isNotEmpty())) {
        JSONObject().put("client", clientId).put("access", accessToken)
            .put("refresh", refreshToken).put("expires", expiresAt).toString()
    } else null

    fun restoreSession(raw: String): Boolean {
        val session = raw.takeIf { it.length <= 24_000 }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        if (!configured || session.optString("client") != clientId) return false
        val access = session.optString("access")
        val refresh = session.optString("refresh")
        val expiry = session.optLong("expires")
        if (access.length > 8192 || refresh.length > 8192 || (refresh.isEmpty() && (access.isEmpty() || expiry <= System.currentTimeMillis()))) return false
        if (runCatching { vault.put("session", raw) }.isFailure) return false
        accessToken = access
        refreshToken = refresh
        expiresAt = expiry
        return true
    }

    private fun rememberToken(token: JSONObject) {
        accessToken = token.optString("access_token").ifEmpty { throw Exception(t("Spotify sent no access token.")) }
        refreshToken = token.optString("refresh_token").ifBlank { refreshToken }
        expiresAt = System.currentTimeMillis() + maxOf(60, token.optInt("expires_in", 3600) - 60) * 1000L
        sessionSnapshot()?.let { vault.put("session", it) }
    }

    private suspend fun ensureSession(): Boolean {
        if (!connected && refreshToken.isNotBlank()) {
            val response = postToken("grant_type=refresh_token&refresh_token=" + enc(refreshToken) + "&client_id=" + enc(clientId))
            rememberToken(response)
        }
        return connected
    }
    var playlists by mutableStateOf<List<SpotifyPlaylist>>(emptyList())
        private set
    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    val connected get() = accessToken.isNotEmpty() && System.currentTimeMillis() < expiresAt

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")
    private fun nonce(length: Int) = ByteArray(length).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private fun challenge(text: String) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()))

    suspend fun login() {
        if (!configured) { message = t("The Spotify Client ID is missing in this build (SPOTIFY_CLIENT_ID in local.properties)."); return }
        if (busy) return
        busy = true
        message = t("Sign in to Spotify in the browser …")
        try {
            if (!ensureSession()) {
                val state = nonce(24)
                val verifier = nonce(64)
                val authorize = "https://accounts.spotify.com/authorize?response_type=code&client_id=" + enc(clientId) +
                    "&redirect_uri=" + enc(redirect.redirectUri) + "&scope=" + enc("playlist-read-private playlist-read-collaborative") +
                    "&code_challenge_method=S256&code_challenge=" + enc(challenge(verifier)) + "&state=" + enc(state)
                val back = redirect.authorize(authorize, 120_000)
                    ?: throw Exception(t("No answer from Spotify. Check that %s is registered in the Spotify Developer Dashboard.", redirect.redirectUri))
                val query = query(back)
                if (query["state"] != state) throw Exception(t("The Spotify sign-in could not be verified (state)."))
                if (query["error"] != null) throw Exception(t("The Spotify sign-in was cancelled."))
                val code = query["code"]?.takeIf { it.isNotEmpty() } ?: throw Exception(t("Spotify sent no authorization code."))
                val token = postToken("grant_type=authorization_code&code=" + enc(code) + "&redirect_uri=" + enc(redirect.redirectUri) +
                    "&client_id=" + enc(clientId) + "&code_verifier=" + enc(verifier))
                rememberToken(token)
            }
            val lists = mutableListOf<SpotifyPlaylist>()
            var offset = 0
            while (offset < 1000) {
                val arr = get("https://api.spotify.com/v1/me/playlists?limit=50&offset=$offset").optJSONArray("items")
                if (arr == null || arr.length() == 0) break
                for (j in 0 until arr.length()) {
                    val p = arr.optJSONObject(j) ?: continue
                    val id = p.optString("id", "").takeIf { it.matches(Regex("[A-Za-z0-9]{1,64}")) } ?: continue
                    val total = p.optJSONObject("tracks")?.optInt("total") ?: p.optJSONObject("items")?.optInt("total") ?: 0
                    lists += SpotifyPlaylist(id, p.optString("name").take(120), total,
                        p.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.let(::publicHttps))
                }
                if (arr.length() < 50) break
                offset += 50
            }
            playlists = lists
            message = if (lists.isEmpty()) t("No playlists found on the Spotify account.") else null
        } catch (e: Exception) {
            message = e.message ?: t("The Spotify import failed.")
        } finally { busy = false }
    }

    /** Imports one playlist's tracks into AuraAmp (metadata only; playback resolves each track on Deezer). */
    suspend fun import(list: SpotifyPlaylist) {
        busy = true
        try {
            if (!ensureSession()) { message = t("The Spotify sign-in has expired. Connect again."); return }
            val tracks = mutableListOf<AuraTrackReference>()
            var offset = 0
            while (offset < 2000) {
                val arr = get("https://api.spotify.com/v1/playlists/${list.id}/items?limit=50&offset=$offset").optJSONArray("items")
                if (arr == null || arr.length() == 0) break
                for (i in 0 until arr.length()) {
                    val entry = arr.optJSONObject(i) ?: continue
                    val track = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                    if (track.optString("id", "").isEmpty() || track.optString("type", "track") != "track") continue
                    val artists = track.optJSONArray("artists")
                    val artist = (0 until (artists?.length() ?: 0)).mapNotNull { artists?.optJSONObject(it)?.optString("name") }.joinToString(", ")
                    tracks += AuraTrackReference("spotify:${track.optString("id")}", track.optString("name").take(512), artist.take(512),
                        track.optLong("duration_ms").coerceIn(0, 86_400_000), track.optJSONObject("external_ids")?.optString("isrc")?.takeIf(String::isNotBlank),
                        track.optJSONObject("album")?.optJSONArray("images")?.optJSONObject(0)?.optString("url")?.let(::publicHttps))
                }
                if (arr.length() < 50) break
                offset += 50
            }
            amp.importPlaylist(AuraPlaylistReference("spotify:${list.id}", list.name, "Spotify", tracks))
            message = t("%s was imported to AuraAmp (%s tracks).", list.name, tracks.size)
        } catch (e: Exception) {
            message = e.message ?: t("Could not import the playlist.")
        } finally { busy = false }
    }

    private fun query(url: String): Map<String, String> = (runCatching { URI(url).rawQuery }.getOrNull() ?: "")
        .split('&').filter { '=' in it }.associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private suspend fun postToken(body: String): JSONObject = readJson(no.aura.compat.Http.send("POST", "https://accounts.spotify.com/api/token",
        body = body.encodeToByteArray(), contentType = "application/x-www-form-urlencoded", connectTimeoutMs = 10_000, readTimeoutMs = 15_000, maxBody = 4_000_000))

    private suspend fun get(address: String): JSONObject = readJson(no.aura.compat.Http.send("GET", address,
        mapOf("Authorization" to "Bearer $accessToken"), connectTimeoutMs = 10_000, readTimeoutMs = 15_000, maxBody = 4_000_000))

    private fun readJson(r: no.aura.compat.HttpExchange): JSONObject {
        val code = r.code
        if (code == 0) throw Exception(t("The Spotify import failed."))
        if (code !in 200..299) throw Exception(when (code) {
            401 -> t("The Spotify sign-in expired or was rejected. Connect again.")
            403 -> t("Spotify denied access to the playlist (HTTP 403).")
            429 -> t("Spotify's request limit is reached. Try again later.")
            else -> t("Spotify answered HTTP %s.", code)
        })
        return JSONObject(r.body ?: throw Exception(t("The answer from Spotify is too large.")))
    }
}
