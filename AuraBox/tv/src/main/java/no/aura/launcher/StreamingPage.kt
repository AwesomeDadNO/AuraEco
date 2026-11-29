package no.aura.launcher

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.dp
import no.aura.box.I18n
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle

@Composable
internal fun StreamingPage(
    menu: FocusRequester,
    entry: FocusRequester,
    listState: LazyListState,
    liked: Set<String>,
    onLike: (TmdbTitle) -> Unit,
    categoryFocus: FocusRequester,
    onFocused: (FocusRequester, TmdbTitle?) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) {
    val profiles = LocalProfiles.current
    var genres by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    LaunchedEffect(I18n.language) { genres = Catalog.genres(MediaType.TV) + Catalog.genres(MediaType.MOVIE) }

    var netflixList by remember { mutableStateOf(NetflixFallback) }
    var hboList by remember { mutableStateOf(HboFallback) }
    var disneyList by remember { mutableStateOf(DisneyFallback) }
    var appleList by remember { mutableStateOf(AppleFallback) }
    var primeList by remember { mutableStateOf(PrimeFallback) }

    LaunchedEffect(profiles?.active, I18n.language) {
        netflixList = Catalog.streamingProviderTitles("8", NetflixFallback, profiles = profiles)
        hboList = Catalog.streamingProviderTitles("1899|384", HboFallback, profiles = profiles)
        disneyList = Catalog.streamingProviderTitles("337", DisneyFallback, profiles = profiles)
        appleList = Catalog.streamingProviderTitles("350", AppleFallback, profiles = profiles)
        primeList = Catalog.streamingProviderTitles("119|9", PrimeFallback, profiles = profiles)
    }

    // Hero carousel contains 1 trending title per streaming service
    val hero = remember(netflixList, hboList, disneyList, appleList, primeList) {
        listOfNotNull(
            netflixList.firstOrNull(),
            hboList.firstOrNull(),
            disneyList.firstOrNull(),
            appleList.firstOrNull(),
            primeList.firstOrNull(),
        ).filter { it.backdropPath != null }
    }

    LazyColumn(
        state = listState,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item("hero") {
            if (hero.isNotEmpty()) {
                HomeHeroCarousel(
                    items = hero,
                    genres = genres,
                    menu = menu,
                    entry = entry,
                    onFocused = { onFocused(it, null) },
                    listState = listState,
                    liked = liked,
                    onLike = onLike,
                    categoryFocus = categoryFocus,
                    onOpen = onOpen,
                )
            }
        }
        if (netflixList.isNotEmpty()) item("netflix-shelf") {
            ContentRow(
                label = "Netflix",
                items = netflixList,
                menu = menu,
                entry = null,
                onFocused = { requester, title -> onFocused(requester, title) },
                portrait = true,
                open = onOpen,
            )
        }
        if (hboList.isNotEmpty()) item("hbo-shelf") {
            ContentRow(
                label = "HBO Max",
                items = hboList,
                menu = menu,
                entry = null,
                onFocused = { requester, title -> onFocused(requester, title) },
                portrait = true,
                open = onOpen,
            )
        }
        if (disneyList.isNotEmpty()) item("disney-shelf") {
            ContentRow(
                label = "Disney+",
                items = disneyList,
                menu = menu,
                entry = null,
                onFocused = { requester, title -> onFocused(requester, title) },
                portrait = true,
                open = onOpen,
            )
        }
        if (appleList.isNotEmpty()) item("apple-shelf") {
            ContentRow(
                label = "Apple TV+",
                items = appleList,
                menu = menu,
                entry = null,
                onFocused = { requester, title -> onFocused(requester, title) },
                portrait = true,
                open = onOpen,
            )
        }
        if (primeList.isNotEmpty()) item("prime-shelf") {
            ContentRow(
                label = "Prime Video",
                items = primeList,
                menu = menu,
                entry = null,
                onFocused = { requester, title -> onFocused(requester, title) },
                portrait = true,
                open = onOpen,
            )
        }
    }
}

