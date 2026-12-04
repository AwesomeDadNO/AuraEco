package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Apple Music API as a catalog source.
 *
 * - Resolves a Developer Token from (1) build-time `APPLE_MUSIC_DEVELOPER_TOKEN`, (2) user-supplied token stored
 *   encrypted in [SourceTokenStore], or (3) Apple Music's public web player MusicKit token fetched on demand and cached.
 * - Public catalog playlists (`music.apple.com/.../playlist/...`) work immediately without build-time setup.
 * - User library playlists & songs use a Music User Token obtained via MusicKit JS in [AppleMusicAuthActivity].
 */
object AppleMusicSource : MusicSource {
    override val key = "apple_music"
    override val displayName = "Apple Music"
    override val likedLabel = "Library songs"
    private const val API = "https://api.music.apple.com"
    private const val TOKEN_USER = "apple.music_user_token"
    private const val TOKEN_DEV = "apple.developer_token"
    private const val TOKEN_WEB_DEV = "apple.web_developer_token"
    private const val TOKEN_WEB_DEV_TS = "apple.web_developer_token_ts"
    private const val TOKEN_STOREFRONT = "apple.storefront"
    private const val WEB_TOKEN_TTL_MS = 12L * 60 * 60 * 1000L

    val developerToken: String get() = BuildConfig.APPLE_MUSIC_DEVELOPER_TOKEN

    /** Always configurable/ready: either via build token, saved token, or auto-fetched Apple Music web token. */
    override fun isConfigured() = true

    override fun isConnected(context: Context) =
        SourceTokenStore.get(context, TOKEN_USER) != null

    fun saveDeveloperToken(context: Context, token: String?) {
        SourceTokenStore.put(context, TOKEN_DEV, token?.trim())
    }

    fun saveUserToken(context: Context, token: String) {
        SourceTokenStore.put(context, TOKEN_USER, token)
        SourceTokenStore.put(context, TOKEN_STOREFRONT, null)
    }

    override fun disconnect(context: Context) = SourceTokenStore.clear(context, TOKEN_USER, TOKEN_STOREFRONT)

    /** Resolves an active Apple Music developer token (build -> user-saved -> cached/fetched web player token). */
    suspend fun resolveDeveloperToken(context: Context): String? = withContext(Dispatchers.IO) {
        developerToken.takeIf { it.isNotBlank() }?.let { return@withContext it }
        SourceTokenStore.get(context, TOKEN_DEV)?.takeIf { it.isNotBlank() }?.let { return@withContext it }

        val cached = SourceTokenStore.get(context, TOKEN_WEB_DEV)
        val cachedTs = SourceTokenStore.get(context, TOKEN_WEB_DEV_TS)?.toLongOrNull() ?: 0L
        if (!cached.isNullOrBlank() && System.currentTimeMillis() - cachedTs < WEB_TOKEN_TTL_MS) {
            return@withContext cached
        }

        val fetched = fetchPublicWebDeveloperToken()
        if (!fetched.isNullOrBlank()) {
            SourceTokenStore.put(context, TOKEN_WEB_DEV, fetched)
            SourceTokenStore.put(context, TOKEN_WEB_DEV_TS, System.currentTimeMillis().toString())
            return@withContext fetched
        }
        cached
    }

    // Catalog: music.apple.com/no/playlist/name/pl.xxxx — library: music.apple.com/library/playlist/p.xxxx
    override fun playlistIdFromLink(link: String): String? {
        val m = Regex("""music\.apple\.com/(?:([a-z]{2})/)?(?:library/)?playlist/(?:[^/?#]+/)?((?:pl|p)\.[A-Za-z0-9._-]+)""")
            .find(link) ?: return null
        val storefront = m.groupValues[1].ifBlank { defaultStorefront() }
        return if (m.groupValues[2].startsWith("pl.")) "$storefront/${m.groupValues[2]}" else m.groupValues[2]
    }

    override suspend fun playlistName(context: Context, playlistId: String): String? = withContext(Dispatchers.IO) {
        val path = if (playlistId.startsWith("p.")) "/v1/me/library/playlists/$playlistId" else catalogPath(playlistId)
        val h = headers(context, needsUser = playlistId.startsWith("p.")) ?: return@withContext null
        val res = SourceHttp.get(API + path, h)
        res.json?.optJSONArray("data")?.optJSONObject(0)?.optJSONObject("attributes")?.optString("name")?.ifBlank { null }
    }

    override suspend fun playlists(context: Context): SourceResult<List<SourcePlaylist>> = withContext(Dispatchers.IO) {
        val h = headers(context, needsUser = true) ?: return@withContext notConnected()
        val out = mutableListOf<SourcePlaylist>()
        val err = paged("/v1/me/library/playlists?limit=100", h) { item ->
            val a = item.optJSONObject("attributes") ?: return@paged
            out += SourcePlaylist(
                id = item.optString("id"),
                name = a.optString("name", "Apple Music playlist"),
                coverUrl = artwork(a),
            )
        }
        err ?: SourceResult.Ok(out)
    }

