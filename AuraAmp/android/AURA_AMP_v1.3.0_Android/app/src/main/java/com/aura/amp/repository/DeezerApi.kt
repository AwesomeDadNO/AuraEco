package com.aura.amp.repository

import com.aura.amp.data.ArtistInfo
import com.aura.amp.data.AlbumInfo
import com.aura.amp.data.RelatedArtist
import com.aura.amp.data.Release
import com.aura.amp.ui.model.Track
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Small Deezer client used for real artist/album/playlist data. All calls are blocking — run on an IO dispatcher. */
object DeezerApi {
    private fun get(url: String): String? = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 6000; readTimeout = 6000
            setRequestProperty("User-Agent", "AURA-AMP/2.0")
        }
        if (conn.responseCode == 200) conn.inputStream.bufferedReader().use { it.readText() } else null
    } catch (e: Exception) { null }

    fun parseTracks(jsonStr: String?, fallbackCover: String = ""): List<Track> {
        val out = mutableListOf<Track>()
        if (jsonStr == null) return out
        try {
            val data = JSONObject(jsonStr).optJSONArray("data") ?: return out
            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val album = item.optJSONObject("album")
                val artist = item.optJSONObject("artist")
                val cover = (album?.optString("cover_medium") ?: "").ifBlank { fallbackCover }
                out.add(
                    Track(
                        id = item.optString("id"), title = item.optString("title"),
                        artist = artist?.optString("name") ?: "", album = album?.optString("title") ?: "",
                        coverUrl = cover, previewUrl = item.optString("preview"),
                        origin = "deezer", durationSeconds = item.optInt("duration", 0)
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    /** (artistId, pictureUrl) for the best name match, or null. */
    fun findArtist(name: String): Pair<String, String>? {
        val json = get("https://api.deezer.com/search/artist?q=" + URLEncoder.encode(name, "UTF-8")) ?: return null
        return try {
            val data = JSONObject(json).optJSONArray("data") ?: return null
            if (data.length() == 0) return null
            var bestId: String? = null
            var bestPic: String? = null
            // 1. Try exact match (case insensitive)
            for (i in 0 until data.length()) {
                val a = data.getJSONObject(i)
                val artistName = a.optString("name")
                if (artistName.equals(name, ignoreCase = true)) {
                    bestId = a.optString("id")
                    bestPic = a.optString("picture_medium")
                    break
                }
            }
            // 2. If no exact match, try prefix match
            if (bestId == null) {
                for (i in 0 until data.length()) {
                    val a = data.getJSONObject(i)
                    val artistName = a.optString("name")
                    if (artistName.lowercase().startsWith(name.lowercase())) {
                        bestId = a.optString("id")
                        bestPic = a.optString("picture_medium")
                        break
                    }
                }
            }
            // 3. Fallback to first result
            if (bestId == null) {
                val a = data.getJSONObject(0)
                bestId = a.optString("id")
                bestPic = a.optString("picture_medium")
            }
            if (bestId != null && bestPic != null) bestId to bestPic else null
        } catch (_: Exception) { null }
    }

    fun artistTopTracks(id: String, fallbackCover: String): List<Track> =
        parseTracks(get("https://api.deezer.com/artist/$id/top?limit=25"), fallbackCover)

    /** Deezer's public chart; use 0 for global or an ISO country code such as NO. */
    fun chartTracks(chartId: String, limit: Int = 50): List<Track> =
        parseTracks(get("https://api.deezer.com/chart/$chartId/tracks?limit=${limit.coerceIn(1, 50)}"))

    fun chartAlbums(chartId: String, limit: Int = 50): List<Track> {
        val json = get("https://api.deezer.com/chart/$chartId/albums?limit=${limit.coerceIn(1, 50)}") ?: return emptyList()
        val out = mutableListOf<Track>()
        try {
            val data = JSONObject(json).optJSONArray("data") ?: return out
            for (i in 0 until minOf(limit, data.length())) {
                val album = data.getJSONObject(i)
                out.add(
                    Track(
                        id = album.optString("id"), title = album.optString("title"),
                        artist = album.optJSONObject("artist")?.optString("name").orEmpty(),
                        album = album.optString("title"),
                        coverUrl = album.optString("cover_xl").ifBlank { album.optString("cover_big") },
                        origin = "deezer", isAlbum = true,
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    /** When Deezer's regional album chart is short, rank the albums represented by that region's top tracks. */
    fun chartAlbumsFromTracks(chartId: String, limit: Int = 50): List<Track> {
        val json = get("https://api.deezer.com/chart/$chartId/tracks?limit=${limit.coerceIn(1, 50)}") ?: return emptyList()
        val albums = LinkedHashMap<String, Track>()
        try {
            val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
            for (i in 0 until data.length()) {
                val item = data.getJSONObject(i)
                val album = item.optJSONObject("album") ?: continue
                val id = album.optString("id")
                if (id.isBlank() || albums.containsKey(id)) continue
                albums[id] = Track(
                    id = id,
                    title = album.optString("title"),
                    artist = item.optJSONObject("artist")?.optString("name").orEmpty(),
                    album = album.optString("title"),
                    coverUrl = album.optString("cover_xl").ifBlank { album.optString("cover_big") }.ifBlank { album.optString("cover_medium") },
                    origin = "deezer",
                    isAlbum = true,
                )
            }
        } catch (_: Exception) {}
        return albums.values.toList().take(limit.coerceIn(1, 50))
    }

    /** Deezer artist radio is a recommendation feed built around that artist. */
    fun artistRadio(id: String, fallbackCover: String = "", limit: Int = 50): List<Track> =
        parseTracks(get("https://api.deezer.com/artist/$id/radio?limit=${limit.coerceIn(1, 50)}"), fallbackCover)

    fun chartArtists(chartId: String = "0", limit: Int = 12): List<RelatedArtist> {
        val out = mutableListOf<RelatedArtist>()
        try {
            val data = JSONObject(get("https://api.deezer.com/chart/$chartId/artists?limit=${limit.coerceIn(1, 50)}") ?: return out)
                .optJSONArray("data") ?: return out
            for (i in 0 until minOf(limit, data.length())) {
                val artist = data.getJSONObject(i)
                out.add(RelatedArtist(artist.optString("id"), artist.optString("name"), artist.optString("picture_medium")))
            }
        } catch (_: Exception) {}
        return out
    }

    /** Latest discography page, including singles and EPs, for new-release discovery. */
    fun latestArtistReleases(id: String, artistName: String): List<Release> {
        val out = mutableListOf<Release>()
        try {
            val data = JSONObject(get("https://api.deezer.com/artist/$id/albums?limit=100") ?: return out)
                .optJSONArray("data") ?: return out
            for (i in 0 until data.length()) {
                val album = data.getJSONObject(i)
                out.add(
                    Release(
                        id = album.optString("id"), title = album.optString("title"), artist = artistName,
                        cover = album.optString("cover_xl").ifBlank { album.optString("cover_big") }.ifBlank { album.optString("cover_medium") },
                        releaseDate = album.optString("release_date"), type = album.optString("record_type", "album"),
                        fans = album.optLong("fans", 0),
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    /** Direct editorial new-release feed, when Deezer has it available for the current region. */
    fun editorialReleases(countryId: String = "0", limit: Int = 50): List<Track> {
        val json = get("https://api.deezer.com/editorial/$countryId/releases?limit=${limit.coerceIn(1, 50)}") ?: return emptyList()
        val out = mutableListOf<Track>()
        try {
            val data = JSONObject(json).optJSONArray("data") ?: return out
            for (i in 0 until minOf(limit, data.length())) {
                val release = data.getJSONObject(i)
                val artist = release.optJSONObject("artist")
                out.add(
                    Track(
                        id = release.optString("id"), title = release.optString("title"),
                        artist = artist?.optString("name").orEmpty(), album = release.optString("title"),
                        coverUrl = release.optString("cover_xl").ifBlank { release.optString("cover_big") },
                        origin = "deezer", isAlbum = true,
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    /** Exact recording lookup by ISRC (Spotify and Apple Music both expose it); null when Deezer doesn't carry it. */
    fun trackByIsrc(isrc: String): Track? {
        val clean = isrc.trim().uppercase().filter { it.isLetterOrDigit() }
        if (clean.length != 12) return null
        val json = get("https://api.deezer.com/track/isrc:$clean") ?: return null
        return try {
            val o = JSONObject(json)
            if (o.has("error") || o.optString("id").isBlank()) null
            else parseTracks(JSONObject().put("data", org.json.JSONArray().put(o)).toString()).firstOrNull()
        } catch (_: Exception) { null }
    }

    /** Raw track search (Deezer advanced syntax such as `artist:"x" track:"y"` is allowed in [query]). */
    fun searchTracks(query: String, limit: Int = 10): List<Track> =
        parseTracks(get("https://api.deezer.com/search?q=" + URLEncoder.encode(query, "UTF-8") + "&limit=${limit.coerceIn(1, 50)}"))

    /** Best single-track match for a title+artist (used to map iTunes entries to a Deezer track). */
    fun searchBestTrack(title: String, artist: String): Track? =
        parseTracks(get("https://api.deezer.com/search?q=" + URLEncoder.encode("$artist $title", "UTF-8") + "&limit=5")).firstOrNull()

    /** Best album match (albumId, cover) for a title+artist (used to map iTunes top albums to a Deezer album). */
    fun searchBestAlbum(title: String, artist: String): Pair<String, String>? {
        val json = get("https://api.deezer.com/search/album?q=" + URLEncoder.encode("$artist $title", "UTF-8")) ?: return null
        return try {
            val data = JSONObject(json).optJSONArray("data") ?: return null
            if (data.length() == 0) return null
            val a = data.getJSONObject(0)
            a.optString("id") to a.optString("cover_medium")
        } catch (_: Exception) { null }
    }

    /** All tracks of a Deezer album. */
    fun albumTracks(albumId: String, fallbackCover: String): List<Track> =
        parseTracks(get("https://api.deezer.com/album/$albumId/tracks"), fallbackCover)

    /** Tracks of the album a given track belongs to (track -> its album -> album tracks). */
    fun trackAlbumTracks(trackId: String, fallbackCover: String): List<Track> {
        val json = get("https://api.deezer.com/track/$trackId") ?: return emptyList()
        val albumId = try { JSONObject(json).optJSONObject("album")?.optString("id") } catch (_: Exception) { null }
        return if (albumId.isNullOrBlank()) emptyList() else albumTracks(albumId, fallbackCover)
    }

    /** Artist albums as Track rows (id = album id) for the "Latest Albums" rail. */
    fun artistAlbums(id: String, artistName: String): List<Track> {
        val json = get("https://api.deezer.com/artist/$id/albums?limit=15") ?: return emptyList()
        val out = mutableListOf<Track>()
        try {
            val data = JSONObject(json).optJSONArray("data") ?: return out
            for (i in 0 until data.length()) {
                val al = data.getJSONObject(i)
                out.add(
                    Track(
                        id = al.optString("id"), title = al.optString("title"), artist = artistName,
                        album = al.optString("title"), coverUrl = al.optString("cover_medium")
                    )
                )
            }
        } catch (_: Exception) {}
        return out
    }

    // ----- Artist page / album page -------------------------------------------------------------------------

    /** Deezer artist id for a name (best match), or null. */
    fun findArtistId(name: String): String? = findArtist(name)?.first

    fun artistInfo(id: String): ArtistInfo? = try {
        get("https://api.deezer.com/artist/$id")?.let { JSONObject(it) }?.takeIf { !it.has("error") }?.let { a ->
            ArtistInfo(
                id = a.optString("id"), name = a.optString("name"),
                picture = a.optString("picture_xl").ifBlank { a.optString("picture_big") },
                fans = a.optLong("nb_fan", 0), albumCount = a.optInt("nb_album", 0)
            )
        }
    } catch (_: Exception) { null }

    fun artistTop(id: String, limit: Int): List<Track> =
        parseTracks(get("https://api.deezer.com/artist/$id/top?limit=$limit"))

    /** Every release (album / single / EP / compilation), newest first. */
    fun artistReleases(id: String, artistName: String): List<Release> {
        val out = mutableListOf<Release>()
        try {
            var url: String? = "https://api.deezer.com/artist/$id/albums?limit=100"
            var pages = 0
            while (url != null && pages++ < 5) {
                val o = JSONObject(get(url) ?: break)
                val data = o.optJSONArray("data") ?: break
                for (i in 0 until data.length()) {
                    val al = data.getJSONObject(i)
                    out.add(
                        Release(
                            id = al.optString("id"), title = al.optString("title"), artist = artistName,
                            cover = al.optString("cover_big").ifBlank { al.optString("cover_medium") },
                            releaseDate = al.optString("release_date"), type = al.optString("record_type", "album"),
                            fans = al.optLong("fans", 0)
                        )
                    )
                }
                url = o.optString("next", "").takeIf { it.startsWith("http") }
            }
        } catch (_: Exception) {}
        return out.distinctBy { it.id }.sortedByDescending { it.releaseDate }
    }

    fun relatedArtists(id: String): List<RelatedArtist> {
        val out = mutableListOf<RelatedArtist>()
        try {
            val data = JSONObject(get("https://api.deezer.com/artist/$id/related?limit=20") ?: return out).optJSONArray("data") ?: return out
            for (i in 0 until data.length()) {
                val a = data.getJSONObject(i)
                out.add(RelatedArtist(a.optString("id"), a.optString("name"), a.optString("picture_medium")))
            }
        } catch (_: Exception) {}
        return out
    }

    /** Album id of a track (to open its album from a song). */
    fun albumIdOfTrack(trackId: String): String? = try {
        get("https://api.deezer.com/track/$trackId")?.let { JSONObject(it).optJSONObject("album")?.optString("id") }?.ifBlank { null }
    } catch (_: Exception) { null }

    fun albumInfo(albumId: String): AlbumInfo? = try {
        get("https://api.deezer.com/album/$albumId")?.let { JSONObject(it) }?.takeIf { !it.has("error") }?.let { a ->
            val artist = a.optJSONObject("artist")
            AlbumInfo(
                id = a.optString("id"), title = a.optString("title"),
                artist = artist?.optString("name").orEmpty(), artistPicture = artist?.optString("picture_medium").orEmpty(),
                cover = a.optString("cover_xl").ifBlank { a.optString("cover_big") },
                releaseDate = a.optString("release_date"), type = a.optString("record_type", "album"),
                trackCount = a.optInt("nb_tracks", 0), durationSeconds = a.optInt("duration", 0),
                label = a.optString("label")
            )
        }
    } catch (_: Exception) { null }
}