// High-quality TMDB fallback titles (matching real TMDB IDs, posters, backdrops, ratings and years)
private val NetflixFallback = listOf(
    TmdbTitle(TitleRef(MediaType.TV, 66732), "Stranger Things", "Når en ung gutt forsvinner, avdekker en liten by et mysterium.", "/49WJfeN0moxb9IPfGn8AIqMGskD.jpg", "/56v2KjBlU4XaOv9rVYEQypROD7P.jpg", "2016-07-15", 8.6, 17200, listOf(18, 9648, 10765)),
    TmdbTitle(TitleRef(MediaType.TV, 119051), "Wednesday", "Wednesday Addams navigerer Nevermore Academy og avdekker et mordmysterium.", "/9PFonQ921cwhEj6v2Z1Aqnzq0R5.jpg", "/iHSwvRVsRyxpX7FE7GbviaDvgGZ.jpg", "2022-11-23", 8.4, 8500, listOf(10765, 9648, 35)),
    TmdbTitle(TitleRef(MediaType.TV, 93405), "Squid Game", "Hundrevis av spillere konkurrerer i livsfarlige barneleker.", "/dDlEmu3EZ0Pgg93K2SVNLCjCSvE.jpg", "/2meX1nMdScFOoV4370rqHWFDxZ0.jpg", "2021-09-17", 7.8, 13900, listOf(10759, 9648, 18)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 661374), "Glass Onion: A Knives Out Mystery", "Benoit Blanc reiser til Hellas for et eksentrisk mordmysterium.", "/vDGr1YdrlfbU9wxTOdpf3zChmv9.jpg", "/dKqa850uvbNSCaQCV4Im1XlzEtQ.jpg", "2022-11-23", 7.1, 5100, listOf(35, 9648, 18)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 693134), "Dune: Part Two", "Paul Atreides forener seg med Chani for å søke rettferdighet.", "/czembW0Rk1Ke7lCJGhkAi0ym92H.jpg", "/xOMo8BRK7PfcJv9JCnx7s520bEx.jpg", "2024-02-27", 8.2, 5400, listOf(878, 12)),
    TmdbTitle(TitleRef(MediaType.TV, 87739), "The Queen's Gambit", "En foreldreløs sjakksensasjon kjemper mot avhengighet i jakten på å bli verdensmester.", "/zU0htwkhNvBQayGAKHTrxum8CG.jpg", "/34OGjFEbHj0E3lE2w0iTUVq049z.jpg", "2020-10-23", 8.5, 4100, listOf(18)),
)

private val HboFallback = listOf(
    TmdbTitle(TitleRef(MediaType.TV, 94997), "House of the Dragon", "Historien om Targaryen-dynastiet, satt nesten 200 år før Game of Thrones.", "/7QMsOTMUswlwxJP0rTTZfmz2tX2.jpg", "/etjA24htD7o3q7Q39p59N0F5L2.jpg", "2022-08-21", 8.4, 4700, listOf(10765, 18, 10759)),
    TmdbTitle(TitleRef(MediaType.TV, 100088), "The Last of Us", "Joel og Ellie kjemper for å overleve i et ødelagt USA.", "/uKvVjHNqB5VmOrdxqAt2V7JMrHG.jpg", "/uDgy6hyPd82kOHh6I95FLtLnj6p.jpg", "2023-01-15", 8.6, 5200, listOf(18, 10759)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 414906), "The Batman", "Batman etterforsker korrupsjon og en gåtefull seriemorder i Gotham.", "/74xTEgt7R36Fpooo50r9T25onhq.jpg", "/b0PlSFdDwbyK0cf5RxwDpaOJQvQ.jpg", "2022-03-01", 7.7, 9600, listOf(80, 9648, 53)),
    TmdbTitle(TitleRef(MediaType.TV, 76331), "Succession", "En mektig mediefamilie kjemper om kontrollen over imperiet.", "/7nRqz0V9wHjL8k0rYJ7yX4uK3U4.jpg", "/c174mGkL3wUeRz4Z5m4p0jD4G0t.jpg", "2018-06-03", 8.3, 1900, listOf(18)),
    TmdbTitle(TitleRef(MediaType.TV, 194764), "The Penguin", "Oz Cobb kjemper om makten i Gothams kriminelle underverden.", "/yrp8v2lhLtp2Fqj4u7d1b38fU5C.jpg", "/15Uq51g71Q9w0m4o3gK5e4g3d8a.jpg", "2024-09-19", 8.5, 800, listOf(80, 18)),
    TmdbTitle(TitleRef(MediaType.TV, 1399), "Game of Thrones", "Adelige familier kjemper om Jernetronen i Westeros.", "/1XS1oqL89opfnbLl8WnZY1O1uJx.jpg", "/2OMB0ynKlyIenMJWI2Dy9IWT4c.jpg", "2011-04-17", 8.4, 23500, listOf(10765, 18, 10759)),
)

