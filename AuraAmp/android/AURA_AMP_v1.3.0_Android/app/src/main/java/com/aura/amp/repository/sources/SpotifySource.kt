package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.repository.SpotifyAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Spotify Web API as a catalog source. Uses the 2026 endpoints: GET /playlists/{id}/items (entries carry "item";
 * "track" is read as a fallback). Apps in Spotify Development Mode may only read playlists the user owns or
 * collaborates on, so followed playlists are listed but marked not importable.
 */
object SpotifySource : MusicSource {
    override val key = "spotify"
    override val displayName = "Spotify"
    private const val API = "https://api.spotify.com/v1"

    override fun isConfigured() = SpotifyAuthManager.CLIENT_ID.isNotBlank()
    override fun isConnected(context: Context) = SpotifyAuthManager.isConnected(context)
    override fun disconnect(context: Context) = SpotifyAuthManager.disconnect(context)

    override fun playlistIdFromLink(link: String): String? =
        Regex("""open\.spotify\.com/(?:intl-[a-z-]+/)?playlist/([A-Za-z0-9]{10,40})""").find(link)?.groupValues?.get(1)
            ?: Regex("""^spotify:playlist:([A-Za-z0-9]{10,40})$""").find(link)?.groupValues?.get(1)

    override suspend fun playlistName(context: Context, playlistId: String): String? = withContext(Dispatchers.IO) {
        val token = SpotifyAuthManager.accessToken(context) ?: return@withContext null
        SourceHttp.get("$API/playlists/$playlistId?fields=name", auth(token)).json?.optString("name")?.ifBlank { null }
    }

    override suspend fun playlists(context: Context): SourceResult<List<SourcePlaylist>> = withContext(Dispatchers.IO) {
        val token = SpotifyAuthManager.accessToken(context) ?: return@withContext notConnected()
        val me = SourceHttp.get("$API/me", auth(token))
        if (me.json == null) return@withContext SourceResult.Err(SourceHttp.reason(displayName, me.status))
        val myId = me.json.optString("id", "")

        val out = mutableListOf<SourcePlaylist>()
        var url: String? = "$API/me/playlists?limit=50"
        while (url != null) {
            val res = SourceHttp.get(url, auth(token))
            val json = res.json ?: return@withContext SourceResult.Err(SourceHttp.reason(displayName, res.status))
            val items = json.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val pl = items.optJSONObject(i) ?: continue
                val id = pl.optString("id", "").ifBlank { null } ?: continue
                // Feb 2026: the playlist's "tracks" object was renamed "items".
                val total = (pl.optJSONObject("items") ?: pl.optJSONObject("tracks"))?.optInt("total", 0) ?: 0
                val owner = pl.optJSONObject("owner")?.optString("id", "").orEmpty()
                val importable = pl.optBoolean("collaborative", false) || (myId.isNotBlank() && owner == myId)
                out += SourcePlaylist(
                    id = id, name = pl.optString("name", "Spotify playlist"), trackCount = total,
                    coverUrl = pl.optJSONArray("images")?.optJSONObject(0)?.optString("url", "").orEmpty(),
                    importable = importable,
                    note = if (importable) "" else tr("Followed — Spotify only allows importing your own playlists"),
                )
            }
            url = nextUrl(json)
        }
        SourceResult.Ok(out)
    }

    override suspend fun playlistTracks(context: Context, playlistId: String): SourceResult<List<SourceTrack>> =
        pagedTracks(context, "$API/playlists/$playlistId/items?limit=50&additional_types=track")

    override suspend fun likedTracks(context: Context): SourceResult<List<SourceTrack>> =
        pagedTracks(context, "$API/me/tracks?limit=50")

    private suspend fun pagedTracks(context: Context, firstUrl: String): SourceResult<List<SourceTrack>> = withContext(Dispatchers.IO) {
        val token = SpotifyAuthManager.accessToken(context) ?: return@withContext notConnected()
        val out = mutableListOf<SourceTrack>()
        var url: String? = firstUrl
        while (url != null) {
            val res = SourceHttp.get(url, auth(token))
            val json = res.json ?: return@withContext SourceResult.Err(SourceHttp.reason(displayName, res.status))
            val items = json.optJSONArray("items") ?: break
            for (i in 0 until items.length()) {
                val entry = items.optJSONObject(i) ?: continue
                val t = entry.optJSONObject("item") ?: entry.optJSONObject("track") ?: continue
                parseTrack(t)?.let { out += it }
            }
            url = nextUrl(json)
        }
        SourceResult.Ok(out)
    }

    private fun parseTrack(t: JSONObject): SourceTrack? {
        if (t.optString("type", "track") != "track") return null // podcast episodes
        if (t.optBoolean("is_local", false)) return null          // user's local files: nothing to match against
        val title = t.optString("name", "").ifBlank { return null }
        val artists = t.optJSONArray("artists")
        val artist = (0 until (artists?.length() ?: 0))
            .mapNotNull { artists?.optJSONObject(it)?.optString("name")?.ifBlank { null } }
            .joinToString(", ")
        val album = t.optJSONObject("album")
        return SourceTrack(
            sourceId = t.optString("id", ""),
            title = title,
            artist = artist,
            album = album?.optString("name", "").orEmpty(),
            durationSeconds = t.optInt("duration_ms", 0) / 1000,
            isrc = t.optJSONObject("external_ids")?.optString("isrc", "").orEmpty(),
            coverUrl = album?.optJSONArray("images")?.optJSONObject(0)?.optString("url", "").orEmpty(),
        )
    }

    private fun nextUrl(json: JSONObject) = json.optString("next", "").takeIf { it.startsWith("http") }
    private fun auth(token: String) = mapOf("Authorization" to "Bearer $token")
    private fun notConnected() = SourceResult.Err("Not connected to Spotify — connect again")
}
