package com.aura.amp.repository

import android.content.Context
import android.util.Base64
import com.aura.amp.BuildConfig
import com.aura.amp.repository.sources.SourceTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * Spotify OAuth (Authorization Code + PKCE). Public client, no secret: Spotify requires the code_verifier. The
 * refresh token is kept encrypted in [SourceTokenStore], so the connection survives app restarts; access tokens are
 * refreshed on demand. The redirect URI `auraamp://spotify/callback` must be registered for the client id.
 *
 * Data (playlists, liked songs) lives in [com.aura.amp.repository.sources.SpotifySource].
 */
object SpotifyAuthManager {
    val CLIENT_ID: String get() = BuildConfig.SPOTIFY_CLIENT_ID
    const val REDIRECT_URI = "auraamp://spotify/callback"
    private const val SCOPES = "playlist-read-private playlist-read-collaborative user-library-read"

    private const val PREF_VERIFIER = "spotify_code_verifier"
    private const val PREF_STATE = "spotify_oauth_state"
    private const val TOKEN_REFRESH = "spotify.refresh"
    private const val TOKEN_ACCESS = "spotify.access"
    private const val TOKEN_EXPIRES = "spotify.expires_at"

    private val refreshLock = Mutex()

    private val _connected = MutableStateFlow(false)
    /** Emits true after a successful login (and on start when a refresh token is stored). */
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    fun init(context: Context) {
        _connected.value = SourceTokenStore.get(context, TOKEN_REFRESH) != null
    }

    fun isConnected(context: Context): Boolean = SourceTokenStore.get(context, TOKEN_REFRESH) != null

    fun getAuthUrl(context: Context): String {
        val verifier = randomUrlSafe(32)
        val state = randomUrlSafe(16)
        context.getSharedPreferences("aura_data", Context.MODE_PRIVATE).edit()
            .putString(PREF_VERIFIER, verifier).putString(PREF_STATE, state).apply()
        return "https://accounts.spotify.com/authorize?client_id=$CLIENT_ID&response_type=code" +
            "&redirect_uri=${enc(REDIRECT_URI)}&scope=${enc(SCOPES)}&state=$state" +
            "&code_challenge_method=S256&code_challenge=${codeChallenge(verifier)}"
    }

    /** Handle `auraamp://spotify/callback?code=…&state=…`. Rejects a callback whose state we didn't issue. */
    suspend fun handleOAuthCallback(context: Context, code: String, state: String?): Boolean = withContext(Dispatchers.IO) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val verifier = prefs.getString(PREF_VERIFIER, null) ?: return@withContext false
        val expectedState = prefs.getString(PREF_STATE, null)
        if (expectedState == null || state != expectedState) return@withContext false
        prefs.edit().remove(PREF_VERIFIER).remove(PREF_STATE).apply()

        val body = "grant_type=authorization_code&code=${enc(code)}&redirect_uri=${enc(REDIRECT_URI)}" +
            "&client_id=$CLIENT_ID&code_verifier=$verifier"
        val ok = tokenRequest(context, body)
        _connected.value = ok
        ok
    }

    /** A valid access token, refreshing when it is (about to be) expired. Null = user must connect again. */
    suspend fun accessToken(context: Context): String? = withContext(Dispatchers.IO) {
        refreshLock.withLock {
            val token = SourceTokenStore.get(context, TOKEN_ACCESS)
            val expiresAt = SourceTokenStore.get(context, TOKEN_EXPIRES)?.toLongOrNull() ?: 0L
            if (token != null && System.currentTimeMillis() < expiresAt - 60_000) return@withLock token
            val refresh = SourceTokenStore.get(context, TOKEN_REFRESH) ?: return@withLock null
            val ok = tokenRequest(context, "grant_type=refresh_token&refresh_token=${enc(refresh)}&client_id=$CLIENT_ID")
            if (!ok) null else SourceTokenStore.get(context, TOKEN_ACCESS)
        }
    }

    fun disconnect(context: Context) {
        SourceTokenStore.clear(context, TOKEN_REFRESH, TOKEN_ACCESS, TOKEN_EXPIRES)
        _connected.value = false
    }

    /** POST to the token endpoint and store the result. A rejected refresh token (400) disconnects. */
    private fun tokenRequest(context: Context, body: String): Boolean = try {
        val conn = (URL("https://accounts.spotify.com/api/token").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 8000; readTimeout = 8000
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        }
        conn.outputStream.use { it.write(body.toByteArray()) }
        when (conn.responseCode) {
            in 200..299 -> {
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                val access = json.optString("access_token", "")
                if (access.isBlank()) false else {
                    val expiresIn = json.optLong("expires_in", 3600)
                    SourceTokenStore.put(context, TOKEN_ACCESS, access)
                    SourceTokenStore.put(context, TOKEN_EXPIRES, (System.currentTimeMillis() + expiresIn * 1000).toString())
                    // Spotify may rotate the refresh token; keep the old one when none is returned.
                    json.optString("refresh_token", "").takeIf { it.isNotBlank() }
                        ?.let { SourceTokenStore.put(context, TOKEN_REFRESH, it) }
                    true
                }
            }
            400, 401 -> { disconnect(context); false }
            else -> false
        }
    } catch (_: Exception) { false }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun randomUrlSafe(bytes: Int): String {
        val b = ByteArray(bytes).also { SecureRandom().nextBytes(it) }
        return Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }

    private fun codeChallenge(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return Base64.encodeToString(digest, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    }
}
