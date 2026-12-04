package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.UserPreferences
import com.aura.amp.data.UserPreferences.AudioQuality
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

object EclipseManager {
    private const val BROWSER_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    private data class DeezerSession(
        val arl: String,
        val apiToken: String,
        val licenseToken: String,
        val sidCookie: String,
        val fetchedAtMs: Long,
    )

    @Volatile private var deezerSession: DeezerSession? = null

    private val _lastResolvedQuality = MutableStateFlow("")
    val lastResolvedQuality: StateFlow<String> = _lastResolvedQuality.asStateFlow()

    fun getManifestUrl(context: Context): String {
        val arlToken = UserPreferences.getDeezerArlToken(context)
        if (arlToken.isBlank()) return ""
        return "https://eclipse.ultramax.vip/$arlToken/manifest.json"
    }

    /**
     * Validates Deezer ARL Token against Eclipse manifest endpoint or directly against Deezer API.
     */
    suspend fun validateArlToken(arlToken: String): Boolean = withContext(Dispatchers.IO) {
        val clean = arlToken.trim()
        if (clean.length < 32) return@withContext false
        val eclipseOk = runCatching {
            val conn = (URL("https://eclipse.ultramax.vip/$clean/manifest.json").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "AURA-AMP/2.0")
            }
            try { conn.responseCode == 200 } finally { conn.disconnect() }
        }.getOrDefault(false)
        if (eclipseOk) return@withContext true
        fetchDeezerSession(clean) != null
    }

    /**
     * Resolves full audio stream URL matching the user's selected [AudioQuality] in Settings:
     * 1. Direct Deezer HiFi API (`FLAC` / `MP3_320` / `MP3_128`) decrypted on-the-fly through [DeezerHiFiProxy]
     *    so playback & downloads get real FLAC or 320 kbps instead of getting stuck at 128 kbps.
     * 2. Eclipse fallback with explicit quality/format/bitrate query parameters and best-stream selection.
     */
    suspend fun resolveFullStreamUrl(context: Context, track: Track, fallbackUrl: String): String = withContext(Dispatchers.IO) {
        val arlToken = UserPreferences.getDeezerArlToken(context).trim()
        if (arlToken.isBlank()) {
            _lastResolvedQuality.value = ""
            return@withContext fallbackUrl
        }

        val preferredQuality = UserPreferences.getPreferredAudioQuality(context)

        var deezerId = track.id.removePrefix("deezer:")
        // If track ID is not purely numeric (e.g. iTunes ID), search Deezer to get real numeric track ID
        if (deezerId.isBlank() || !deezerId.all { it.isDigit() }) {
            try {
                val query = "${track.artist} ${track.title}".trim()
                val searchUrl = "https://api.deezer.com/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}"
                val jsonStr = URL(searchUrl).readText()
                val data = JSONObject(jsonStr).optJSONArray("data")
                if (data != null && data.length() > 0) {
                    deezerId = data.getJSONObject(0).optString("id", deezerId)
                }
            } catch (_: Exception) {}
        }

        if (deezerId.isNotBlank() && deezerId.all { it.isDigit() }) {
            // 1. Force requested quality directly via Deezer ARL HiFi API + local Blowfish decryption proxy
            resolveDirectDeezerHiFi(arlToken, deezerId, preferredQuality)?.let { (url, label) ->
                _lastResolvedQuality.value = label
                return@withContext url
            }

            // 2. Fallback to Eclipse with explicit quality parameters matching the user's selection
            resolveEclipseWithQuality(arlToken, deezerId, preferredQuality)?.let { (url, label) ->
                _lastResolvedQuality.value = label
                return@withContext url
            }
        }

        _lastResolvedQuality.value = "30s Preview"
        fallbackUrl
    }

    private fun resolveDirectDeezerHiFi(
        arl: String,
        songId: String,
        quality: AudioQuality,
    ): Pair<String, String>? = runCatching {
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
            AudioQuality.LOSSLESS_FLAC -> buildList {
                if (hasFlac) add("FLAC")
                if (has320) add("MP3_320")
                add("MP3_128")
            }
            AudioQuality.HIGH_320 -> buildList {
                if (has320) add("MP3_320")
                add("MP3_128")
            }
            AudioQuality.STANDARD_128 -> listOf("MP3_128")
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
        val proxyUrl = DeezerHiFiProxy.proxyDeezerEncryptedStream(cdnUrl, songId, contentType) ?: return@runCatching null
        val label = when (formatName.uppercase()) {
            "FLAC" -> "FLAC • 16-bit / 44.1 kHz"
            "MP3_320" -> "MP3 • 320 kbps"
            else -> "MP3 • 128 kbps"
        }
        proxyUrl to label
    }.getOrNull()

    private fun resolveEclipseWithQuality(
        arl: String,
        deezerId: String,
        quality: AudioQuality,
    ): Pair<String, String>? {
        val label = when (quality) {
            AudioQuality.LOSSLESS_FLAC -> "FLAC • Eclipse"
            AudioQuality.HIGH_320 -> "MP3 • 320 kbps (Eclipse)"
            AudioQuality.STANDARD_128 -> "MP3 • 128 kbps (Eclipse)"
        }
        val urlsToTry = listOf(
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId?quality=${quality.deezerFormat}&format=${quality.deezerFormat}&bitrate=${quality.eclipseBitrate}",
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId?quality=${quality.key}",
            "https://eclipse.ultramax.vip/$arl/stream/$deezerId",
        )
        for (urlStr in urlsToTry) {
            val found = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    setRequestProperty("User-Agent", "AURA-AMP/2.0")
                }
                try {
                    if (conn.responseCode in 200..299) {
                        val body = conn.inputStream.bufferedReader().use { it.readText() }
                        if (body.trimStart().startsWith("{")) {
                            val json = JSONObject(body)
                            val directUrl = json.optString("url", "").takeIf { it.isNotBlank() }
                            val streams = json.optJSONArray("streams")
                            if (streams != null && streams.length() > 0) {
                                pickBestEclipseStream(streams, quality) ?: directUrl
                            } else {
                                directUrl
                            }
                        } else null
                    } else null
                } finally {
                    conn.disconnect()
                }
            }.getOrNull()
            if (!found.isNullOrBlank()) return found to label
        }
        return null
    }

    private fun pickBestEclipseStream(streams: JSONArray, quality: AudioQuality): String? {
        val candidates = (0 until streams.length()).mapNotNull { i ->
            val o = streams.optJSONObject(i) ?: return@mapNotNull null
            val u = o.optString("url").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val q = (o.optString("quality") + " " + o.optString("format") + " " + o.optString("title")).uppercase()
            val score = when (quality) {
                AudioQuality.LOSSLESS_FLAC -> when {
                    "FLAC" in q -> 300
                    "320" in q -> 200
                    else -> 100
                }
                AudioQuality.HIGH_320 -> when {
                    "320" in q -> 300
                    "FLAC" in q -> 200
                    else -> 100
                }
                AudioQuality.STANDARD_128 -> when {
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
}
