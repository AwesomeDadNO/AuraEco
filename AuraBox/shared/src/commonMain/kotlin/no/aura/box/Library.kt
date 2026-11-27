package no.aura.box

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Min liste and Likte: TMDB keys ("tmdb:movie:603"), stored on the device as on the TV. */
internal class Library(private val store: KeyValueStore) {
    var saved by mutableStateOf(read("watchlist"))
        private set
    var liked by mutableStateOf(read("liked"))
        private set
    var watchedEpisodes by mutableStateOf(read("watched-episodes"))
        private set

    private fun read(key: String): Set<String> =
        store.get(key)?.split(',')?.filter { it.startsWith("tmdb:") }?.toCollection(LinkedHashSet()).orEmpty()

    private fun write(key: String, value: Set<String>) = store.put(key, value.joinToString(","))

    fun toggleSaved(key: String) { saved = if (key in saved) saved - key else saved + key; write("watchlist", saved) }
    fun toggleLiked(key: String) { liked = if (key in liked) liked - key else liked + key; write("liked", liked) }
    fun toggleEpisodeWatched(key: String) {
        watchedEpisodes = if (key in watchedEpisodes) watchedEpisodes - key else watchedEpisodes + key
        write("watched-episodes", watchedEpisodes)
    }
}
