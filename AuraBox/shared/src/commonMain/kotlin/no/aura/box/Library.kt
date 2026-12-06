package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Min liste and Likte: TMDB keys ("tmdb:movie:603"), stored on the device as on the TV. */
internal class Library(private val store: KeyValueStore, private val change: (String, Boolean, Boolean) -> Unit = { _, _, _ -> }) {
    var saved by mutableStateOf(read("watchlist"))
        private set
    var liked by mutableStateOf(read("liked"))
        private set
    var watchedEpisodes by mutableStateOf(read("watched-episodes"))
        private set

    private fun read(key: String): Set<String> =
        store.get(key)?.split(',')?.filter { it.startsWith("tmdb:") }?.toCollection(LinkedHashSet()).orEmpty()

    private fun write(key: String, value: Set<String>) = store.put(key, value.joinToString(","))

    fun toggleSaved(key: String) { saved = if (key in saved) saved - key else saved + key; write("watchlist", saved); change(key, true, key in saved) }
    fun toggleLiked(key: String) { liked = if (key in liked) liked - key else liked + key; write("liked", liked); change(key, false, key in liked) }
    fun pendingAuraSync(server: String): List<AuraVideoChange> = buildList {
        for ((kind, local) in listOf("watchlist" to saved, "liked" to liked)) {
            val previous = read("aurasync.$server.$kind")
            (local - previous).forEach { add(AuraVideoChange(it, kind == "watchlist", true)) }
            (previous - local).forEach { add(AuraVideoChange(it, kind == "watchlist", false)) }
        }
    }

    fun mergeAuraSync(server: String, state: AuraVideoSync) {
        fun merge(kind: String, local: Set<String>, remote: Set<String>): Set<String> {
            val source = "aurasync.$server.$kind"
            val merged = (local - read(source)) + remote
            write(source, remote)
            write(kind, merged)
            return merged
        }
        saved = merge("watchlist", saved, state.saved)
        liked = merge("liked", liked, state.liked)
    }
    fun toggleEpisodeWatched(key: String) {
        markEpisodes(listOf(key), key !in watchedEpisodes)
    }

    fun markEpisodes(keys: Collection<String>, seen: Boolean) {
        watchedEpisodes = if (seen) watchedEpisodes + keys else watchedEpisodes - keys.toSet()
        write("watched-episodes", watchedEpisodes)
    }
}

/** Alternate up to ten titles of each type, preserving their order within each type. */
fun <T : Any> mixedWatchlist(movies: List<T>, series: List<T>): List<T> =
    (0 until 10).flatMap { index -> listOfNotNull(movies.getOrNull(index), series.getOrNull(index)) }

internal data class AuraVideoChange(val key: String, val watchlist: Boolean, val enabled: Boolean)

internal suspend fun syncAuraVideoNow(store: KeyValueStore, extension: AuraExtensions, profileId: String): Boolean {
    val server = extension.auraSyncServer ?: return false
    for (change in Library(store).pendingAuraSync(server)) {
        if (extension.auraSyncServer != server || !extension.pushAuraVideoChange(change.key, change.watchlist, change.enabled, profileId)) return false
    }
    val remote = extension.fetchAuraVideoSync(profileId) ?: return false
    if (extension.auraSyncServer != server) return false
    Library(store).mergeAuraSync(server, remote)
    return true
}