    override suspend fun playlistTracks(context: Context, playlistId: String): SourceResult<List<SourceTrack>> =
        withContext(Dispatchers.IO) {
            val isLibrary = playlistId.startsWith("p.")
            val h = headers(context, needsUser = isLibrary) ?: return@withContext notConnected()
            val path = if (isLibrary) "/v1/me/library/playlists/$playlistId/tracks?limit=100&include=catalog"
            else catalogPath(playlistId) + "/tracks?limit=100"
            collectSongs(path, h)
        }

    override suspend fun likedTracks(context: Context): SourceResult<List<SourceTrack>> = withContext(Dispatchers.IO) {
        val h = headers(context, needsUser = true) ?: return@withContext notConnected()
        collectSongs("/v1/me/library/songs?limit=100&include=catalog", h)
    }

    // ---- internals -----------------------------------------------------------------------------------------

    private fun collectSongs(firstPath: String, h: Map<String, String>): SourceResult<List<SourceTrack>> {
        val out = mutableListOf<SourceTrack>()
        val err = paged(firstPath, h) { item -> parseSong(item)?.let { out += it } }
        return err ?: SourceResult.Ok(out)
    }

    private fun paged(firstPath: String, h: Map<String, String>, onItem: (JSONObject) -> Unit): SourceResult.Err? {
        var path: String? = firstPath
        var pages = 0
        while (path != null && pages++ < 200) {
            val res = SourceHttp.get(API + path, h)
            val json = res.json ?: return SourceResult.Err(SourceHttp.reason(displayName, res.status))
            val data = json.optJSONArray("data") ?: break
            for (i in 0 until data.length()) data.optJSONObject(i)?.let(onItem)
            path = json.optString("next", "").takeIf { it.startsWith("/") }
        }
        return null
    }

    private fun parseSong(item: JSONObject): SourceTrack? {
        val type = item.optString("type")
        if (type != "songs" && type != "library-songs") return null
        val a = item.optJSONObject("attributes") ?: return null
        val catalog = item.optJSONObject("relationships")?.optJSONObject("catalog")
            ?.optJSONArray("data")?.optJSONObject(0)
        val catalogAttrs = catalog?.optJSONObject("attributes")
        return SourceTrack(
            sourceId = catalog?.optString("id")?.ifBlank { null } ?: item.optString("id"),
            title = a.optString("name", "").ifBlank { return null },
            artist = a.optString("artistName", ""),
            album = a.optString("albumName", ""),
            durationSeconds = a.optInt("durationInMillis", 0) / 1000,
            isrc = a.optString("isrc", "").ifBlank { catalogAttrs?.optString("isrc", "").orEmpty() },
            coverUrl = artwork(a),
        )
    }

    private fun artwork(attrs: JSONObject): String =
        attrs.optJSONObject("artwork")?.optString("url", "").orEmpty()
            .replace("{w}", "600").replace("{h}", "600").replace("{f}", "jpg")

    private fun catalogPath(id: String): String {
        val sf = id.substringBefore('/', defaultStorefront())
        return "/v1/catalog/$sf/playlists/${id.substringAfter('/')}"
    }

    private suspend fun headers(context: Context, needsUser: Boolean): Map<String, String>? {
        val devToken = resolveDeveloperToken(context) ?: return null
        val h = mutableMapOf(
            "Authorization" to "Bearer $devToken",
            "Origin" to "https://music.apple.com",
            "Referer" to "https://music.apple.com/",
        )
        val user = SourceTokenStore.get(context, TOKEN_USER)
        if (needsUser && user == null) return null
        if (user != null) h["Music-User-Token"] = user
        return h
    }

    /**
     * Fetches the public MusicKit JWT embedded in Apple Music's web player bundle so catalog & MusicKit JS
     * authorization work out of the box without requiring manual build-time key injection.
     */
    private fun fetchPublicWebDeveloperToken(): String? = runCatching {
        val html = fetchText("https://music.apple.com/us/browse") ?: return@runCatching null
        val jwtRegex = Regex("""eyJh[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}\.[A-Za-z0-9_-]{20,}""")
        jwtRegex.find(html)?.value?.let { return@runCatching it }

        val scriptRegex = Regex("""(?:src|href)="(/assets/index[^"]*\.js)"""")
        val scriptPath = scriptRegex.find(html)?.groupValues?.get(1) ?: return@runCatching null
        val js = fetchText("https://music.apple.com$scriptPath") ?: return@runCatching null
        jwtRegex.find(js)?.value
    }.getOrNull()

    private fun fetchText(url: String): String? = runCatching {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8_000
            readTimeout = 10_000
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
            )
        }
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun defaultStorefront() = Locale.getDefault().country.lowercase().ifBlank { "no" }

    private fun notConnected() = SourceResult.Err(tr("Not connected to Apple Music — connect again"))
}
