package no.aura.amp.desktop.core

data class CompanionTrack(val title: String, val artist: String, val artwork: String, val durationMs: Long = 0L)

data class CompanionShelf(
    val upcoming: List<CompanionTrack> = emptyList(),
    val playlist: String? = null,
    val playlistCount: Int = 0,
)

fun <T> nextCompanionTracks(queue: List<T>, index: Int, repeatAll: Boolean): List<T> {
    if (index !in queue.indices || queue.size < 2) return emptyList()
    val remaining = queue.drop(index + 1)
    return if (repeatAll) (remaining + queue.take(index)).take(2) else remaining.take(2)
}
