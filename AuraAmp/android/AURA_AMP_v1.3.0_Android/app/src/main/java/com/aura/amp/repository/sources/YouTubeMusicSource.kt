package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import android.content.Context
import com.aura.amp.BuildConfig
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * YouTube Music as a catalog source, through the official YouTube Data API v3 (YouTube Music has no API of its own;
 * its playlists and likes are YouTube playlists and video ratings).
 *
 * - Public playlist links work with the build's YOUTUBE_API_KEY.
 * - The account part uses Google's AuthorizationClient for `youtube.readonly`; that needs an OAuth client of type
 *   Android (package `com.aura.amp` + the signing SHA-1) in the same Google Cloud project as the API key.
 *
 * YouTube rows have no ISRC, so artist/title are recovered from the video title and channel ("Artist - Topic").
 */
object YouTubeMusicSource : MusicSource {
    override val key = "youtube_music"
    override val displayName = "YouTube Music"
    override val likedLabel = "Liked music"
    private const val API = "https://www.googleapis.com/youtube/v3"
    private const val PREF = "aura_source_youtube"
    private const val PREF_CONNECTED = "connected"
    const val SCOPE = "https://www.googleapis.com/auth/youtube.readonly"

    override fun isConfigured() = BuildConfig.YOUTUBE_API_KEY.isNotBlank()
    override fun isConnected(context: Context) =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(PREF_CONNECTED, false)

    fun authorizationRequest(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Called by the UI after Google's consent screen (or a silent grant) returned an access token. */
    fun markConnected(context: Context, connected: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putBoolean(PREF_CONNECTED, connected).apply()
    }

    override fun disconnect(context: Context) = markConnected(context, false)

    override fun playlistIdFromLink(link: String): String? {
        if (!Regex("""(?:^|//)(?:www\.|m\.|music\.)?(?:youtube\.com|youtu\.be)/""").containsMatchIn(link)) return null
        return Regex("""[?&]list=([A-Za-z0-9_-]{2,64})""").find(link)?.groupValues?.get(1)
    }

    override suspend fun playlistName(context: Context, playlistId: String): String? = withContext(Dispatchers.IO) {
        val auth = auth(context, requireAccount = false) ?: return@withContext null
        SourceHttp.get(url("playlists", "part=snippet&id=${enc(playlistId)}", auth), auth.headers).json
            ?.optJSONArray("items")?.optJSONObject(0)?.optJSONObject("snippet")?.optString("title")?.ifBlank { null }
    }

    override suspend fun playlists(context: Context): SourceResult<List<SourcePlaylist>> = withContext(Dispatchers.IO) {
        val auth = auth(context, requireAccount = true) ?: return@withContext notConnected()
        val out = mutableListOf<SourcePlaylist>()
        var page: String? = ""
        while (page != null) {
            val res = SourceHttp.get(url("playlists", "part=snippet,contentDetails&mine=true&maxResults=50" + pageParam(page), auth), auth.headers)
            val json = res.json ?: return@withContext SourceResult.Err(SourceHttp.reason(displayName, res.status))
            val items = json.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val p = items!!.optJSONObject(i) ?: continue
                val sn = p.optJSONObject("snippet") ?: continue
                out += SourcePlaylist(
                    id = p.optString("id"),
                    name = sn.optString("title", "YouTube playlist"),
                    trackCount = p.optJSONObject("contentDetails")?.optInt("itemCount", 0) ?: 0,
                    coverUrl = thumb(sn),
                )
            }
            page = json.optString("nextPageToken", "").ifBlank { null }
        }
        SourceResult.Ok(out)
    }

    override suspend fun playlistTracks(context: Context, playlistId: String): SourceResult<List<SourceTrack>> =
        withContext(Dispatchers.IO) {
            val auth = auth(context, requireAccount = false) ?: return@withContext notConnected()
            val rows = mutableListOf<Triple<String, String, String>>() // videoId, title, channel
            val covers = mutableMapOf<String, String>()
            var page: String? = ""
            while (page != null) {
                val res = SourceHttp.get(
                    url("playlistItems", "part=snippet,contentDetails&maxResults=50&playlistId=${enc(playlistId)}" + pageParam(page), auth),
                    auth.headers,
                )
                val json = res.json ?: return@withContext SourceResult.Err(SourceHttp.reason(displayName, res.status))
                val items = json.optJSONArray("items")
                for (i in 0 until (items?.length() ?: 0)) {
                    val it = items!!.optJSONObject(i) ?: continue
                    val sn = it.optJSONObject("snippet") ?: continue
                    val videoId = it.optJSONObject("contentDetails")?.optString("videoId").orEmpty()
                    val title = sn.optString("title", "")
                    if (videoId.isBlank() || title == "Deleted video" || title == "Private video") continue
                    rows += Triple(videoId, title, sn.optString("videoOwnerChannelTitle", ""))
                    covers[videoId] = thumb(sn)
                }
                page = json.optString("nextPageToken", "").ifBlank { null }
            }
            val durations = durations(rows.map { it.first }, auth)
            SourceResult.Ok(rows.map { (id, title, channel) -> toSourceTrack(id, title, channel, durations[id] ?: 0, covers[id].orEmpty()) })
        }