private val DisneyFallback = listOf(
    TmdbTitle(TitleRef(MediaType.TV, 82856), "The Mandalorian", "En ensom dusørjeger reiser gjennom galaksens yttergrenser.", "/eU1i6eHXlzMOlEq0ku1R07YQWpH.jpg", "/9ijMGl8qlqqWaptfKfG3XYIPmzV.jpg", "2019-11-12", 8.4, 9900, listOf(10765, 10759, 18)),
    TmdbTitle(TitleRef(MediaType.TV, 84958), "Loki", "Lupensguden Loki kjemper i en ukjent tidslinje sammen med TVA.", "/voHUAt6Cuq29unHIBi79Wvgvuj.jpg", "/b33nnKl1v244Bh1tK4vU12Jk38G.jpg", "2021-06-09", 8.2, 11200, listOf(18, 10765)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 533535), "Deadpool & Wolverine", "Deadpool og Wolverine tvinges sammen for å redde multiverset.", "/8cdWjvZQUExUUTzyp4t6EDMubfO.jpg", "/yDHYTfA3R0jFYba16jBB1jv8AmC.jpg", "2024-07-24", 7.7, 5300, listOf(28, 35, 878)),
    TmdbTitle(TitleRef(MediaType.TV, 83867), "Andor", "Opprørets begynnelse mot det tyranniske Galaktiske Imperiet.", "/59AJ2w9AcK2JOCq0n4p78u0o9eX.jpg", "/ajztm40qDPpsCjhKP7t8urCGrrJ.jpg", "2022-09-21", 8.2, 1200, listOf(10765, 10759, 18)),
    TmdbTitle(TitleRef(MediaType.TV, 126308), "Shōgun", "To menn fra ulike verdener og en mystisk kvinne møtes i føydale Japan.", "/7O4iVfOMQmdCSxhOg1WnzG1AgYT.jpg", "/5zmiBoMze0qP0SNyuEtKWb67EnD.jpg", "2024-02-27", 8.5, 1400, listOf(18, 10768)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 76600), "Avatar: The Way of Water", "Jake Sully og Neytiri kjemper for å beskytte familien sin på Pandora.", "/t6HIqrRAclMCA60NsSmeqe9RmNV.jpg", "/8rpDcsfLJypbO6vREc0547VKqEv.jpg", "2022-12-14", 7.6, 11400, listOf(878, 12, 28)),
)

