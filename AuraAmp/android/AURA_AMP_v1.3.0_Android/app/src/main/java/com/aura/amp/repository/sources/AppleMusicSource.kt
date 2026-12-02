package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/**
 * Apple Music API as a catalog source.
 *
 * - Public catalog playlists (share links) need only the developer token from `local.properties`.
 * - The user's library needs a Music User Token as well, obtained through MusicKit JS in [AppleMusicAuthActivity]
 *   and stored encrypted. Library songs carry no ISRC themselves, so `include=catalog` pulls it from the catalog.
 */
object AppleMusicSource : MusicSource {
    override val key = "apple_music"
    override val displayName = "Apple Music"
    override val likedLabel = "Library songs"
    private const val API = "https://api.music.apple.com"
    private const val TOKEN_USER = "apple.music_user_token"
    private const val TOKEN_STOREFRONT = "apple.storefront"

    val developerToken: String get() = BuildConfig.APPLE_MUSIC_DEVELOPER_TOKEN

    override fun isConfigured() = developerToken.isNotBlank()
    override fun isConnected(context: Context) = isConfigured() && SourceTokenStore.get(context, TOKEN_USER) != null

    fun saveUserToken(context: Context, token: String) {
        SourceTokenStore.put(context, TOKEN_USER, token)
        SourceTokenStore.put(context, TOKEN_STOREFRONT, null) // re-read for the (possibly different) account
    }

    override fun disconnect(context: Context) = SourceTokenStore.clear(context, TOKEN_USER, TOKEN_STOREFRONT)

    // Catalog: music.apple.com/no/playlist/name/pl.xxxx — library: music.apple.com/library/playlist/p.xxxx
    override fun playlistIdFromLink(link: String): String? {
        val m = Regex("""music\.apple\.com/(?:([a-z]{2})/)?(?:library/)?playlist/(?:[^/?#]+/)?((?:pl|p)\.[A-Za-z0-9._-]+)""")
            .find(link) ?: return null
        val storefront = m.groupValues[1].ifBlank { defaultStorefront() }
        // Encode the storefront into the id so playlistTracks knows which catalog to read.
        return if (m.groupValues[2].startsWith("pl.")) "$storefront/${m.groupValues[2]}" else m.groupValues[2]
    }

    override suspend fun playlistName(context: Context, playlistId: String): String? = withContext(Dispatchers.IO) {
        val path = if (playlistId.startsWith("p.")) "/v1/me/library/playlists/$playlistId" else catalogPath(playlistId)
        val res = SourceHttp.get(API + path, headers(context, needsUser = playlistId.startsWith("p.")) ?: return@withContext null)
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

    /** Follows Apple's relative `next` paths. Returns an error result, or null when every page was read. */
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
        if (type != "songs" && type != "library-songs") return null // music videos etc.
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

    /** "no/pl.xxx" → /v1/catalog/no/playlists/pl.xxx */
    private fun catalogPath(id: String): String {
        val sf = id.substringBefore('/', defaultStorefront())
        return "/v1/catalog/$sf/playlists/${id.substringAfter('/')}"
    }

    private fun headers(context: Context, needsUser: Boolean): Map<String, String>? {
        if (!isConfigured()) return null
        val h = mutableMapOf("Authorization" to "Bearer $developerToken")
        val user = SourceTokenStore.get(context, TOKEN_USER)
        if (needsUser && user == null) return null
        if (user != null) h["Music-User-Token"] = user
        return h
    }

    private fun defaultStorefront() = Locale.getDefault().country.lowercase().ifBlank { "no" }

    private fun notConnected() = SourceResult.Err(
        if (!isConfigured()) "Apple Music needs a developer token in this build" else tr("Not connected to Apple Music — connect again")
    )
}
