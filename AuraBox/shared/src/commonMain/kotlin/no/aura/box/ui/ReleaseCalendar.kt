package no.aura.box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.box.*
import no.aura.os.v2.tmdb.*

private data class CalendarRelease(val date: String, val title: TmdbTitle, val episode: String? = null)

@Composable
fun WatchlistReleaseCalendar(
    keys: Set<String>, canWatch: (String?) -> Boolean = { true },
    open: (TmdbTitle) -> Unit = {}, openKey: ((String) -> Unit)? = null,
) {
    val day = today()
    val language = I18n.language
    val allowed by rememberUpdatedState(canWatch)
    val releases by produceState<List<CalendarRelease>?>(null, keys, day, language) {
        value = null
        val slots = Semaphore(4)
        value = coroutineScope {
            keys.mapNotNull(TitleRef::parse).map { ref ->
                async {
                    slots.withPermit {
                        val detail = (Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return@withPermit emptyList()
                        if (!allowed(detail.certification)) return@withPermit emptyList()
                        val title = detail.asTitle()
                        if (ref.type == MediaType.MOVIE) {
                            return@withPermit listOfNotNull(detail.date?.takeIf { it >= day }?.let { CalendarRelease(it, title) })
                        }
                        val next = detail.nextAiredEpisode
                        val season = next?.season ?: detail.seasons ?: return@withPermit emptyList()
                        val episodes = (Catalog.episodes(ref, season) as? TmdbResult.Ok)?.value.orEmpty()
                        (episodes + listOfNotNull(next?.episode)).filter { !it.airDate.isNullOrBlank() }.distinctBy { it.number }.mapNotNull { ep ->
                            val date = ep.airDate?.takeIf { it >= day } ?: return@mapNotNull null
                            CalendarRelease(date, title, "S${season}E${ep.number} · ${ep.name}")
                        }
                    }
                }
            }.awaitAll().flatten().sortedWith(compareBy({ it.date }, { it.title.title }, { it.episode.orEmpty() }))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(t("Release calendar"))
        val entries = releases
        when {
            entries == null && keys.isNotEmpty() -> Text(t("Loading …"), color = Color.LightGray)
            entries.isNullOrEmpty() -> Text(t("No dated releases in My List."), color = Color.LightGray)
            else -> entries.groupBy { it.date }.forEach { (date, dayEntries) ->
                Text(date, color = Orange)
                dayEntries.forEach { entry ->
                    Pill(listOfNotNull(entry.title.title, entry.episode).joinToString(" · ")) { if (openKey != null) openKey(entry.title.ref.key) else open(entry.title) }
                }
            }
        }
    }
}