    /** Liked videos in the Music category (what YouTube Music shows as liked songs). */
    override suspend fun likedTracks(context: Context): SourceResult<List<SourceTrack>> = withContext(Dispatchers.IO) {
        val auth = auth(context, requireAccount = true) ?: return@withContext notConnected()
        val out = mutableListOf<SourceTrack>()
        var page: String? = ""
        while (page != null) {
            val res = SourceHttp.get(url("videos", "part=snippet,contentDetails&myRating=like&maxResults=50" + pageParam(page), auth), auth.headers)
            val json = res.json ?: return@withContext SourceResult.Err(SourceHttp.reason(displayName, res.status))
            val items = json.optJSONArray("items")
            for (i in 0 until (items?.length() ?: 0)) {
                val v = items!!.optJSONObject(i) ?: continue
                val sn = v.optJSONObject("snippet") ?: continue
                if (sn.optString("categoryId") != "10") continue
                out += toSourceTrack(
                    v.optString("id"), sn.optString("title", ""), sn.optString("channelTitle", ""),
                    isoDurationSeconds(v.optJSONObject("contentDetails")?.optString("duration").orEmpty()), thumb(sn),
                )
            }
            page = json.optString("nextPageToken", "").ifBlank { null }
        }
        SourceResult.Ok(out)
    }

    // ---- title parsing -------------------------------------------------------------------------------------

    /** "Artist - Topic" channels carry the clean song title; otherwise titles are usually "Artist - Song (Official Video)". */
    internal fun toSourceTrack(videoId: String, rawTitle: String, channel: String, seconds: Int, cover: String): SourceTrack {
        val cleanChannel = channel
            .replace(Regex("""\s+-\s+Topic$"""), "")
            .replace(Regex("""VEVO$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*(?:Official)?\s*(?:Music|Channel)?$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val isTopic = channel.endsWith(" - Topic")
        val title = DeezerMatcher.cleanTitle(rawTitle.replace(Regex("""\s*[|｜].*$"""), ""))
        val dash = Regex("""\s+[-–—]\s+""").find(title)
        val (artist, song) = when {
            isTopic || dash == null -> cleanChannel to title
            else -> title.substring(0, dash.range.first).trim() to title.substring(dash.range.last + 1).trim()
        }
        return SourceTrack(
            sourceId = videoId, title = song.trim('"', '\'', ' '), artist = artist.ifBlank { cleanChannel },
            durationSeconds = seconds, coverUrl = cover,
        )
    }

    // ---- internals -----------------------------------------------------------------------------------------

    private class Auth(val headers: Map<String, String>, val apiKey: String?)

    /**
     * Account calls use a fresh OAuth token from Google Play services (granted silently once the user consented);
     * public calls fall back to the API key. Null when neither is available.
     */
    private fun auth(context: Context, requireAccount: Boolean): Auth? {
        if (isConnected(context)) {
            val token = try {
                val result: AuthorizationResult = Tasks.await(
                    Identity.getAuthorizationClient(context.applicationContext).authorize(authorizationRequest()),
                    15, TimeUnit.SECONDS,
                )
                if (result.hasResolution()) null else result.accessToken
            } catch (_: Exception) { null }
            if (token != null) return Auth(mapOf("Authorization" to "Bearer $token"), null)
            if (requireAccount) { markConnected(context, false); return null }
        }
        if (requireAccount || !isConfigured()) return null
        return Auth(emptyMap(), BuildConfig.YOUTUBE_API_KEY)
    }

    private fun url(endpoint: String, query: String, auth: Auth) =
        "$API/$endpoint?$query" + (auth.apiKey?.let { "&key=${enc(it)}" } ?: "")

    private fun durations(ids: List<String>, auth: Auth): Map<String, Int> {
        val out = mutableMapOf<String, Int>()
        ids.distinct().chunked(50).forEach { chunk ->
            val json: JSONObject = SourceHttp.get(url("videos", "part=contentDetails&id=${chunk.joinToString(",")}", auth), auth.headers).json
                ?: return@forEach
            val items = json.optJSONArray("items") ?: return@forEach
            for (i in 0 until items.length()) {
                val v = items.optJSONObject(i) ?: continue
                out[v.optString("id")] = isoDurationSeconds(v.optJSONObject("contentDetails")?.optString("duration").orEmpty())
            }
        }
        return out
    }

    /** ISO-8601 "PT1H2M3S" → seconds. */
    internal fun isoDurationSeconds(iso: String): Int {
        val m = Regex("""^PT(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?$""").find(iso) ?: return 0
        val (h, min, s) = m.destructured
        return (h.toIntOrNull() ?: 0) * 3600 + (min.toIntOrNull() ?: 0) * 60 + (s.toIntOrNull() ?: 0)
    }

    private fun thumb(snippet: JSONObject): String {
        val t = snippet.optJSONObject("thumbnails") ?: return ""
        for (size in listOf("maxres", "standard", "high", "medium", "default")) {
            t.optJSONObject(size)?.optString("url")?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return ""
    }

    private fun pageParam(page: String) = if (page.isBlank()) "" else "&pageToken=${enc(page)}"
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun notConnected() = SourceResult.Err(
        if (!isConfigured()) "YouTube needs YOUTUBE_API_KEY in this build" else tr("Not connected to YouTube — connect again")
    )
}
