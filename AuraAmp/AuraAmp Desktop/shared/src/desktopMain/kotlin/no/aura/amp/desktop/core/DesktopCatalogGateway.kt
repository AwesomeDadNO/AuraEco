package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.paletteForKey
import no.aura.cortex.AuraGuard
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop port of AuraAmp's catalog stack:
 *  - Deezer API (`api.deezer.com`) for artist portraits, discographies, albums, and search
 *  - Eclipse Deezer ARL (`eclipse.ultramax.vip/<arl>/manifest.json` & `/stream/<deezerId>`) for full-length playback
 *  - iTunes RSS (`itunes.apple.com/no/rss/topsongs` & `topalbums`) for Norwegian top charts
 */
class DesktopCatalogGateway(
    private val vault: AuraGuard.SecureStorage = DesktopStorage.vault("eclipse"),
) : CatalogGateway {

    private val artistCache = ConcurrentHashMap<String, ArtistShowcaseData>()
    private val _eclipseStatus = MutableStateFlow(loadSavedEclipseStatus())
    override val eclipseStatus: StateFlow<EclipseStatus> = _eclipseStatus.asStateFlow()

    private fun savedArl(): String = vault.get(KEY_DEEZER_ARL).orEmpty().trim()

    private fun loadSavedEclipseStatus(): EclipseStatus {
        val arl = savedArl()
        return if (arl.isNotBlank()) {
            EclipseStatus(
                connected = true,
                maskedToken = maskArl(arl),
                statusMessage = "Deezer ARL aktiv via Eclipse (${maskArl(arl)})",
            )
        } else {
            EclipseStatus()
        }
    }

    override suspend fun validateAndSaveArl(arlToken: String): Result<EclipseStatus> = withContext(Dispatchers.IO) {
        val clean = arlToken.trim()
        if (clean.length < 32) {
            return@withContext Result.failure(Exception("Ugyldig Deezer ARL-nøkkel (for kort)."))
        }
        val valid = runCatching {
            val conn = (URI("https://eclipse.ultramax.vip/$clean/manifest.json").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 6_000
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                conn.responseCode == 200
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(false)

        if (!valid) {
            return@withContext Result.failure(Exception("Eclipse godtok ikke Deezer ARL-tokenet (sjekk at nøkkelen er gyldig)."))
        }

        vault.put(KEY_DEEZER_ARL, clean)
        val status = loadSavedEclipseStatus()
        _eclipseStatus.value = status
        Result.success(status)
    }

    override suspend fun clearArl() = withContext(Dispatchers.IO) {
        vault.remove(KEY_DEEZER_ARL)
        _eclipseStatus.value = loadSavedEclipseStatus()
    }

    override suspend fun resolveStreamUrl(track: TrackItem): String = withContext(Dispatchers.IO) {
        // Direct streams (AuraCore, Plex, Jellyfin, Emby) or already resolved streams pass straight through.
        if (track.streamUrl.isNotBlank()) return@withContext track.streamUrl

        val arl = savedArl()
        if (arl.isBlank()) {
            // Without ARL, fall back to Deezer/iTunes preview URL (or find a Deezer preview by title+artist).
            if (track.previewUrl.isNotBlank()) return@withContext track.previewUrl
            val matched = searchBestDeezerTrack(track.title, track.artist)
            return@withContext matched?.previewUrl.orEmpty()
        }

        // Resolve numeric Deezer ID (mapping iTunes / demo tracks via Deezer search when needed).
        var deezerId = track.sourceRef.ifBlank { track.id.removePrefix("deezer:") }
        if (deezerId.isBlank() || !deezerId.all { it.isDigit() }) {
            deezerId = searchBestDeezerTrack(track.title, track.artist)?.sourceRef.orEmpty()
        }

        if (deezerId.isNotBlank() && deezerId.all { it.isDigit() }) {
            val eclipseStream = runCatching {
                val conn = (URI("https://eclipse.ultramax.vip/$arl/stream/$deezerId").toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        if (body.trimStart().startsWith("{")) {
                            JSONObject(body).optString("url", "").takeIf { it.isNotBlank() }
                        } else {
                            null
                        }
                    } else {
                        null
                    }
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (!eclipseStream.isNullOrBlank()) return@withContext eclipseStream
        }

        // Graceful fallback to 30s preview if Eclipse fails
        if (track.previewUrl.isNotBlank()) return@withContext track.previewUrl
        searchBestDeezerTrack(track.title, track.artist)?.previewUrl.orEmpty()
    }

    override suspend fun loadArtistShowcase(artistName: String, artistId: String): ArtistShowcaseData? = withContext(Dispatchers.IO) {
        val cacheKey = if (artistId.isNotBlank()) "id:$artistId" else "name:${artistName.trim().lowercase()}"
        artistCache[cacheKey]?.let { return@withContext it }

        val resolvedId = artistId.takeIf { it.isNotBlank() } ?: findDeezerArtistId(artistName) ?: return@withContext null
        val infoRaw = httpGet("https://api.deezer.com/artist/$resolvedId") ?: return@withContext null
        val infoJson = runCatching { JSONObject(infoRaw) }.getOrNull()?.takeIf { !it.has("error") } ?: return@withContext null

        val name = infoJson.optString("name").ifBlank { artistName }
        val portrait = infoJson.optString("picture_xl").ifBlank {
            infoJson.optString("picture_big").ifBlank { infoJson.optString("picture_medium") }
        }
        val fans = infoJson.optLong("nb_fan", 0L)

        val topTracks = parseDeezerTracks(httpGet("https://api.deezer.com/artist/$resolvedId/top?limit=12"), fallbackCover = portrait)
        val albums = parseDeezerAlbums(httpGet("https://api.deezer.com/artist/$resolvedId/albums?limit=24"), artistName = name, artistId = resolvedId)

        val newestRelease = albums.firstOrNull()?.let { alb ->
            topTracks.firstOrNull { it.album.equals(alb.title, ignoreCase = true) }
                ?: TrackItem(
                    id = "deezer_alb:${alb.id}",
                    number = 0,
                    title = alb.title,
                    artist = name,
                    album = alb.title,
                    durationSec = 210,
                    qualityLabel = if (savedArl().isNotBlank()) "Deezer • Eclipse" else "Deezer • Forhåndsvisning",
                    artwork = alb.artwork,
                    coverUrl = alb.coverUrl,
                    origin = "deezer",
                    sourceRef = topTracks.firstOrNull()?.sourceRef.orEmpty(),
                    previewUrl = topTracks.firstOrNull()?.previewUrl.orEmpty(),
                )
        } ?: topTracks.firstOrNull()

        ArtistShowcaseData(
            artistId = resolvedId,
            name = name,
            imageUrl = portrait,
            fansCount = fans,
            newRelease = newestRelease,
            topTracks = topTracks,
            albums = albums,
        ).also {
            artistCache[cacheKey] = it
            artistCache["id:$resolvedId"] = it
            artistCache["name:${name.trim().lowercase()}"] = it
        }
    }

    override suspend fun loadAlbumTracks(
        albumId: String,
        albumTitle: String,
        artistName: String,
        fallbackCover: String,
    ): List<TrackItem> = withContext(Dispatchers.IO) {
        val cleanId = albumId.removePrefix("deezer_alb:").removePrefix("deezer:")
        val deezerAlbumId = if (cleanId.all { it.isDigit() } && cleanId.isNotBlank()) {
            cleanId
        } else {
            searchBestDeezerAlbumId(albumTitle, artistName) ?: return@withContext emptyList()
        }
        val raw = httpGet("https://api.deezer.com/album/$deezerAlbumId/tracks?limit=50") ?: return@withContext emptyList()
        parseDeezerTracks(raw, fallbackCover = fallbackCover, fallbackAlbum = albumTitle)
    }

    override suspend fun fetchItunesTopSongs(country: String, limit: Int): List<TrackItem> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 50)
        val raw = httpGet("https://itunes.apple.com/$country/rss/topsongs/limit=$safeLimit/json") ?: return@withContext emptyList()
        runCatching {
            val entries = JSONObject(raw).optJSONObject("feed")?.optJSONArray("entry") ?: return@withContext emptyList()
            val out = mutableListOf<TrackItem>()
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val idStr = entry.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id").orEmpty().ifBlank { "$i" }
                val title = entry.optJSONObject("im:name")?.optString("label").orEmpty().ifBlank { "Uten tittel" }
                val artist = entry.optJSONObject("im:artist")?.optString("label").orEmpty().ifBlank { "Ukjent artist" }
                val album = entry.optJSONObject("im:collection")?.optJSONObject("im:name")?.optString("label").orEmpty()
                val images = entry.optJSONArray("im:image")
                val cover = images?.optJSONObject(images.length() - 1)
                    ?.optString("label")
                    ?.replace("170x170bb", "600x600bb")
                    .orEmpty()

                var previewUrl = ""
                var durationSec = 200
                val links = entry.optJSONArray("link")
                if (links != null) {
                    for (l in 0 until links.length()) {
                        val linkObj = links.optJSONObject(l) ?: continue
                        val attrs = linkObj.optJSONObject("attributes") ?: continue
                        if (attrs.optString("rel") == "enclosure" || attrs.optString("type").contains("audio")) {
                            previewUrl = attrs.optString("href")
                            val durMs = linkObj.optJSONObject("im:duration")?.optString("label")?.toLongOrNull()
                            if (durMs != null && durMs > 0L) durationSec = (durMs / 1000L).toInt()
                            break
                        }
                    }
                }

                out.add(
                    TrackItem(
                        id = "itunes:$idStr",
                        number = i + 1,
                        title = title,
                        artist = artist,
                        album = album.ifBlank { "iTunes Toppliste" },
                        durationSec = durationSec,
                        qualityLabel = if (savedArl().isNotBlank()) "iTunes Toppliste • Eclipse" else "iTunes Toppliste • Norge",
                        artwork = paletteForKey("$artist|$title"),
                        coverUrl = cover,
                        previewUrl = previewUrl,
                        origin = "itunes",
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    override suspend fun fetchItunesTopAlbums(country: String, limit: Int): List<AlbumItem> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 50)
        val raw = httpGet("https://itunes.apple.com/$country/rss/topalbums/limit=$safeLimit/json") ?: return@withContext emptyList()
        runCatching {
            val entries = JSONObject(raw).optJSONObject("feed")?.optJSONArray("entry") ?: return@withContext emptyList()
            val out = mutableListOf<AlbumItem>()
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i) ?: continue
                val idStr = entry.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id").orEmpty().ifBlank { "$i" }
                val title = entry.optJSONObject("im:name")?.optString("label").orEmpty().ifBlank { "Uten tittel" }
                val artist = entry.optJSONObject("im:artist")?.optString("label").orEmpty().ifBlank { "Ukjent artist" }
                val releaseDate = entry.optJSONObject("im:releaseDate")?.optString("label").orEmpty().take(4)
                val images = entry.optJSONArray("im:image")
                val cover = images?.optJSONObject(images.length() - 1)
                    ?.optString("label")
                    ?.replace("170x170bb", "600x600bb")
                    .orEmpty()
                out.add(
                    AlbumItem(
                        id = "itunes_alb:$idStr",
                        title = title,
                        artist = artist,
                        year = releaseDate.ifBlank { "Toppliste" },
                        format = "iTunes • Deezer",
                        artwork = paletteForKey("$artist|$title"),
                        coverUrl = cover,
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    override suspend fun searchCatalog(query: String): CatalogSearchResults = withContext(Dispatchers.IO) {
        val q = query.trim()
        if (q.isBlank()) return@withContext CatalogSearchResults()
        val encoded = URLEncoder.encode(q, "UTF-8")

        val tracks = parseDeezerTracks(httpGet("https://api.deezer.com/search?q=$encoded&limit=20"))
        val albums = runCatching {
            val raw = httpGet("https://api.deezer.com/search/album?q=$encoded&limit=10") ?: return@runCatching emptyList()
            val data = JSONObject(raw).optJSONArray("data") ?: return@runCatching emptyList()
            (0 until data.length()).mapNotNull { i ->
                val al = data.optJSONObject(i) ?: return@mapNotNull null
                val id = al.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = al.optString("title").ifBlank { "Uten tittel" }
                val artist = al.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { "Ukjent artist" }
                val cover = al.optString("cover_big").ifBlank { al.optString("cover_medium") }
                AlbumItem(
                    id = "deezer_alb:$id",
                    title = title,
                    artist = artist,
                    year = al.optString("record_type", "album").uppercase(),
                    format = "Deezer",
                    artwork = paletteForKey("$artist|$title"),
                    coverUrl = cover,
                    trackCount = al.optInt("nb_tracks", 0),
                )
            }
        }.getOrDefault(emptyList())

        val artists = runCatching {
            val raw = httpGet("https://api.deezer.com/search/artist?q=$encoded&limit=8") ?: return@runCatching emptyList()
            val data = JSONObject(raw).optJSONArray("data") ?: return@runCatching emptyList()
            (0 until data.length()).mapNotNull { i ->
                val ar = data.optJSONObject(i) ?: return@mapNotNull null
                val name = ar.optString("name").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val pic = ar.optString("picture_big").ifBlank { ar.optString("picture_medium") }
                ArtistSummary(
                    name = name,
                    imageUrl = pic,
                    artwork = paletteForKey(name),
                    trackCount = ar.optInt("nb_album", 0).coerceAtLeast(1),
                    albumCount = ar.optInt("nb_album", 0),
                )
            }
        }.getOrDefault(emptyList())

        CatalogSearchResults(tracks = tracks, albums = albums, artists = artists)
    }

    private fun findDeezerArtistId(name: String): String? {
        val encoded = URLEncoder.encode(name.trim(), "UTF-8")
        val raw = httpGet("https://api.deezer.com/search/artist?q=$encoded&limit=10") ?: return null
        return runCatching {
            val data = JSONObject(raw).optJSONArray("data") ?: return@runCatching null
            if (data.length() == 0) return@runCatching null
            for (i in 0 until data.length()) {
                val a = data.optJSONObject(i) ?: continue
                if (a.optString("name").equals(name.trim(), ignoreCase = true)) {
                    return@runCatching a.optString("id").takeIf { it.isNotBlank() }
                }
            }
            data.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun searchBestDeezerTrack(title: String, artist: String): TrackItem? {
        val q = URLEncoder.encode("$artist $title".trim(), "UTF-8")
        return parseDeezerTracks(httpGet("https://api.deezer.com/search?q=$q&limit=5")).firstOrNull()
    }

    private fun searchBestDeezerAlbumId(title: String, artist: String): String? {
        val q = URLEncoder.encode("$artist $title".trim(), "UTF-8")
        val raw = httpGet("https://api.deezer.com/search/album?q=$q&limit=5") ?: return null
        return runCatching {
            JSONObject(raw).optJSONArray("data")?.optJSONObject(0)?.optString("id")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun parseDeezerTracks(
        jsonStr: String?,
        fallbackCover: String = "",
        fallbackAlbum: String = "",
    ): List<TrackItem> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return runCatching {
            val data = JSONObject(jsonStr).optJSONArray("data") ?: JSONArray()
            val out = mutableListOf<TrackItem>()
            val hasArl = savedArl().isNotBlank()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").takeIf { it.isNotBlank() } ?: continue
                val title = item.optString("title").ifBlank { "Uten tittel" }
                val artist = item.optJSONObject("artist")?.optString("name").orEmpty().ifBlank { "Ukjent artist" }
                val albumObj = item.optJSONObject("album")
                val album = albumObj?.optString("title").orEmpty().ifBlank { fallbackAlbum }
                val cover = albumObj?.optString("cover_big").orEmpty()
                    .ifBlank { albumObj?.optString("cover_medium").orEmpty() }
                    .ifBlank { fallbackCover }
                val preview = item.optString("preview", "")
                val rank = item.optLong("rank", 0L)
                val rankLabel = if (rank > 0L) formatRank(rank) else ""
                out.add(
                    TrackItem(
                        id = "deezer:$id",
                        number = i + 1,
                        title = title,
                        artist = artist,
                        album = album,
                        durationSec = item.optInt("duration", 180).coerceAtLeast(1),
                        qualityLabel = if (hasArl) "Deezer • Eclipse" else "Deezer • 30s forhåndsvisning",
                        playCountLabel = rankLabel,
                        artwork = paletteForKey("$artist|$album"),
                        coverUrl = cover,
                        previewUrl = preview,
                        origin = "deezer",
                        sourceRef = id,
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun parseDeezerAlbums(jsonStr: String?, artistName: String, artistId: String): List<AlbumItem> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return runCatching {
            val data = JSONObject(jsonStr).optJSONArray("data") ?: JSONArray()
            val out = mutableListOf<AlbumItem>()
            for (i in 0 until data.length()) {
                val al = data.optJSONObject(i) ?: continue
                val id = al.optString("id").takeIf { it.isNotBlank() } ?: continue
                val title = al.optString("title").ifBlank { "Uten tittel" }
                val cover = al.optString("cover_big").ifBlank { al.optString("cover_medium") }
                val year = al.optString("release_date", "").take(4).ifBlank { "Album" }
                val recordType = al.optString("record_type", "album").uppercase()
                out.add(
                    AlbumItem(
                        id = "deezer_alb:$id",
                        title = title,
                        artist = artistName,
                        year = year,
                        format = recordType,
                        artwork = paletteForKey("$artistName|$title"),
                        coverUrl = cover,
                        artistId = artistId,
                    )
                )
            }
            out.distinctBy { it.title.lowercase() }.sortedByDescending { it.year }
        }.getOrDefault(emptyList())
    }

    private fun httpGet(url: String): String? = runCatching {
        val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/json")
        }
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun maskArl(arl: String): String =
        if (arl.length <= 12) "••••••••" else "${arl.take(6)}••••${arl.takeLast(4)}"

    private fun formatRank(n: Long): String =
        n.toString().reversed().chunked(3).joinToString(" ").reversed()

    companion object {
        private const val KEY_DEEZER_ARL = "deezer.arl"
        private const val USER_AGENT = "AURA-AMP/2.0"
    }
}