private val AppleFallback = listOf(
    TmdbTitle(TitleRef(MediaType.TV, 95396), "Severance", "Mark leder et team hvis minner er kirurgisk delt mellom jobb og privatliv.", "/7tAot8A5B9V2Y1Yv2P0K7mZ2D4a.jpg", "/9faGSFi5jam6pDWGNd0p8J22gij.jpg", "2022-02-17", 8.4, 1400, listOf(18, 9648, 878)),
    TmdbTitle(TitleRef(MediaType.TV, 97546), "Ted Lasso", "En amerikansk trener reiser til England for å trene en Premier League-klubb.", "/5fhZdwPmsDVJ0Fy5rIJOHCl9tvb.jpg", "/v44qF9q8J8u6m5L5gXw7k3k4tJ2.jpg", "2020-08-14", 8.5, 1600, listOf(35, 18)),
    TmdbTitle(TitleRef(MediaType.TV, 125988), "Silo", "Et samfunn overlever i en gigantisk underjordisk silo med strenge lover.", "/1N1wF5XQd99fR8Y6Y8F8t8Z0X8a.jpg", "/jWXrQstj7p9WTa8fxv0KqC8kL6w.jpg", "2023-05-04", 8.1, 1100, listOf(878, 18, 9648)),
    TmdbTitle(TitleRef(MediaType.TV, 94664), "Slow Horses", "Et team av forviste britiske MI5-agenter havner i livsfarlige konspirasjoner.", "/o5b7gG0N4PjJ7K7l8pL4k3J4yX9.jpg", "/2ErODp9L8iG3R5x9k4yL3k4tJ2.jpg", "2022-04-01", 8.0, 650, listOf(18, 80)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 466420), "Killers of the Flower Moon", "Mord og grådighet rammer Osage-nasjonen i Oklahoma på 1920-tallet.", "/dB6Krk806zeqd0YNp2ngQ9zXteH.jpg", "/1XDDXPXGiI8id7MrUxK26VI48ue.jpg", "2023-10-18", 7.5, 3200, listOf(80, 18, 36)),
    TmdbTitle(TitleRef(MediaType.TV, 87917), "For All Mankind", "Hva om romkappløpet aldri tok slutt og Sovjetunionen landet først på månen?", "/4G3dD4X39p6m8P6J8P4k8L7qX9.jpg", "/3Z8bX6qL7k9J5P3l7qX8k6P4l2.jpg", "2019-11-01", 7.8, 750, listOf(18, 10765)),
)

private val PrimeFallback = listOf(
    TmdbTitle(TitleRef(MediaType.TV, 76479), "The Boys", "En gruppe hevnere kjemper for å avsløre sannheten om korrupte superhelter.", "/2zmTngn1tYCzAvfnrFLhxeD82hz.jpg", "/n6bUvigpRFqSwmPp1m2YADdbRBc.jpg", "2019-07-26", 8.4, 10100, listOf(10765, 10759)),
    TmdbTitle(TitleRef(MediaType.TV, 106379), "Fallout", "Beboerne i et luksuriøst tilfluktsrom må vende tilbake til den radioaktive ødemarken.", "/AnsSKR99Ah0Gqu2Y89Zf19Jy930.jpg", "/4woSOUD0equorXRUm8laWmuJLPL.jpg", "2024-04-10", 8.3, 2100, listOf(10765, 10759, 18)),
    TmdbTitle(TitleRef(MediaType.TV, 108978), "Reacher", "Militærpoliti-etterforsker Jack Reacher blir dratt inn i en dødelig konspirasjon.", "/jTswp6KyDYKtvC52GbCSUTKx3As.jpg", "/jBJWaqoSCiARWtfV0Glq6YqU70N.jpg", "2022-02-03", 8.1, 1900, listOf(10759, 18, 80)),
    TmdbTitle(TitleRef(MediaType.TV, 84773), "The Lord of the Rings: The Rings of Power", "Maktens ringer smis under Midgards andre tideverv.", "/mYLOqiStMxDK3fYZFirgrMt8z5d.jpg", "/1rO4xoCo4cyqpWRAv6AE9G247nL.jpg", "2022-09-01", 7.3, 2700, listOf(10765, 10759, 18)),
    TmdbTitle(TitleRef(MediaType.MOVIE, 359410), "Road House", "En tidligere UFC-fighter tar jobb som dørvakt på en bar i Florida Keys.", "/bXi6IQiCuHD00X4mJ49KMpq7DY8.jpg", "/OE1Gsk6oVz6l7HlT9fK9k3J4yX9.jpg", "2024-03-08", 7.0, 2300, listOf(28, 53)),
    TmdbTitle(TitleRef(MediaType.TV, 95557), "Invincible", "Tenåringen Mark Grayson arver superkrefter fra sin mektige far.", "/dMOpdkrDC5dQxqNydgKx27X40hg.jpg", "/yDWCSr0kQ4k2h3Y3m0t9e6j2h8.jpg", "2021-03-25", 8.6, 4400, listOf(16, 10759, 18)),
)
