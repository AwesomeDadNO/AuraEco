package com.aura.amp.repository

import android.content.Context
import android.text.Html
import com.aura.amp.BuildConfig
import com.aura.amp.data.ArtistEvent
import com.aura.amp.data.ArtistLinks
import com.aura.amp.data.MusicVideo
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Artist-page extras that Deezer doesn't have: music videos (YouTube Data API v3), concerts (Ticketmaster
 * Discovery API) and the official website (MusicBrainz). Keys come from BuildConfig (local.properties); a section
 * is simply empty when its key is missing. All calls are blocking — run on an IO dispatcher.
 */
object ArtistExtrasApi {
    private const val PREFS = "aura_artist_cache"
    private const val VIDEO_TTL_MS = 3L * 24 * 60 * 60 * 1000   // YouTube search costs 100 of 10 000 daily units
    private const val LINKS_TTL_MS = 14L * 24 * 60 * 60 * 1000
    private const val EVENTS_TTL_MS = 12L * 60 * 60 * 1000

    val hasYouTube get() = BuildConfig.YOUTUBE_API_KEY.isNotBlank()
    val hasTicketmaster get() = BuildConfig.TICKETMASTER_API_KEY.isNotBlank()

    private fun get(url: String, headers: Map<String, String> = emptyMap()): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 8000; readTimeout = 10000
            setRequestProperty("User-Agent", "AURA-AMP/2.0 ( android music player )")
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
    } catch (_: Exception) { null }

    private fun cached(context: Context, key: String, ttl: Long, load: () -> String?): String? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val at = prefs.getLong("$key@t", 0)
        val hit = prefs.getString(key, null)
        if (hit != null && System.currentTimeMillis() - at < ttl) return hit
        val fresh = load() ?: return hit // offline / quota exhausted: fall back to stale cache
        prefs.edit().putString(key, fresh).putLong("$key@t", System.currentTimeMillis()).apply()
        return fresh
    }

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    // ----- YouTube --------------------------------------------------------------------------------------------

    fun musicVideos(context: Context, artist: String): List<MusicVideo> {
        if (!hasYouTube || artist.isBlank()) return emptyList()
        val json = cached(context, "yt:" + norm(artist), VIDEO_TTL_MS) {
            val q = URLEncoder.encode("$artist official music video", "UTF-8")
            get("https://www.googleapis.com/youtube/v3/search?part=snippet&type=video&videoCategoryId=10" +
                "&maxResults=25&order=relevance&q=$q&key=${BuildConfig.YOUTUBE_API_KEY}",
                mapOf("X-Android-Package" to context.packageName))
        } ?: return emptyList()
        val out = mutableListOf<MusicVideo>()
        try {
            val items = JSONObject(json).optJSONArray("items") ?: return out
            val a = norm(artist)
            for (i in 0 until items.length()) {
                val it = items.getJSONObject(i)
                val id = it.optJSONObject("id")?.optString("videoId").orEmpty()
                val sn = it.optJSONObject("snippet") ?: continue
                val title = Html.fromHtml(sn.optString("title"), Html.FROM_HTML_MODE_LEGACY).toString()
                val channel = sn.optString("channelTitle")
                // Keep videos that are clearly this artist's (name in title or channel).
                if (id.isBlank() || (a !in norm(title) && a !in norm(channel))) continue
                val thumbs = sn.optJSONObject("thumbnails")
                val thumb = (thumbs?.optJSONObject("high") ?: thumbs?.optJSONObject("medium") ?: thumbs?.optJSONObject("default"))?.optString("url").orEmpty()
                out.add(MusicVideo(id, title, thumb, channel, sn.optString("publishedAt").take(10)))
            }
        } catch (_: Exception) {}
        return out
    }

    // ----- Ticketmaster ---------------------------------------------------------------------------------------

    fun events(context: Context, artist: String): List<ArtistEvent> {
        if (!hasTicketmaster || artist.isBlank()) return emptyList()
        val json = cached(context, "tm:" + norm(artist), EVENTS_TTL_MS) {
            val q = URLEncoder.encode(artist, "UTF-8")
            get("https://app.ticketmaster.com/discovery/v2/events.json?keyword=$q&classificationName=music" +
                "&sort=date,asc&size=50&apikey=${BuildConfig.TICKETMASTER_API_KEY}")
        } ?: return emptyList()
        val out = mutableListOf<ArtistEvent>()
        try {
            val events = JSONObject(json).optJSONObject("_embedded")?.optJSONArray("events") ?: return out
            val a = norm(artist)
            for (i in 0 until events.length()) {
                val e = events.getJSONObject(i)
                val emb = e.optJSONObject("_embedded")
                // Only events where this artist is actually one of the performers.
                val performers = emb?.optJSONArray("attractions") ?: JSONArray()
                if ((0 until performers.length()).none { norm(performers.getJSONObject(it).optString("name")) == a }) continue
                val venue = emb?.optJSONArray("venues")?.optJSONObject(0)
                val start = e.optJSONObject("dates")?.optJSONObject("start")
                out.add(
                    ArtistEvent(
                        name = e.optString("name"),
                        date = start?.optString("localDate").orEmpty(),
                        time = start?.optString("localTime").orEmpty().take(5),
                        venue = venue?.optString("name").orEmpty(),
                        city = venue?.optJSONObject("city")?.optString("name").orEmpty(),
                        country = venue?.optJSONObject("country")?.optString("name").orEmpty(),
                        url = e.optString("url")
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    // ----- MusicBrainz (official website — merch lives there) --------------------------------------------------------------

    fun links(context: Context, artist: String): ArtistLinks {
        if (artist.isBlank()) return ArtistLinks(null)
        val json = cached(context, "mb:" + norm(artist), LINKS_TTL_MS) {
            val q = URLEncoder.encode("artist:\"$artist\"", "UTF-8")
            val search = get("https://musicbrainz.org/ws/2/artist/?query=$q&limit=5&fmt=json") ?: return@cached null
            val arr = JSONObject(search).optJSONArray("artists") ?: return@cached null
            val a = norm(artist)
            val mbid = (0 until arr.length()).map { arr.getJSONObject(it) }
                .firstOrNull { norm(it.optString("name")) == a && it.optInt("score") >= 90 }?.optString("id")
                ?: return@cached "{}"
            Thread.sleep(1100) // MusicBrainz allows 1 request per second
            get("https://musicbrainz.org/ws/2/artist/$mbid?inc=url-rels&fmt=json")
        } ?: return ArtistLinks(null)
        return try {
            val rels = JSONObject(json).optJSONArray("relations") ?: return ArtistLinks(null)
            val home = (0 until rels.length()).map { rels.getJSONObject(it) }
                .firstOrNull { it.optString("type") == "official homepage" && !it.optBoolean("ended", false) }
                ?.optJSONObject("url")?.optString("resource")?.ifBlank { null }
            ArtistLinks(home)
        } catch (_: Exception) { ArtistLinks(null) }
    }
}
