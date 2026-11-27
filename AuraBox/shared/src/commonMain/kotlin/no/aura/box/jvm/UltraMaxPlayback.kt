package no.aura.box.jvm

import kotlinx.coroutines.IO

import no.aura.box.t
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.box.Catalog
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.ultramax.*

/** The UltraMax setup exactly as on the TV (PlaybackSettings in Playback.kt): same code format, client, routes and storage contract. */
internal class PlaybackSettings(private val store: UltraCodeStore) {
    var initialized by mutableStateOf(false)
        private set
    var connected by mutableStateOf(false)
        private set
    val client = UltraMaxClient(UrlConnectionUltraHttp())

    suspend fun refresh() {
        connected = withContext(Dispatchers.IO) { store.load() != null }
        initialized = true
    }

    suspend fun connect(raw: String): String {
        val code = UltraCode.parse(raw) ?: return t("Enter a valid UltraMax code.")
        if (client.verify(code) !is UltraResult.Ok) return t("Could not verify the UltraMax code.")
        val saved = withContext(Dispatchers.IO) { store.save(code) }
        if (saved) connected = true
        return if (saved) t("UltraMax is connected.") else t("Could not save the connection.")
    }

    suspend fun disconnect() {
        withContext(Dispatchers.IO) { store.clear() }
        connected = false
    }

    suspend fun sources(ref: TitleRef, season: Int?, episode: Int?): List<UltraStream> {
        val code = withContext(Dispatchers.IO) { store.load() } ?: return emptyList()
        val imdb = (Catalog.details(ref) as? TmdbResult.Ok)?.value?.imdbId
            ?.takeIf { UltraRoute.IMDB.matches(it) } ?: return emptyList()
        val route = if (ref.type == MediaType.MOVIE) UltraRoute.Movie(imdb)
        else UltraRoute.Episode(imdb, season?.takeIf { it in 1..999 } ?: return emptyList(),
            episode?.takeIf { it in 1..9999 } ?: return emptyList())
        return (client.streams(code, route) as? UltraResult.Ok)?.value.orEmpty()
    }
}
