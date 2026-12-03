package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder

/**
 * Fetches synced (LRC) and plain lyrics from LRCLIB (same provider used in AuraBox AmpPlayerUi).
 */
class DesktopLyricsFetcher : LyricsFetcher {
    override suspend fun fetch(
        title: String,
        artist: String,
        album: String,
        durationSec: Int,
    ): LyricsResult = withContext(Dispatchers.IO) {
        if (title.isBlank() || artist.isBlank()) {
            return@withContext LyricsResult.Unavailable("Velg en låt for å vise sangtekst.")
        }
        val query = buildList {
            add("artist_name=${URLEncoder.encode(artist.trim(), "UTF-8")}")
            add("track_name=${URLEncoder.encode(title.trim(), "UTF-8")}")
            if (album.isNotBlank()) add("album_name=${URLEncoder.encode(album.trim(), "UTF-8")}")
            if (durationSec > 0) add("duration=$durationSec")
        }.joinToString("&")

        runCatching {
            val conn = (URI("https://lrclib.net/api/get?$query").toURL().openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 6_000
                readTimeout = 8_000
                setRequestProperty("User-Agent", "AuraAmp-Desktop/1.0 (https://aurasystems.no)")
                setRequestProperty("Accept", "application/json")
            }
            try {
                when (conn.responseCode) {
                    in 200..299 -> {
                        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                        val instrumental = json.optBoolean("instrumental", false)
                        val syncedRaw = json.optString("syncedLyrics", "").takeUnless { it == "null" }.orEmpty()
                        val plainRaw = json.optString("plainLyrics", "").takeUnless { it == "null" }.orEmpty()
                        val synced = parseSyncedLrc(syncedRaw)
                        val plain = plainRaw.lines().dropLastWhile { it.isBlank() }
                        if (instrumental || synced.isNotEmpty() || plain.isNotEmpty()) {
                            LyricsResult.Found(synced = synced, plain = plain, instrumental = instrumental)
                        } else {
                            LyricsResult.Unavailable("Ingen sangtekst funnet for «$title».")
                        }
                    }
                    404 -> LyricsResult.Unavailable("Ingen sangtekst funnet for «$title».")
                    429 -> LyricsResult.Unavailable("Sangteksttjenesten er midlertidig begrenset — prøv igjen om litt.")
                    else -> LyricsResult.Unavailable("Kunne ikke hente sangtekst (HTTP ${conn.responseCode}).")
                }
            } finally {
                conn.disconnect()
            }
        }.getOrElse {
            LyricsResult.Unavailable("Ingen nettverkstilgang for sangtekst.")
        }
    }
}
