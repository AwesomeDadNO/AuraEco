package no.aura.amp.desktop.core

data class LyricLine(
    val timeMs: Long?,
    val text: String,
)

sealed class LyricsResult {
    data object Loading : LyricsResult()
    data class Found(
        val synced: List<LyricLine> = emptyList(),
        val plain: List<String> = emptyList(),
        val instrumental: Boolean = false,
    ) : LyricsResult()

    data class Unavailable(val reason: String) : LyricsResult()
}

fun interface LyricsFetcher {
    suspend fun fetch(title: String, artist: String, album: String, durationSec: Int): LyricsResult
}

object NoOpLyricsFetcher : LyricsFetcher {
    override suspend fun fetch(title: String, artist: String, album: String, durationSec: Int): LyricsResult =
        LyricsResult.Unavailable("Ingen sangtekst tilgjengelig i frakoblet forhåndsvisning.")
}

private val lrcTimestampRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

/**
 * Parses standard LRC synced lyrics (`[mm:ss.xx] line`) into sorted [LyricLine] entries.
 */
fun parseSyncedLrc(raw: String): List<LyricLine> {
    if (raw.isBlank()) return emptyList()
    return raw.lineSequence()
        .flatMap { row ->
            val text = row.replace(lrcTimestampRegex, "").trim()
            if (text.isBlank()) {
                emptySequence()
            } else {
                lrcTimestampRegex.findAll(row).mapNotNull { match ->
                    val minutes = match.groupValues[1].toLongOrNull() ?: return@mapNotNull null
                    val seconds = match.groupValues[2].toLongOrNull() ?: return@mapNotNull null
                    val fracStr = match.groupValues[3]
                    val millis = when (fracStr.length) {
                        0 -> 0L
                        1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
                        2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
                        else -> fracStr.take(3).toLongOrNull() ?: 0L
                    }
                    LyricLine(timeMs = (minutes * 60L + seconds) * 1000L + millis, text = text)
                }
            }
        }
        .sortedBy { it.timeMs ?: Long.MAX_VALUE }
        .toList()
}
