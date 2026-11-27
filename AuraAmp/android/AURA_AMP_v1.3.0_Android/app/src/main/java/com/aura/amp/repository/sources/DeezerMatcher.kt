package com.aura.amp.repository.sources

import com.aura.amp.repository.DeezerApi
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Maps a [SourceTrack] from Spotify / Apple Music / YouTube Music to a playable Deezer [Track].
 *
 * Order: exact ISRC lookup → Deezer advanced search (`artist:"…" track:"…"`) → plain search, each candidate scored
 * on title, artist and duration so a wrong version (live, remix, a different song with the same name) is rejected
 * rather than silently imported. Calls are paced to stay under Deezer's public limit (50 requests / 5 s).
 */
object DeezerMatcher {
    private const val ACCEPT_SCORE = 0.62
    private const val MIN_CALL_INTERVAL_MS = 120L

    private val cache = ConcurrentHashMap<String, Track>()
    private val misses = ConcurrentHashMap.newKeySet<String>()
    private val paceLock = Mutex()
    private var lastCallAt = 0L

    data class MatchReport(val matched: List<Track>, val unmatched: List<SourceTrack>)

    /** Match many tracks, keeping source order. [onProgress] gets (done, total). */
    suspend fun matchAll(
        sourceKey: String,
        tracks: List<SourceTrack>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): MatchReport = withContext(Dispatchers.IO) {
        val gate = Semaphore(3)
        var done = 0
        val progressLock = Mutex()
        val results = coroutineScope {
            tracks.map { st ->
                async {
                    val m = gate.withPermit { match(sourceKey, st) }
                    progressLock.withLock { done++; onProgress(done, tracks.size) }
                    st to m
                }
            }.awaitAll()
        }
        MatchReport(
            matched = results.mapNotNull { it.second }.distinctBy { it.id },
            unmatched = results.filter { it.second == null }.map { it.first },
        )
    }

    suspend fun match(sourceKey: String, st: SourceTrack): Track? {
        if (st.title.isBlank()) return null
        val cacheKey = "$sourceKey:${st.sourceId.ifBlank { st.artist + "|" + st.title }}"
        cache[cacheKey]?.let { return it }
        if (cacheKey in misses) return null

        val found = findMatch(st)
        if (found != null) cache[cacheKey] = found else misses.add(cacheKey)
        return found
    }

    private suspend fun findMatch(st: SourceTrack): Track? {
        if (st.isrc.isNotBlank()) {
            paced { DeezerApi.trackByIsrc(st.isrc) }?.let { byIsrc ->
                // ISRC identifies the recording; only sanity-check that it isn't a data error.
                if (score(st, byIsrc) >= 0.35) return byIsrc
            }
        }
        val title = cleanTitle(st.title)
        val artist = primaryArtist(st.artist)
        val queries = buildList {
            if (artist.isNotBlank()) add("artist:\"$artist\" track:\"$title\"")
            add("$artist $title".trim())
            if (title != st.title.trim()) add("$artist ${st.title}".trim())
        }.distinct()

        var best: Pair<Track, Double>? = null
        for (q in queries) {
            val candidates = paced { DeezerApi.searchTracks(q, limit = 10) }
            for (c in candidates) {
                val s = score(st, c)
                if (best == null || s > best.second) best = c to s
            }
            if ((best?.second ?: 0.0) >= 0.9) break
        }
        return best?.takeIf { it.second >= ACCEPT_SCORE }?.first
    }

    // ---- scoring -------------------------------------------------------------------------------------------

    internal fun score(st: SourceTrack, c: Track): Double {
        val titleSim = similarity(normalize(cleanTitle(st.title)), normalize(cleanTitle(c.title)))
        val artistSim = maxOf(
            similarity(normalize(primaryArtist(st.artist)), normalize(primaryArtist(c.artist))),
            // "Artist feat. X" vs "Artist, X": compare on the full credit as well.
            similarity(normalize(st.artist), normalize(c.artist)),
        )
        var s = titleSim * 0.6 + artistSim * 0.4

        // Different version keywords on one side only = a different recording.
        val srcTags = versionTags(st.title)
        val candTags = versionTags(c.title)
        if (srcTags != candTags) s -= 0.25 * (srcTags - candTags).size + 0.15 * (candTags - srcTags).size

        if (st.durationSeconds > 0 && c.durationSeconds > 0) {
            val diff = abs(st.durationSeconds - c.durationSeconds)
            s -= when {
                diff <= 5 -> 0.0
                diff <= 15 -> 0.05
                diff <= 45 -> 0.2
                else -> 0.5
            }
        }
        return s
    }

    private val versionWords = listOf("live", "remix", "acoustic", "instrumental", "karaoke", "demo", "sped up", "slowed", "cover")

    private fun versionTags(title: String): Set<String> {
        val t = title.lowercase()
        return versionWords.filter { Regex("\\b${Regex.escape(it)}\\b").containsMatchIn(t) }.toSet()
    }

    /** Drop decoration that differs between services but not the song: (feat. …), - Remastered 2011, [Official Video]. */
    fun cleanTitle(title: String): String {
        var t = title
        t = t.replace(Regex("\\s*[(\\[](?:feat\\.?|ft\\.?|featuring|with)\\s[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("\\s*[(\\[][^)\\]]*(?:official|video|audio|lyrics?|visuali[sz]er|hd|4k|mv)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("\\s+-\\s+(?:\\d{4}\\s+)?(?:remaster(?:ed)?|single version|radio edit|mono|stereo)(?:\\s+\\d{4})?(?:\\s+version)?\\s*$", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("\\s*[(\\[](?:\\d{4}\\s+)?remaster(?:ed)?(?:\\s+\\d{4})?(?:\\s+version)?[)\\]]", RegexOption.IGNORE_CASE), "")
        t = t.replace(Regex("\\s+(?:feat\\.?|ft\\.?)\\s.+$", RegexOption.IGNORE_CASE), "")
        return t.trim().ifBlank { title.trim() }
    }

    fun primaryArtist(artist: String): String =
        artist.split(Regex("\\s*(?:,|&| x | feat\\.? | ft\\.? | featuring | and )\\s*", RegexOption.IGNORE_CASE))
            .firstOrNull()?.trim().orEmpty().ifBlank { artist.trim() }

    private fun normalize(s: String): String =
        Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace("&", " and ")
            .replace(Regex("[^\\p{L}\\p{Nd}]+"), " ")
            .trim()

    /** Token overlap with a containment bonus, so "hello" vs "hello hello" isn't a perfect match but is close. */
    private fun similarity(a: String, b: String): Double {
        if (a.isBlank() || b.isBlank()) return 0.0
        if (a == b) return 1.0
        val ta = a.split(' ').filter { it.isNotBlank() }.toSet()
        val tb = b.split(' ').filter { it.isNotBlank() }.toSet()
        val inter = ta.intersect(tb).size.toDouble()
        val jaccard = inter / ta.union(tb).size
        val containment = inter / minOf(ta.size, tb.size)
        return maxOf(jaccard, containment * 0.85)
    }

    private suspend fun <T> paced(block: () -> T): T {
        paceLock.withLock {
            val wait = lastCallAt + MIN_CALL_INTERVAL_MS - System.currentTimeMillis()
            if (wait > 0) delay(wait)
            lastCallAt = System.currentTimeMillis()
        }
        return block()
    }
}
