package no.aura.launcher

import no.aura.box.I18n
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.os.v2.tmdb.*
import java.time.LocalDate

internal object Catalog {
    private val config = TmdbConfig(BuildConfig.TMDB_READ_TOKEN)
    private val http = UrlConnectionTmdbHttp(config)
    private val repositories = mutableMapOf<String, TmdbRepository>()
    private val repo: TmdbRepository
        get() {
            if (!config.isConfigured) return NotConfiguredTmdbRepository
            val language = I18n.language.tmdb
            return synchronized(repositories) {
                repositories.getOrPut(language) { CachingTmdbRepository(http, config, language = language) }
            }
        }

    private val certificationRequests = Semaphore(4)

    suspend fun allowedForProfile(items: List<TmdbTitle>, profiles: Profiles?): List<TmdbTitle> {
        if (profiles?.isChild != true) return items
        return coroutineScope {
            items.distinctBy { it.ref }.map { item ->
                async {
                    val detail = certificationRequests.withPermit { (details(item.ref) as? TmdbResult.Ok)?.value }
                    item.takeIf { profiles.canWatchTitle(detail, item.genreIds) }
                }
            }.mapNotNull { it.await() }
        }
    }

    private suspend fun verifiedPage(result: TmdbResult<TmdbPage>, profiles: Profiles?): TmdbResult<TmdbPage> =
        if (result is TmdbResult.Ok && profiles?.isChild == true)
            TmdbResult.Ok(result.value.copy(items = allowedForProfile(result.value.items, profiles)))
        else result

    suspend fun load(profiles: Profiles? = null) = coroutineScope {
        val movies = async { if (profiles?.isChild == true) browse(MediaType.MOVIE, profiles.catalogGenre, false, profiles)
            else repo.feed(Feed.TRENDING_MOVIE) }
        val series = async { if (profiles?.isChild == true) browse(MediaType.TV, profiles.catalogGenre, false, profiles)
            else repo.feed(Feed.TRENDING_TV) }
        Sections(movies.await(), series.await())
    }

    suspend fun genreTrending(
        profiles: Profiles,
        matches: (TmdbTitle) -> Boolean,
    ): Pair<List<TmdbTitle>, List<TmdbTitle>> = coroutineScope {
        val movies = async { genreTrendingFeed(Feed.TRENDING_MOVIE, profiles, matches) }
        val series = async { genreTrendingFeed(Feed.TRENDING_TV, profiles, matches) }
        movies.await() to series.await()
    }

    private suspend fun genreTrendingFeed(
        feed: Feed,
        profiles: Profiles,
        matches: (TmdbTitle) -> Boolean,
    ): List<TmdbTitle> = coroutineScope {
        val pages = (1..4).map { page -> async { titles(repo.feed(feed, page)) } }
        val candidates = pages.flatMap { it.await() }.filter(matches).distinctBy { it.ref }.take(20)
        allowedForProfile(candidates, profiles)
    }

    suspend fun upcoming(profiles: Profiles? = null): Sections = coroutineScope {
        val now = LocalDate.now()
        val from = now.plusDays(1).toString()
        val through = now.plusDays(90).toString()
        val movies = async { verifiedPage(repo.upcoming(MediaType.MOVIE, from, through), profiles) }
        val series = async { verifiedPage(repo.upcoming(MediaType.TV, from, through), profiles) }
        Sections(movies.await(), series.await())
    }

    suspend fun search(query: String, profiles: Profiles? = null) = coroutineScope {
        val movies = async { verifiedPage(repo.search(MediaType.MOVIE, query), profiles) }
        val series = async { verifiedPage(repo.search(MediaType.TV, query), profiles) }
        Sections(movies.await(), series.await())
    }

    suspend fun details(ref: TitleRef) = repo.details(ref)
    suspend fun episodes(ref: TitleRef, season: Int) = repo.season(ref, season)
    suspend fun genres(type: MediaType) = repo.genreList(type)

    suspend fun browse(type: MediaType, genre: Int?, latest: Boolean, profiles: Profiles? = null): TmdbResult<TmdbPage> =
        verifiedPage(browseUnfiltered(type, genre, latest, familyDiscovery = profiles?.catalogGenre == genre && genre == 10751), profiles)

    private suspend fun browseUnfiltered(type: MediaType, genre: Int?, latest: Boolean, familyDiscovery: Boolean): TmdbResult<TmdbPage> {
        if (familyDiscovery) return coroutineScope {
            val kind = if (latest) CategoryFeed.NEW else CategoryFeed.POPULAR
            val day = LocalDate.now().toString()
            val genres = if (type == MediaType.TV) listOf(10762, 10751, 16) else listOf(10751, 16)
            val results = genres.map { id -> async { repo.categoryFeed(type, id, kind, today = day) } }.map { it.await() }
            val pages = results.mapNotNull { (it as? TmdbResult.Ok)?.value }
            val first = pages.firstOrNull() ?: return@coroutineScope results.first()
            TmdbResult.Ok(first.copy(items = pages.flatMap { it.items.take(12) }.distinctBy { it.ref }))
        }
        if (genre == AnimeGenre) return repo.anime(type, latest, LocalDate.now().toString())
        if (genre != null) return repo.categoryFeed(
            type, genre, if (latest) CategoryFeed.NEW else CategoryFeed.POPULAR,
            today = LocalDate.now().toString(),
        )
        return if (latest) {
            if (type == MediaType.MOVIE) repo.feed(Feed.NOW_PLAYING) else repo.latestTv(today = LocalDate.now().toString())
        } else repo.feed(if (type == MediaType.MOVIE) Feed.POPULAR_MOVIE else Feed.POPULAR_TV)
    }

