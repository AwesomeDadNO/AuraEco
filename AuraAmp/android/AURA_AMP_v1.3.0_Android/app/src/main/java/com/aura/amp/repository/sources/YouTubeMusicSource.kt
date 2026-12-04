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
 * Supports TWO ways to connect:
 * 1. Google OAuth (`AuthorizationClient` for `youtube.readonly`) when an Android OAuth client is configured.
 * 2. Direct YouTube Channel / Handle connect (`@handle`, channel URL, or `UC...` ID) using `YOUTUBE_API_KEY`,
 *    which lists the user's public/shared playlists immediately without requiring Google Cloud SHA-1 OAuth setup.
 */
object YouTubeMusicSource : MusicSource {
    override val key = "youtube_music"
    override val displayName = "YouTube Music"
    override val likedLabel = "Liked music"
    private const val API = "https://www.googleapis.com/youtube/v3"
    private const val PREF = "aura_source_youtube"
    private const val PREF_CONNECTED = "connected"
    private const val PREF_CHANNEL_ID = "channel_id"
    private const val PREF_CHANNEL_TITLE = "channel_title"
    const val SCOPE = "https://www.googleapis.com/auth/youtube.readonly"

    override fun isConfigured() = BuildConfig.YOUTUBE_API_KEY.isNotBlank()

    override fun isConnected(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        return prefs.getBoolean(PREF_CONNECTED, false) || !prefs.getString(PREF_CHANNEL_ID, null).isNullOrBlank()
    }

    fun isOAuthConnected(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(PREF_CONNECTED, false)

    fun connectedChannelTitle(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(PREF_CHANNEL_TITLE, "").orEmpty()

    fun connectedChannelId(context: Context): String =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(PREF_CHANNEL_ID, "").orEmpty()

    fun authorizationRequest(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** Called by the UI after Google's consent screen (or a silent grant) returned an access token. */
    fun markConnected(context: Context, connected: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(PREF_CONNECTED, connected)
            .apply()
    }

    /**
     * Connect using a YouTube handle (`@username`), channel URL (`youtube.com/@...` or `youtube.com/channel/UC...`),
     * channel ID (`UC...`), or channel search name via `YOUTUBE_API_KEY`.
     */
    suspend fun connectByChannelInput(context: Context, rawInput: String): SourceResult<String> = withContext(Dispatchers.IO) {
        if (!isConfigured()) return@withContext notConnected()
        val input = rawInput.trim()
        if (input.isBlank()) return@withContext SourceResult.Err("Skriv inn YouTube-brukernavn (@handle) eller kanal-URL")

        val keyAuth = Auth(emptyMap(), BuildConfig.YOUTUBE_API_KEY)

        // Extract channel ID or handle from URL if pasted
        val channelIdMatch = Regex("""(?:youtube\.com|music\.youtube\.com)/channel/(UC[A-Za-z0-9_-]{10,})""").find(input)
        val handleUrlMatch = Regex("""(?:youtube\.com|music\.youtube\.com)/@([A-Za-z0-9._-]+)""").find(input)
        val directChannelId = when {
            channelIdMatch != null -> channelIdMatch.groupValues[1]
            input.startsWith("UC") && input.length >= 16 && !input.contains(" ") -> input
            else -> null
        }
        val handle = when {
            handleUrlMatch != null -> handleUrlMatch.groupValues[1]
            input.startsWith("@") -> input.removePrefix("@").substringBefore("/").substringBefore("?")
            else -> null
        }

        var resolvedId: String? = null
        var resolvedTitle: String? = null

        // 1. Direct channel ID lookup
        if (directChannelId != null) {
            val res = SourceHttp.get(url("channels", "part=snippet&id=${enc(directChannelId)}", keyAuth), emptyMap())
            val item = res.json?.optJSONArray("items")?.optJSONObject(0)
            if (item != null) {
                resolvedId = item.optString("id")
                resolvedTitle = item.optJSONObject("snippet")?.optString("title", directChannelId)
            }
        }

        // 2. Handle lookup (@username)
        if (resolvedId == null) {
            val candidateHandle = (handle ?: input.removePrefix("@")).trim()
            if (candidateHandle.isNotBlank() && !candidateHandle.contains(" ")) {
                val res = SourceHttp.get(url("channels", "part=snippet&forHandle=${enc(candidateHandle)}", keyAuth), emptyMap())
                val item = res.json?.optJSONArray("items")?.optJSONObject(0)
                if (item != null) {
                    resolvedId = item.optString("id")
                    resolvedTitle = item.optJSONObject("snippet")?.optString("title", "@$candidateHandle")
                }
            }
        }

        // 3. Fallback search by channel name
        if (resolvedId == null) {
            val res = SourceHttp.get(url("search", "part=snippet&type=channel&maxResults=1&q=${enc(input)}", keyAuth), emptyMap())
            val item = res.json?.optJSONArray("items")?.optJSONObject(0)
            val cid = item?.optJSONObject("snippet")?.optString("channelId")
                ?.ifBlank { item.optJSONObject("id")?.optString("channelId").orEmpty() }
            if (!cid.isNullOrBlank()) {
                resolvedId = cid
                resolvedTitle = item.optJSONObject("snippet")?.optString("title", input)
            }
        }

        if (resolvedId.isNullOrBlank()) {
            return@withContext SourceResult.Err("Fant ingen YouTube-kanal for \"$input\". Prøv @brukernavn eller kanal-URL.")
        }

        val finalTitle = resolvedTitle?.ifBlank { input } ?: input
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putString(PREF_CHANNEL_ID, resolvedId)
            .putString(PREF_CHANNEL_TITLE, finalTitle)
            .apply()
        SourceResult.Ok(finalTitle)
    }

    override fun disconnect(context: Context) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
            .putBoolean(PREF_CONNECTED, false)
            .remove(PREF_CHANNEL_ID)
            .remove(PREF_CHANNEL_TITLE)
            .apply()
    }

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
        val oauthAuth = if (isOAuthConnected(context)) auth(context, requireAccount = true) else null
        val channelId = connectedChannelId(context)
        val (effectiveAuth, filterParam) = when {
            oauthAuth != null -> oauthAuth to "mine=true"
            channelId.isNotBlank() && isConfigured() -> Auth(emptyMap(), BuildConfig.YOUTUBE_API_KEY) to "channelId=${enc(channelId)}"
            else -> return@withContext notConnected()
        }

        val out = mutableListOf<SourcePlaylist>()
        var page: String? = ""
        while (page != null) {
            val res = SourceHttp.get(
                url("playlists", "part=snippet,contentDetails&$filterParam&maxResults=50" + pageParam(page), effectiveAuth),
                effectiveAuth.headers
            )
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

    /** Liked videos in the Music category (requires OAuth; channel-handle mode directs users to playlists). */
    override suspend fun likedTracks(context: Context): SourceResult<List<SourceTrack>> = withContext(Dispatchers.IO) {
        if (!isOAuthConnected(context)) {
            return@withContext SourceResult.Err(
                "Likte videoer krever Google OAuth. Importer dine offentlige/delte spillelister eller lim inn spillelistelenke over."
            )
        }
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

    private fun auth(context: Context, requireAccount: Boolean): Auth? {
        if (isOAuthConnected(context)) {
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
