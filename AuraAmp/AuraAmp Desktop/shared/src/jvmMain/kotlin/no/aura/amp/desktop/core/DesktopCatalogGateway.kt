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
import no.aura.connect.storage.SecureStorage
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop catalog & streaming gateway:
 *  - **Forced Quality Deezer ARL HiFi streaming** (`FLAC` / `MP3_320` / `MP3_128` via Deezer `get_url` +
 *    on-the-fly Blowfish-CBC decryption in `AuraStreamProxy`) with **Eclipse** (`eclipse.ultramax.vip`) fallback
 *  - **Deezer API** (`api.deezer.com`): Trending 5 artists, trending tracks, genres, new releases, artist discographies,
 *    followed-artist release alerts, and ISRC/query matching for Spotify imports
 *  - **iTunes RSS** (`itunes.apple.com/no/rss/topsongs` & `topalbums`) for Norwegian top charts
 */
class DesktopCatalogGateway(
    private val vault: SecureStorage = DesktopStorage.vault("eclipse"),
) : CatalogGateway {

    private data class DeezerSession(
        val arl: String,
        val apiToken: String,
        val licenseToken: String,
        val sidCookie: String,
        val fetchedAtMs: Long,
    )

    private val artistCache = ConcurrentHashMap<String, ArtistShowcaseData>()
    @Volatile private var deezerSession: DeezerSession? = null

    private val _eclipseStatus = MutableStateFlow(loadSavedEclipseStatus())
    override val eclipseStatus: StateFlow<EclipseStatus> = _eclipseStatus.asStateFlow()

    private fun savedArl(): String = vault.get(KEY_DEEZER_ARL).orEmpty().trim()
    override fun currentArl(): String = savedArl()

    private fun loadSavedEclipseStatus(): EclipseStatus {
        val arl = savedArl()
        return if (arl.isNotBlank()) {
            EclipseStatus(
                connected = true,
                maskedToken = maskArl(arl),
                statusMessage = "Deezer ARL aktiv via Eclipse + HiFi (${maskArl(arl)})",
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
        val eclipseValid = runCatching {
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

        val directSession = fetchDeezerSession(clean)
        if (!eclipseValid && directSession == null) {
            return@withContext Result.failure(Exception("Verken Eclipse eller Deezer godtok ARL-tokenet (sjekk at nøkkelen er gyldig)."))
        }

        vault.put(KEY_DEEZER_ARL, clean)
        deezerSession = directSession
        val status = loadSavedEclipseStatus()
        _eclipseStatus.value = status
        Result.success(status)
    }

    override suspend fun clearArl() = withContext(Dispatchers.IO) {
        vault.remove(KEY_DEEZER_ARL)
        deezerSession = null
        _eclipseStatus.value = loadSavedEclipseStatus()
    }

    override suspend fun resolveStreamUrl(
        track: TrackItem,
        preferredQuality: PreferredAudioQuality,
    ): String = resolveStreamWithQuality(track, preferredQuality).url

    override suspend fun resolveStreamWithQuality(
        track: TrackItem,
        preferredQuality: PreferredAudioQuality,
    ): ResolvedAudioStream = withContext(Dispatchers.IO) {
        if (track.streamUrl.isNotBlank()) {
            return@withContext ResolvedAudioStream(track.streamUrl, track.qualityLabel)
        }

        val arl = savedArl()
        if (arl.isBlank()) {
            if (track.previewUrl.isNotBlank()) return@withContext ResolvedAudioStream(track.previewUrl, "30s forhåndsvisning")
            val matched = searchBestDeezerTrack(track.title, track.artist)
            return@withContext ResolvedAudioStream(matched?.previewUrl.orEmpty(), "30s forhåndsvisning")
        }

        var deezerId = track.sourceRef.ifBlank { track.id.removePrefix("deezer:") }
        if (deezerId.isBlank() || !deezerId.all { it.isDigit() }) {
            deezerId = searchBestDeezerTrack(track.title, track.artist)?.sourceRef.orEmpty()
        }

        if (deezerId.isNotBlank() && deezerId.all { it.isDigit() }) {
            // 1. Force exact requested quality directly via Deezer ARL HiFi API (`FLAC` / `MP3_320` / `MP3_128`)
            //    decrypted cleanly on-the-fly through AuraStreamProxy so we never get stuck at 128 kbps!
            resolveDirectDeezerHiFi(arl, deezerId, preferredQuality)?.let { return@withContext it }

            // 2. Fallback to Eclipse with explicit quality/format parameters matching the user's preference
            resolveEclipseWithQuality(arl, deezerId, preferredQuality)?.let { return@withContext it }
        }

        if (track.previewUrl.isNotBlank()) return@withContext ResolvedAudioStream(track.previewUrl, "30s forhåndsvisning")
        val fallback = searchBestDeezerTrack(track.title, track.artist)?.previewUrl.orEmpty()
        ResolvedAudioStream(fallback, if (fallback.isNotBlank()) "30s forhåndsvisning" else "")
    }

    private fun resolveDirectDeezerHiFi(
        arl: String,
        songId: String,
        quality: PreferredAudioQuality,
    ): ResolvedAudioStream? = runCatching {
        val session = getOrRefreshDeezerSession(arl) ?: return@runCatching null
        val songPayload = JSONObject().put("sng_id", songId).toString()
        val songRaw = deezerGwPost(
            method = "song.getData",
            apiToken = session.apiToken,
            arl = arl,
            sidCookie = session.sidCookie,
            jsonBody = songPayload,
        ) ?: return@runCatching null
        val results = JSONObject(songRaw).optJSONObject("results") ?: return@runCatching null
        val trackToken = results.optString("TRACK_TOKEN").takeIf { it.isNotBlank() } ?: return@runCatching null

        val hasFlac = results.optString("FILESIZE_FLAC", "0").toLongOrNull()?.let { it > 0L } == true
        val has320 = results.optString("FILESIZE_MP3_320", "0").toLongOrNull()?.let { it > 0L } == true

        val formatOrder = when (quality) {
            PreferredAudioQuality.LOSSLESS, PreferredAudioQuality.AUTO -> buildList {
                if (hasFlac) add("FLAC")
                if (has320) add("MP3_320")
                add("MP3_128")
            }
            PreferredAudioQuality.HIGH -> buildList {
                if (has320) add("MP3_320")
                add("MP3_128")
            }
            PreferredAudioQuality.NORMAL -> listOf("MP3_128")
        }.distinct()

        val formatsJson = JSONArray()
        formatOrder.forEach { fmt ->
            formatsJson.put(JSONObject().put("cipher", "BF_CBC_STRIPE").put("format", fmt))
        }
        val mediaReq = JSONObject()
            .put("license_token", session.licenseToken)
            .put("media", JSONArray().put(JSONObject().put("type", "FULL").put("formats", formatsJson)))
            .put("track_tokens", JSONArray().put(trackToken))

        val conn = (URI("https://media.deezer.com/v1/get_url").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 7_000
            readTimeout = 8_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", BROWSER_UA)
            outputStream.use { it.write(mediaReq.toString().toByteArray(Charsets.UTF_8)) }
        }
        val respText = try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        } ?: return@runCatching null

        val dataArr = JSONObject(respText).optJSONArray("data") ?: return@runCatching null
        val mediaArr = dataArr.optJSONObject(0)?.optJSONArray("media") ?: return@runCatching null
        val chosenMedia = mediaArr.optJSONObject(0) ?: return@runCatching null
        val formatName = chosenMedia.optString("format", formatOrder.first())
        val cdnUrl = chosenMedia.optJSONArray("sources")?.optJSONObject(0)?.optString("url")
            ?.takeIf { it.isNotBlank() } ?: return@runCatching null

        val contentType = if (formatName.equals("FLAC", ignoreCase = true)) "audio/flac" else "audio/mpeg"
        val proxyUrl = AuraStreamProxy.proxyDeezerEncryptedStream(cdnUrl, songId, contentType) ?: return@runCatching null
        val label = when (formatName.uppercase()) {
            "FLAC" -> "FLAC • 16-bit • 44.1 kHz (Deezer HiFi)"
            "MP3_320" -> "MP3 • 320 kbps (Deezer)"
            else -> "MP3 • 128 kbps (Deezer)"
        }
        ResolvedAudioStream(proxyUrl, label)
    }.getOrNull()

    private fun resolveEclipseWithQuality(
        arl: String,
        deezerId: String,
        quality: PreferredAudioQuality,
    ): ResolvedAudioStream? {
        val (fmtName, bitrateCode, label) = when (quality) {
            PreferredAudioQuality.LOSSLESS, PreferredAudioQuality.AUTO -> Triple("FLAC", "9", "FLAC • Eclipse")
            PreferredAudioQuality.HIGH -> Triple("MP3_320", "3", "MP3 • 320 kbps (Eclipse)")
            PreferredAudioQuality.NORMAL -> Triple("MP3_128", "1", "MP3 • 128 kbps (Eclipse)")
        }
        val urlsToTry = listOf(
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId?quality=$fmtName&format=$fmtName&bitrate=$bitrateCode",
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId?quality=${quality.wireValue}",
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId",
        )
        for (url in urlsToTry) {
            val found = runCatching {
                val conn = (URI(url).toURL().openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", USER_AGENT)
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        if (body.trimStart().startsWith("{")) {
                            val obj = JSONObject(body)
                            val directUrl = obj.optString("url", "").takeIf { it.isNotBlank() }
                            val streams = obj.optJSONArray("streams")
                            if (streams != null && streams.length() > 0) {
                                pickBestEclipseStream(streams, quality) ?: directUrl
                            } else {
                                directUrl
                            }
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
            if (!found.isNullOrBlank()) return ResolvedAudioStream(found, label)
        }
        return null
    }

    private fun pickBestEclipseStream(streams: JSONArray, quality: PreferredAudioQuality): String? {
        val candidates = (0 until streams.length()).mapNotNull { i ->
            val o = streams.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val q = (o.optString("quality") + " " + o.optString("format") + " " + o.optString("title")).uppercase()
            val score = when (quality) {
                PreferredAudioQuality.LOSSLESS, PreferredAudioQuality.AUTO -> when {
                    "FLAC" in q -> 300
                    "320" in q -> 200
                    else -> 100
                }
                PreferredAudioQuality.HIGH -> when {
                    "320" in q -> 300
                    "FLAC" in q -> 200
                    else -> 100
                }
                PreferredAudioQuality.NORMAL -> when {
                    "128" in q -> 300
                    else -> 100
                }
            }
            u to score
        }
        return candidates.maxByOrNull { it.second }?.first
    }

    private fun getOrRefreshDeezerSession(arl: String): DeezerSession? {
        val current = deezerSession
        if (current != null && current.arl == arl && System.currentTimeMillis() - current.fetchedAtMs < 25 * 60_000L) {
            return current
        }
        return fetchDeezerSession(arl)?.also { deezerSession = it }
    }

    private fun fetchDeezerSession(arl: String): DeezerSession? = runCatching {
        val conn = (URI("https://www.deezer.com/ajax/gw-light.php?method=deezer.getUserData&input=3&api_version=1.0&api_token=").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 7_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Cookie", "arl=$arl")
        }
        val (body, sid) = try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val cookies = conn.headerFields["Set-Cookie"].orEmpty()
            val sidVal = cookies.firstOrNull { it.startsWith("sid=") }?.substringBefore(';').orEmpty()
            conn.inputStream.bufferedReader().use { it.readText() } to sidVal
        } finally {
            conn.disconnect()
        }
        val results = JSONObject(body).optJSONObject("results") ?: return@runCatching null
        val user = results.optJSONObject("USER") ?: return@runCatching null
        val userId = user.optLong("USER_ID", 0L)
        if (userId == 0L) return@runCatching null
        val apiToken = results.optString("checkForm").takeIf { it.isNotBlank() } ?: return@runCatching null
        val licenseToken = user.optJSONObject("OPTIONS")?.optString("license_token").orEmpty()
        if (licenseToken.isBlank()) return@runCatching null
        DeezerSession(
            arl = arl,
            apiToken = apiToken,
            licenseToken = licenseToken,
            sidCookie = sid,
            fetchedAtMs = System.currentTimeMillis(),
        )
    }.getOrNull()

    private fun deezerGwPost(
        method: String,
        apiToken: String,
        arl: String,
        sidCookie: String,
        jsonBody: String,
    ): String? = runCatching {
        val cookieHeader = if (sidCookie.isNotBlank()) "arl=$arl; $sidCookie" else "arl=$arl"
        val conn = (URI("https://www.deezer.com/ajax/gw-light.php?method=$method&input=3&api_version=1.0&api_token=$apiToken").toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 7_000
            readTimeout = 8_000
            doOutput = true
            setRequestProperty("User-Agent", BROWSER_UA)
            setRequestProperty("Cookie", cookieHeader)
            setRequestProperty("Content-Type", "application/json")
            outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
        }
        try {
            if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    override suspend fun fetchDeezerTrendingArtists(limit: Int): List<TrendingArtistItem> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 15)
        val fetchCount = (safeLimit * 3).coerceAtMost(30)
        val raw = httpGet("https://api.deezer.com/chart/0/artists?limit=$fetchCount") ?: return@withContext emptyList()
        runCatching {
            val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
            val out = mutableListOf<TrendingArtistItem>()
            for (i in 0 until data.length()) {
                if (out.size >= safeLimit) break
                val ar = data.optJSONObject(i) ?: continue
                val id = ar.optString("id").takeIf { it.isNotBlank() } ?: continue
                val name = ar.optString("name").ifBlank { continue }
                if (isNonMusicAudioDrama(name)) continue
                val pic = ar.optString("picture_xl")
                    .ifBlank { ar.optString("picture_big") }
                    .ifBlank { ar.optString("picture_medium") }
                val fans = ar.optLong("nb_fan", 0L)
                val topTrack = parseDeezerTracks(
                    httpGet("https://api.deezer.com/artist/$id/top?limit=1"),
                    fallbackCover = pic,
                ).firstOrNull()
                out.add(
                    TrendingArtistItem(
                        id = id,
                        name = name,
                        imageUrl = pic,
                        subtitle = topTrack?.title ?: "Trending",
                        fansCount = fans,
                        artwork = paletteForKey(name),
                        featuredTrack = topTrack,
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun isNonMusicAudioDrama(name: String): Boolean {
        val lower = name.trim().lowercase()
        return lower.startsWith("die drei") ||
            lower == "tkkg" ||
            lower.startsWith("bibi blocksberg") ||
            lower.startsWith("bibi & tina") ||
            lower.startsWith("benjamin blümchen") ||
            lower.startsWith("fünf freunde")
    }

    override suspend fun fetchDeezerTrendingTracks(limit: Int): List<TrackItem> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 40)
        parseDeezerTracks(httpGet("https://api.deezer.com/chart/0/tracks?limit=$safeLimit"))
    }

    override suspend fun fetchEditorialNewReleases(limit: Int): List<AlbumItem> = withContext(Dispatchers.IO) {
        val safeLimit = limit.coerceIn(1, 30)
        val raw = httpGet("https://api.deezer.com/editorial/0/releases?limit=$safeLimit")
            ?: httpGet("https://api.deezer.com/chart/0/albums?limit=$safeLimit")
            ?: return@withContext emptyList()
        runCatching {
            val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
            (0 until data.length()).mapNotNull { i ->
                val al = data.optJSONObject(i) ?: return@mapNotNull null
                val id = al.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = al.optString("title").ifBlank { return@mapNotNull null }
                val artistObj = al.optJSONObject("artist")
                val artist = artistObj?.optString("name").orEmpty().ifBlank { "Ukjent artist" }
                val artistId = artistObj?.optString("id").orEmpty()
                val cover = al.optString("cover_big").ifBlank { al.optString("cover_medium") }
                val year = al.optString("release_date", "").take(10).ifBlank { "Nyhet" }
                AlbumItem(
                    id = "deezer_alb:$id",
                    title = title,
                    artist = artist,
                    year = year.take(4),
                    format = al.optString("record_type", "album").uppercase(),
                    artwork = paletteForKey("$artist|$title"),
                    coverUrl = cover,
                    artistId = artistId,
                )
            }
        }.getOrDefault(emptyList())
    }

    override suspend fun fetchGenreTracks(genreId: String, limit: Int): List<TrackItem> = withContext(Dispatchers.IO) {
        val safeId = genreId.filter { it.isDigit() }.ifBlank { "0" }
        val safeLimit = limit.coerceIn(1, 40)
        parseDeezerTracks(httpGet("https://api.deezer.com/chart/$safeId/tracks?limit=$safeLimit"))
    }

    override suspend fun fetchFollowedArtistsNewReleases(followed: List<FollowedArtist>): List<ArtistReleaseAlert> = withContext(Dispatchers.IO) {
        val alerts = mutableListOf<ArtistReleaseAlert>()
        for (artist in followed.take(15)) {
            val resolvedId = artist.artistId.takeIf { it.isNotBlank() && it.all(Char::isDigit) }
                ?: findDeezerArtistId(artist.name)
                ?: continue
            val raw = httpGet("https://api.deezer.com/artist/$resolvedId/albums?limit=6") ?: continue
            runCatching {
                val data = JSONObject(raw).optJSONArray("data") ?: JSONArray()
                for (i in 0 until data.length()) {
                    val al = data.optJSONObject(i) ?: continue
                    val albId = al.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val title = al.optString("title").ifBlank { continue }
                    val releaseDate = al.optString("release_date", "").ifBlank { "2024-01-01" }
                    val recordType = al.optString("record_type", "album").uppercase()
                    val cover = al.optString("cover_big").ifBlank { al.optString("cover_medium") }
                    alerts.add(
                        ArtistReleaseAlert(
                            id = "rel:$resolvedId:$albId",
                            albumId = "deezer_alb:$albId",
                            artistName = artist.name,
                            artistId = resolvedId,
                            title = title,
                            recordType = recordType,
                            releaseDate = releaseDate,
                            coverUrl = cover,
                            artwork = paletteForKey("${artist.name}|$title"),
                        )
                    )
                }
            }
        }
        alerts
            .distinctBy { "${it.artistName.lowercase()}|${it.title.lowercase()}" }
            .sortedByDescending { it.releaseDate }
            .take(25)
    }

    override suspend fun matchExternalTrack(
        isrc: String,
        title: String,
        artist: String,
        fallbackCover: String,
    ): TrackItem? = withContext(Dispatchers.IO) {
        if (isrc.isNotBlank()) {
            val raw = httpGet("https://api.deezer.com/track/isrc:${URLEncoder.encode(isrc.trim(), "UTF-8")}")
            if (!raw.isNullOrBlank()) {
                runCatching {
                    val obj = JSONObject(raw)
                    if (!obj.has("error") && obj.optString("id").isNotBlank()) {
                        return@withContext parseSingleDeezerTrack(obj, 1, fallbackCover)
                    }
                }
            }
        }
        val cleanArtist = artist.substringBefore(",").trim()
        val advQ = URLEncoder.encode("artist:\"$cleanArtist\" track:\"$title\"", "UTF-8")
        val advMatch = parseDeezerTracks(httpGet("https://api.deezer.com/search?q=$advQ&limit=3"), fallbackCover = fallbackCover).firstOrNull()
        if (advMatch != null) return@withContext advMatch
        searchBestDeezerTrack(title, cleanArtist)?.let { t ->
            if (t.coverUrl.isBlank() && fallbackCover.isNotBlank()) t.copy(coverUrl = fallbackCover) else t
        }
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
                    qualityLabel = if (savedArl().isNotBlank()) "Deezer HiFi" else "Deezer • Forhåndsvisning",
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
                        qualityLabel = if (savedArl().isNotBlank()) "iTunes Toppliste • Deezer HiFi" else "iTunes Toppliste • Norge",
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
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                parseSingleDeezerTrack(item, i + 1, fallbackCover, fallbackAlbum)?.let(out::add)
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun parseSingleDeezerTrack(
        item: JSONObject,
        number: Int,
        fallbackCover: String = "",
        fallbackAlbum: String = "",
    ): TrackItem? {
        val id = item.optString("id").takeIf { it.isNotBlank() } ?: return null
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
        val hasArl = savedArl().isNotBlank()
        return TrackItem(
            id = "deezer:$id",
            number = number,
            title = title,
            artist = artist,
            album = album,
            durationSec = item.optInt("duration", 180).coerceAtLeast(1),
            qualityLabel = if (hasArl) "Deezer HiFi" else "Deezer • 30s forhåndsvisning",
            playCountLabel = rankLabel,
            artwork = paletteForKey("$artist|$album"),
            coverUrl = cover,
            previewUrl = preview,
            origin = "deezer",
            sourceRef = id,
        )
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
        private const val BROWSER_UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    }
}
