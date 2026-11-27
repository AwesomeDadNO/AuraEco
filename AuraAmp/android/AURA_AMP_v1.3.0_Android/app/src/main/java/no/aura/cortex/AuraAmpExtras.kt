package no.aura.cortex

// AuraAmp-only helpers. The AuraConnect / AuraGuard core itself comes from ../AuraConnect/core.

class AuraListeningStats(val storage: AuraListeningStatsStorage) {
    fun recordPlayback(ms: Long): AuraListeningStatsSnapshot {
        val total = storage.readTotalPlaybackMs() + ms
        val week = storage.readWeekPlaybackMs() + ms
        storage.write(total, 0L, week)
        return AuraListeningStatsSnapshot(total, week)
    }
    fun snapshot(): AuraListeningStatsSnapshot = AuraListeningStatsSnapshot(storage.readTotalPlaybackMs(), storage.readWeekPlaybackMs())
}
data class AuraListeningStatsSnapshot(val totalPlaybackMs: Long, val currentWeekPlaybackMs: Long)
interface AuraListeningStatsStorage {
    fun readTotalPlaybackMs(): Long
    fun readWeekStartEpochDay(): Long
    fun readWeekPlaybackMs(): Long
    fun write(totalPlaybackMs: Long, weekStartEpochDay: Long, weekPlaybackMs: Long)
}

sealed class AuraLyricsLookup {
    data class Found(val instrumental: Boolean, val syncedLyrics: String, val plainLyrics: String) : AuraLyricsLookup()
    data class RateLimited(val retryAfterSeconds: Int) : AuraLyricsLookup()
    data class Failed(val message: String) : AuraLyricsLookup()
}

object AuraLyricsClient {
    fun fetch(title: String, artist: String, album: String = "", durationSeconds: Int = 0): AuraLyricsLookup {
        return AuraLyricsLookup.Found(false, "", "$title by $artist")
    }
}

data class AuraQuote(val text: String, val author: String)
object AuraDailyQuoteClient {
    fun fetch(): AuraQuote? = AuraQuote("Music is the universal language of mankind.", "Henry Wadsworth Longfellow")
}

