package no.aura.launcher

import no.aura.box.t

import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbTitle

internal enum class EditorialShelfLayout { POSTER, LANDSCAPE, GENRE }

internal data class EditorialShelf(
    val id: String,
    val title: String,
    val items: List<TmdbTitle>,
    val layout: EditorialShelfLayout = EditorialShelfLayout.POSTER,
)

internal data class EditorialPage(
    val hero: TmdbTitle?,
    val shelves: List<EditorialShelf>,
)

private fun List<TmdbTitle>.editorialItems(type: MediaType? = null, limit: Int): List<TmdbTitle> =
    asSequence()
        .filter { type == null || it.ref.type == type }
        .distinctBy { it.ref.key }
        .take(limit)
        .toList()

internal fun popularEditorialPage(
    popularMovies: List<TmdbTitle>,
    popularTv: List<TmdbTitle>,
    latestMovies: List<TmdbTitle>,
    latestTv: List<TmdbTitle>,
): EditorialPage {
    val shelves = listOf(
        EditorialShelf("popular_movies", t("Popular movies"), popularMovies.editorialItems(MediaType.MOVIE, 20)),
        EditorialShelf("popular_tv", t("Popular TV shows"), popularTv.editorialItems(MediaType.TV, 20)),
        EditorialShelf("latest_movies", t("New movies"), latestMovies.editorialItems(MediaType.MOVIE, 20)),
        EditorialShelf("latest_tv", t("New TV shows"), latestTv.editorialItems(MediaType.TV, 20)),
    ).filter { it.items.isNotEmpty() }
    return EditorialPage(shelves.firstOrNull()?.items?.firstOrNull(), shelves)
}

internal fun mediaEditorialPage(
    type: MediaType,
    recommended: List<TmdbTitle>,
    forYou: List<TmdbTitle>,
    continueItems: List<TmdbTitle>,
    todaysPicks: List<TmdbTitle>,
    serverItems: List<TmdbTitle>,
    genreShelves: List<Pair<String, List<TmdbTitle>>>,
): EditorialPage {
    fun shelf(id: String, title: String, source: List<TmdbTitle>, layout: EditorialShelfLayout = EditorialShelfLayout.POSTER) =
        EditorialShelf(id, title, source.editorialItems(type, 15), layout)

    val shelves = buildList {
        add(shelf("for_you", "For deg", forYou))
        add(shelf("continue", t("Continue watching"), continueItems, EditorialShelfLayout.LANDSCAPE))
        add(shelf("todays_picks", "Dagens utvalg", todaysPicks))
        add(shelf("server", "Nylig fra medieserver", serverItems))
        val genreEntries = genreShelves.mapNotNull { (_, items) -> items.firstOrNull { it.ref.type == type } }
        add(EditorialShelf("genres", "Utforsk sjangere", genreEntries.distinctBy { it.ref.key }.take(15), EditorialShelfLayout.GENRE))
        genreShelves.forEach { (name, items) ->
            add(shelf("genre_${name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')}", name, items))
        }
    }.filter { it.items.isNotEmpty() }
    return EditorialPage(recommended.editorialItems(type, 1).firstOrNull() ?: shelves.firstOrNull()?.items?.firstOrNull(), shelves)
}

internal fun mediaShelfOrder(hasServer: Boolean): List<String> = buildList {
    add("for_you")
    add("continue")
    add("todays_picks")
    if (hasServer) add("server")
    add("genres")
}
