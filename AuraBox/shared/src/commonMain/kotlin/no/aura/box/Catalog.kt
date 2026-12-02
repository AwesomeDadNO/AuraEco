package no.aura.box

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import no.aura.os.v2.tmdb.*

internal fun today(): String = kotlin.time.Clock.System.todayIn(TimeZone.currentSystemDefault()).toString()

/** The TMDB catalogue, as on the TV (same repository, caches and rules). */
internal object Catalog {
    private val config = TmdbConfig(AuraKeys.TMDB_READ_TOKEN)
    private val http = KtorTmdbHttp(config, Net.client)
    private val repo: TmdbRepository = if (config.isConfigured) CachingTmdbRepository(http, config) else NotConfiguredTmdbRepository
    val configured get() = config.isConfigured

    suspend fun load(page: Int = 1) = coroutineScope {
        val movies = async { repo.feed(Feed.TRENDING_MOVIE, page) }
        val series = async { repo.feed(Feed.TRENDING_TV, page) }
        Sections(movies.await(), series.await())
    }

    suspend fun upcoming(): Sections = coroutineScope {
        val now = LocalDate.parse(today())
        val from = (now + DatePeriod(days = 1)).toString()
        val through = (now + DatePeriod(days = 90)).toString()
        val movies = async { repo.upcoming(MediaType.MOVIE, from, through) }
        val shows = async { repo.upcoming(MediaType.TV, from, through) }
        Sections(movies.await(), shows.await())
    }

    suspend fun search(query: String) = coroutineScope {
        val movies = async { repo.search(MediaType.MOVIE, query) }
        val series = async { repo.search(MediaType.TV, query) }
        Sections(movies.await(), series.await())
    }

    suspend fun details(ref: TitleRef) = repo.details(ref)
    suspend fun episodes(ref: TitleRef, season: Int) = repo.season(ref, season)
    suspend fun genres(type: MediaType) = repo.genreList(type)

    suspend fun browse(type: MediaType, genre: Int?, latest: Boolean): TmdbResult<TmdbPage> {
        if (genre == AnimeGenre) return repo.anime(type, latest, today())
        if (genre != null) return repo.categoryFeed(type, genre, if (latest) CategoryFeed.NEW else CategoryFeed.POPULAR, today = today())
        return if (latest) {
            if (type == MediaType.MOVIE) repo.feed(Feed.NOW_PLAYING) else repo.latestTv(today = today())
        } else repo.feed(if (type == MediaType.MOVIE) Feed.POPULAR_MOVIE else Feed.POPULAR_TV)
    }

    suspend fun availability(ref: TitleRef, country: String): Availability? {
        if (!config.isConfigured) return null
        val response = http.get("/${ref.type.path}/${ref.id}/watch/providers")
        if (response.code !in 200..299) return null
        val results = (Json.parse(response.body) as? Map<*, *>)?.get("results") as? Map<*, *>
        val market = results?.get(country) as? Map<*, *>
        val providers = linkedMapOf<Int, WatchProvider>()
        val offers = listOf("flatrate" to t("Subscription"), "free" to t("Free"), "ads" to t("With ads"), "rent" to t("Rent"), "buy" to t("Buy"))
        for ((key, label) in offers) {
            for (item in (market?.get(key) as? List<*>).orEmpty()) {
                val fields = item as? Map<*, *> ?: continue
                val id = (fields["provider_id"] as? Double)?.toInt() ?: continue
                val name = fields["provider_name"] as? String ?: continue
                providers[id] = WatchProvider(id, name, TmdbImages.url("w92", fields["logo_path"] as? String), providers[id]?.offers.orEmpty() + label)
            }
        }
        return Availability(country, providers.values.toList())
    }
}

internal data class Sections(val movies: TmdbResult<TmdbPage>, val series: TmdbResult<TmdbPage>) {
    val firstTitle: TmdbTitle? get() = titles(movies).firstOrNull() ?: titles(series).firstOrNull()
}

internal fun titles(result: TmdbResult<TmdbPage>?): List<TmdbTitle> = (result as? TmdbResult.Ok)?.value?.items.orEmpty()

internal fun TmdbError.message(): String = when (this) {
    TmdbError.NOT_CONFIGURED -> t("TMDB is not configured (TMDB_READ_TOKEN is missing in local.properties).")
    TmdbError.UNAUTHORIZED -> t("TMDB rejected the access token.")
    TmdbError.RATE_LIMITED -> t("Too many requests to TMDB. Try again shortly.")
    TmdbError.NETWORK -> t("Could not connect to TMDB. Check the network.")
    TmdbError.NOT_FOUND -> t("TMDB could not find this content.")
    TmdbError.SERVER, TmdbError.BAD_RESPONSE -> t("Could not load content from TMDB.")
}

internal data class WatchProvider(val id: Int, val name: String, val logo: String?, val offers: List<String>)
internal data class Availability(val country: String, val providers: List<WatchProvider>)

internal const val AnimeGenre = -1

/** A details answer as a list entry (for Min liste and Likte, which store only keys). */
internal fun TmdbDetails.asTitle() = TmdbTitle(ref, title, overview, posterPath, backdropPath, date, voteAverage, voteCount, emptyList())
