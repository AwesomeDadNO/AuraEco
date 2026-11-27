package no.aura.box

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

data class ReleaseAlert(
    val id: String,
    val title: String,
    val description: String,
    val date: String,
    val video: TmdbTitle? = null,
    val artistKey: String? = null,
)

internal suspend fun releaseAlerts(saved: Set<String>, extensions: AuraExtensions?): List<ReleaseAlert> = coroutineScope {
    val through = LocalDate.parse(today())
    val from = (through - DatePeriod(days = 13)).toString()
    val until = through.toString()
    val music = async { extensions?.musicReleaseAlerts(from, until).orEmpty() }
    val video = saved.mapNotNull(TitleRef::parse).chunked(4).flatMap { batch ->
        batch.map { ref -> async { videoReleaseAlerts(ref, from..until) } }.awaitAll().flatten()
    }
    (video + music.await()).distinctBy(ReleaseAlert::id).sortedByDescending(ReleaseAlert::date)
}

private suspend fun videoReleaseAlerts(ref: TitleRef, window: ClosedRange<String>): List<ReleaseAlert> {
    val details = (Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return emptyList()
    val title = details.asTitle()
    if (ref.type == MediaType.MOVIE) {
        val date = title.date?.takeIf { it in window } ?: return emptyList()
        return listOf(ReleaseAlert("${ref.key}:release", title.title, t("Movie released"), date, video = title))
    }
    val aired = details.lastAiredEpisode ?: return emptyList()
    if (aired.episode.airDate?.let { it in window } != true) return emptyList()
    val season = (Catalog.episodes(ref, aired.season) as? TmdbResult.Ok)?.value ?: listOf(aired.episode)
    return season.mapNotNull { episode ->
        val date = episode.airDate?.takeIf { it in window } ?: return@mapNotNull null
        val summary = listOf(t("New episode"), "S${aired.season} E${episode.number}", episode.name)
            .filter(String::isNotBlank).joinToString(" · ")
        ReleaseAlert("${ref.key}:${aired.season}:${episode.number}", title.title, summary, date, video = title)
    }
}
