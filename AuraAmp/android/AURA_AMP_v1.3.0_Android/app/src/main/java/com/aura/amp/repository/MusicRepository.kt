package com.aura.amp.repository

import com.aura.amp.i18n.tr

import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object MusicRepository {

    private fun httpGet(urlString: String): String {
        val url = URL(urlString)
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "AURA-AMP/2.0")
        return conn.inputStream.bufferedReader().use { it.readText() }
    }

    private val categoryCache = java.util.concurrent.ConcurrentHashMap<String, List<Track>>()

    suspend fun fetchTrendingTracks(): List<Track> = withContext(Dispatchers.IO) {
        DeezerApi.chartTracks(chartId = "0", limit = 50).take(50)
    }

    /**
     * Fetches real tracks for a Home category pill (Rock, Pop, Rap, Party, Trance, Dance, House, EDM, Metal)
     * using Deezer's genre charts and targeted searches, cached per category for instant switching.
     */
    suspend fun fetchCategoryTracks(category: String): List<Track> = withContext(Dispatchers.IO) {
        val key = category.trim().lowercase()
        if (key == "all" || key.isBlank()) return@withContext emptyList()
        categoryCache[key]?.takeIf { it.isNotEmpty() }?.let { return@withContext it }

        val chartGenreId = when (key) {
            "rock" -> "152"
            "pop" -> "132"
            "rap" -> "116"
            "dance" -> "113"
            "edm" -> "106"
            "metal" -> "464"
            else -> null
        }

        val tracks = mutableListOf<Track>()
        if (chartGenreId != null) {
            tracks.addAll(DeezerApi.chartTracks(chartId = chartGenreId, limit = 25))
        }
        if (tracks.size < 15) {
            val searchQuery = when (key) {
                "rock" -> "rock classics hits"
                "pop" -> "pop hits top"
                "rap" -> "rap hip hop hits"
                "party" -> "party dance club hits"
                "trance" -> "trance uplifting armin tiesto"
                "dance" -> "dance club hits"
                "house" -> "house music deep tech house"
                "edm" -> "edm festival electronic dance"
                "metal" -> "heavy metal rock"
                else -> category
            }
            tracks.addAll(DeezerApi.searchTracks(searchQuery, limit = 25))
        }

        val distinct = tracks.distinctBy { it.id }.take(20)
        if (distinct.isNotEmpty()) categoryCache[key] = distinct
        distinct
    }

    suspend fun fetchTop50Norway(albumsAndEps: Boolean): List<Track> = withContext(Dispatchers.IO) {
        if (!albumsAndEps) return@withContext DeezerApi.chartTracks(chartId = NORWAY_DEEZER_CHART_ID, limit = 50).take(50)
        val chartAlbums = DeezerApi.chartAlbums(chartId = NORWAY_DEEZER_CHART_ID, limit = 50)
        if (chartAlbums.size >= 50) return@withContext chartAlbums.take(50)

        val albumsRepresentedInNorwayChart = DeezerApi.chartAlbumsFromTracks(NORWAY_DEEZER_CHART_ID, 50)
        val ranked = (chartAlbums + albumsRepresentedInNorwayChart).distinctBy { it.id }
        if (ranked.size >= 50) return@withContext ranked.take(50)

        // Some country chart album feeds return fewer than 50 rows; fill the remaining places from artists charting in Norway.
        val localArtists = DeezerApi.chartArtists(chartId = NORWAY_DEEZER_CHART_ID, limit = 4)
        val localReleases = coroutineScope {
            localArtists.map { artist -> async { DeezerApi.latestArtistReleases(artist.id, artist.name) } }.awaitAll()
        }.flatten().map { it.asAlbumTrack() }
        (ranked + localReleases).distinctBy { it.id }.take(50)
    }

    /** Artist radios provide Deezer's own recommendation feed; liked artists seed the results. */
    suspend fun fetchAuraRecommendations(seedArtistNames: List<String>): List<Track> = withContext(Dispatchers.IO) {
        val seeds = if (seedArtistNames.isNotEmpty()) seedArtistNames.distinct().take(3)
        else DeezerApi.chartArtists(limit = 3).map { it.name }
        val result = mutableListOf<Track>()
        for (artistName in seeds) {
            val artistId = DeezerApi.findArtistId(artistName) ?: continue
            result += DeezerApi.artistRadio(artistId, limit = 50)
            if (result.distinctBy { it.id }.size >= 50) break
        }
        val distinct = result.distinctBy { it.id }.take(50)
        if (distinct.size >= 50) distinct else (distinct + DeezerApi.chartTracks("0", 50))
            .distinctBy { it.id }.take(50)
    }

    /** Use Deezer's editorial feed when populated; otherwise date-sort recent releases from chart artists. */
    suspend fun fetchLatestDeezerReleases(): List<Track> = withContext(Dispatchers.IO) {
        val editorial = DeezerApi.editorialReleases(countryId = NORWAY_DEEZER_CHART_ID, limit = 50)
        if (editorial.size >= 50) return@withContext editorial.take(50)

        val artists = DeezerApi.chartArtists(chartId = "0", limit = 12)
        val releasesByArtist = coroutineScope {
            artists.map { artist -> async { DeezerApi.latestArtistReleases(artist.id, artist.name) } }.awaitAll()
        }
        val latest = releasesByArtist.flatten()
            .distinctBy { it.id }
            .sortedByDescending { it.releaseDate }
            .map { it.asAlbumTrack() }
        if (latest.size >= 50) latest.take(50)
        else (latest + DeezerApi.chartAlbums("0", 50)).distinctBy { it.id }.take(50)
    }

    private const val NORWAY_DEEZER_CHART_ID = "NO"

    // 1. Deezer Hero 5 Recommendations
    suspend fun fetchHeroRecommendations(): List<Track> = withContext(Dispatchers.IO) {
        try {
            val jsonStr = httpGet("https://api.deezer.com/chart/0/tracks")
            val json = JSONObject(jsonStr)
            val data = json.optJSONArray("data") ?: return@withContext emptyList()
            val list = mutableListOf<Track>()
            for (i in 0 until minOf(5, data.length())) {
                val item = data.getJSONObject(i)
                val album = item.optJSONObject("album")
                val artist = item.optJSONObject("artist")
                val cover = album?.optString("cover_big") ?: album?.optString("cover_medium") ?: ""
                val preview = item.optString("preview")
                list.add(
                    Track(
                        id = item.optString("id"),
                        title = item.optString("title"),
                        artist = artist?.optString("name") ?: tr("Unknown Artist"),
                        album = album?.optString("title") ?: "",
                        coverUrl = cover,
                        previewUrl = preview,
                        origin = "deezer",
                        durationSeconds = item.optInt("duration", 30)
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 2. iTunes Top 10 Songs (Norway)
    suspend fun fetchiTunesTopSongs(): List<Track> = withContext(Dispatchers.IO) {
        try {
            val jsonStr = httpGet("https://itunes.apple.com/no/rss/topsongs/limit=10/json")
            val json = JSONObject(jsonStr)
            val feed = json.optJSONObject("feed")
            val entries = feed?.optJSONArray("entry") ?: return@withContext emptyList()
            val list = mutableListOf<Track>()
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                val idStr = entry.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id") ?: "$i"
                val title = entry.optJSONObject("im:name")?.optString("label") ?: "Untitled"
                val artist = entry.optJSONObject("im:artist")?.optString("label") ?: tr("Unknown Artist")
                val images = entry.optJSONArray("im:image")
                val cover = images?.optJSONObject(images.length() - 1)?.optString("label")?.replace("170x170bb", "600x600bb") ?: ""
                
                var previewUrl = ""
                val links = entry.optJSONArray("link")
                if (links != null) {
                    for (l in 0 until links.length()) {
                        val linkObj = links.getJSONObject(l)
                        val attrs = linkObj.optJSONObject("attributes")
                        if (attrs?.optString("rel") == "enclosure" || attrs?.optString("type")?.contains("audio") == true) {
                            previewUrl = attrs.optString("href")
                            break
                        }
                    }
                }

                // Map the iTunes entry to a Deezer track so it plays full-length via Deezer/Eclipse (keep the
                // high-res iTunes cover). Falls back to the iTunes preview if no Deezer match is found.
                val deezer = DeezerApi.searchBestTrack(title, artist)
                list.add(
                    if (deezer != null) deezer.copy(coverUrl = cover.ifBlank { deezer.coverUrl })
                    else Track(id = idStr, title = title, artist = artist, coverUrl = cover, previewUrl = previewUrl, origin = "itunes")
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 3. iTunes Top 10 Albums (Norway)
    suspend fun fetchiTunesTopAlbums(): List<Track> = withContext(Dispatchers.IO) {
        try {
            val jsonStr = httpGet("https://itunes.apple.com/no/rss/topalbums/limit=10/json")
            val json = JSONObject(jsonStr)
            val feed = json.optJSONObject("feed")
            val entries = feed?.optJSONArray("entry") ?: return@withContext emptyList()
            val list = mutableListOf<Track>()
            for (i in 0 until entries.length()) {
                val entry = entries.getJSONObject(i)
                val idStr = entry.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id") ?: "$i"
                val title = entry.optJSONObject("im:name")?.optString("label") ?: tr("Untitled Album")
                val artist = entry.optJSONObject("im:artist")?.optString("label") ?: tr("Unknown Artist")
                val images = entry.optJSONArray("im:image")
                val cover = images?.optJSONObject(images.length() - 1)?.optString("label")?.replace("170x170bb", "600x600bb") ?: ""
                
                var previewUrl = ""
                val links = entry.optJSONArray("link")
                if (links != null) {
                    for (l in 0 until links.length()) {
                        val linkObj = links.getJSONObject(l)
                        val attrs = linkObj.optJSONObject("attributes")
                        if (attrs?.optString("rel") == "enclosure" || attrs?.optString("type")?.contains("audio") == true) {
                            previewUrl = attrs.optString("href")
                            break
                        }
                    }
                }

                // Map the iTunes top album to a Deezer album (its tracks load from Deezer on open).
                val deezerAlbum = DeezerApi.searchBestAlbum(title, artist)
                list.add(
                    if (deezerAlbum != null) Track(id = deezerAlbum.first, title = title, artist = artist, album = title, coverUrl = cover.ifBlank { deezerAlbum.second }, origin = "deezer", isAlbum = true)
                    else Track(id = idStr, title = title, artist = artist, album = title, coverUrl = cover, previewUrl = previewUrl, origin = "itunes")
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }

    // 4. Deezer New Releases / News (10 Items)
    suspend fun fetchDeezerReleases(): List<Track> = withContext(Dispatchers.IO) {
        try {
            val jsonStr = httpGet("https://api.deezer.com/chart/0/albums")
            val json = JSONObject(jsonStr)
            val data = json.optJSONArray("data") ?: return@withContext emptyList()
            val list = mutableListOf<Track>()
            for (i in 0 until minOf(10, data.length())) {
                val item = data.getJSONObject(i)
                val artist = item.optJSONObject("artist")
                val cover = item.optString("cover_big") ?: item.optString("cover_medium") ?: ""
                val preview = item.optString("preview")
                list.add(
                    Track(
                        id = item.optString("id"),
                        title = item.optString("title"),
                        artist = artist?.optString("name") ?: tr("Unknown Artist"),
                        album = item.optString("title"),
                        coverUrl = cover,
                        previewUrl = preview,
                        origin = "deezer",
                        isAlbum = true
                    )
                )
            }
            list
        } catch (e: Exception) {
            emptyList()
        }
    }
}