    suspend fun popularEditorialPage(profiles: Profiles? = null): EditorialPage = coroutineScope {
        val popularMovies = async { titles(browse(MediaType.MOVIE, profiles?.catalogGenre, false, profiles)) }
        val popularTv = async { titles(browse(MediaType.TV, profiles?.catalogGenre, false, profiles)) }
        val latestMovies = async { titles(browse(MediaType.MOVIE, profiles?.catalogGenre, true, profiles)) }
        val latestTv = async { titles(browse(MediaType.TV, profiles?.catalogGenre, true, profiles)) }
        popularEditorialPage(popularMovies.await(), popularTv.await(), latestMovies.await(), latestTv.await())
    }

    suspend fun mediaEditorialPage(
        type: MediaType,
        continueItems: List<TmdbTitle> = emptyList(),
        serverItems: List<TmdbTitle> = emptyList(),
        profiles: Profiles? = null,
    ): EditorialPage = coroutineScope {
        val recommended = async { titles(browse(type, null, false, profiles)) }
        val latest = async { titles(browse(type, null, true, profiles)) }
        val genreDefinitions = if (type == MediaType.MOVIE) {
            listOf("Komedie" to 35, "Dokumentarer" to 99, "Western" to 37, "Gangster" to 80)
        } else {
            listOf("Komedie" to 35, "Dokumentarer" to 99, "Krim" to 80, "Drama" to 18)
        }
        val genreRows = genreDefinitions.map { (name, id) -> name to async { titles(browse(type, id, false, profiles)) } }
        val primary = recommended.await()
        mediaEditorialPage(
            type = type,
            recommended = primary,
            forYou = primary.drop(1),
            continueItems = allowedForProfile(continueItems, profiles),
            todaysPicks = latest.await(),
            serverItems = allowedForProfile(serverItems, profiles),
            genreShelves = genreRows.map { (name, deferred) -> name to deferred.await() },
        )
    }

    suspend fun availability(ref: TitleRef, country: String): Availability? {
        if (!config.isConfigured) return null
        val response = http.get("/${ref.type.path}/${ref.id}/watch/providers")
        if (response.code !in 200..299) return null
        val results = (Json.parse(response.body) as? Map<*, *>)?.get("results") as? Map<*, *>
        val market = results?.get(country) as? Map<*, *>
        val providers = linkedMapOf<Int, WatchProvider>()
        val offers = listOf("flatrate" to "Abonnement", "free" to "Gratis", "ads" to "Med reklame",
            "rent" to "Leie", "buy" to "Kjøp")
        for ((key, label) in offers) {
            for (item in (market?.get(key) as? List<*>).orEmpty()) {
                val fields = item as? Map<*, *> ?: continue
                val id = (fields["provider_id"] as? Number)?.toInt() ?: continue
                val name = fields["provider_name"] as? String ?: continue
                providers[id] = WatchProvider(id, name, TmdbImages.url("w92", fields["logo_path"] as? String),
                    providers[id]?.offers.orEmpty() + label)
            }
        }
        return Availability(country, providers.values.toList())
    }
}

internal data class Sections(val movies: TmdbResult<TmdbPage>, val series: TmdbResult<TmdbPage>) {
    val firstTitle: TmdbTitle? get() = titles(movies).firstOrNull() ?: titles(series).firstOrNull()
}

internal fun titles(result: TmdbResult<TmdbPage>?): List<TmdbTitle> =
    (result as? TmdbResult.Ok)?.value?.items.orEmpty()

internal fun TmdbError.message(): String = when (this) {
    TmdbError.NOT_CONFIGURED -> "TMDB er ikke konfigurert."
    TmdbError.UNAUTHORIZED -> "TMDB avviste tilgangsnøkkelen."
    TmdbError.RATE_LIMITED -> "For mange forespørsler til TMDB. Prøv igjen om litt."
    TmdbError.NETWORK -> "Kunne ikke koble til TMDB. Sjekk nettverket."
    TmdbError.NOT_FOUND -> "Fant ikke innholdet hos TMDB."
    TmdbError.SERVER, TmdbError.BAD_RESPONSE -> "Kunne ikke laste innholdet fra TMDB."
}

internal data class WatchProvider(val id: Int, val name: String, val logo: String?, val offers: List<String>)
internal data class Availability(val country: String, val providers: List<WatchProvider>)

internal const val AnimeGenre = -1
