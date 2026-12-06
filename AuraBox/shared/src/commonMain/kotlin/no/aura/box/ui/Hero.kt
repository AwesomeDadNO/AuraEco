package no.aura.box.ui

import no.aura.box.t
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import no.aura.box.AnimeGenre
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import no.aura.box.Library
import androidx.compose.runtime.staticCompositionLocalOf
import no.aura.box.Catalog
import no.aura.box.LocalPlatform
import no.aura.box.PlatformBackHandler
import no.aura.box.titles
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbDetails
import no.aura.os.v2.tmdb.TmdbTitle
import kotlin.math.abs
import kotlin.math.roundToInt

// ---- Shared rules (same as the TV app's PageHero.kt) --------------------------

/** How long each Home hero stays before the next one. */
internal const val HomeHeroRotateMs = 20_000L

/** The four Home heroes: film, serie, film, serie. Titles without a backdrop are skipped. */
internal fun homeHeroItems(movies: List<TmdbTitle>, series: List<TmdbTitle>, count: Int = 4): List<TmdbTitle> {
    val m = movies.filter { it.ref.type == MediaType.MOVIE && it.backdropPath != null }.distinctBy { it.ref.key }
    val s = series.filter { it.ref.type == MediaType.TV && it.backdropPath != null }.distinctBy { it.ref.key }
    val out = mutableListOf<TmdbTitle>()
    var mi = 0
    var si = 0
    while (out.size < count && (mi < m.size || si < s.size)) {
        val wantMovie = out.size % 2 == 0
        out += when {
            wantMovie && mi < m.size -> m[mi++]
            !wantMovie && si < s.size -> s[si++]
            mi < m.size -> m[mi++]
            else -> s[si++]
        }
    }
    return out
}

/** The hero after stepping [step] places, wrapping around. */
internal fun nextHeroIndex(current: Int, count: Int, step: Int = 1): Int =
    if (count <= 0) 0 else ((current + step) % count + count) % count

/** t("Most watched") on Home: films and series taking turns, without the titles already in the hero. */
internal fun mostViewed(movies: List<TmdbTitle>, series: List<TmdbTitle>, skip: Collection<TmdbTitle>, limit: Int = 20): List<TmdbTitle> {
    val skipKeys = skip.mapTo(HashSet()) { it.ref.key }
    val m = movies.filter { it.ref.key !in skipKeys }
    val s = series.filter { it.ref.key !in skipKeys }
    return (0 until maxOf(m.size, s.size)).flatMap { listOfNotNull(m.getOrNull(it), s.getOrNull(it)) }
        .distinctBy { it.ref.key }.take(limit)
}

internal fun oneDecimal(value: Double): String {
    val r = (value * 10).roundToInt()
    return "${r / 10}.${abs(r % 10)}"
}

/** "Film • Komedie • Drama • 2026" under the hero title. */
internal fun heroMeta(title: TmdbTitle, genres: Map<Int, String>): String =
    listOfNotNull(
        if (title.ref.type == MediaType.MOVIE) t("Movie") else t("Series"),
        title.genreIds.mapNotNull { genres[it] }.take(2).joinToString(" • ").ifBlank { null },
        title.year,
        title.voteAverage?.takeIf { it > 0 }?.let { "★ " + oneDecimal(it) },
    ).joinToString(" • ")

internal data class WheelGenre(val id: Int, val name: String)

private val movieGenreOrder = listOf(28, 35, 18, 53, 27, 878, 10749, 16, 99, 80, 10751, 14, 12, 9648, 36, 10402, 10752, 37)
private val tvGenreOrder = listOf(10759, 35, 18, 80, 10765, 99, 16, 9648, 10751, 10764, 10762, 10768, 37)

/** The genre wheel under a hero: the best known genres first, then the rest A–Å, then Anime. */
internal val LocalAnimeEnabled = androidx.compose.runtime.staticCompositionLocalOf { true }

internal fun genreWheel(genres: Map<Int, String>, type: MediaType, animeEnabled: Boolean = true): List<WheelGenre> {
    if (genres.isEmpty()) return emptyList()
    val order = if (type == MediaType.MOVIE) movieGenreOrder else tvGenreOrder
    val known = order.mapNotNull { id -> genres[id]?.let { WheelGenre(id, it) } }
    val rest = genres.filterKeys { it !in order }.map { (id, name) -> WheelGenre(id, name) }.sortedBy { it.name }
    return known + rest + listOfNotNull(WheelGenre(AnimeGenre, "Anime").takeIf { animeEnabled })
}

/** TMDB uses other genre ids for series; the Hot & New wheel (film genres) maps them here. */
internal fun tvGenreFor(movieGenre: Int): Int = when (movieGenre) {
    28, 12 -> 10759
    878, 14 -> 10765
    10752 -> 10768
    else -> movieGenre
}

/** How a genre's name is set on its black card: a typeface that fits the genre. */
internal data class GenreLettering(
    val typeface: String,
    val bold: Boolean = true,
    val italic: Boolean = false,
    val upper: Boolean = true,
    val spacing: Float = 1f,
    val size: Float = 19f,
)

internal fun genreLettering(id: Int): GenreLettering = when (id) {
    28, 10759 -> GenreLettering("sans-serif-condensed", italic = true, spacing = 2f, size = 22f)
    12 -> GenreLettering("sans-serif-condensed", italic = true, spacing = 1f)
    35 -> GenreLettering("casual", upper = false, size = 22f)
    18 -> GenreLettering("serif", bold = false, italic = true, upper = false, spacing = 0f, size = 23f)
    53 -> GenreLettering("sans-serif-condensed", bold = false, spacing = 6f, size = 17f)
    27 -> GenreLettering("serif", spacing = 3f, size = 21f)
    878, 10765 -> GenreLettering("monospace", italic = true, spacing = 1f)
    10749 -> GenreLettering("cursive", upper = false, spacing = 0f, size = 25f)
    16, 10762 -> GenreLettering("casual", spacing = 1f, size = 20f)
    99 -> GenreLettering("sans-serif-light", bold = false, spacing = 4f, size = 16f)
    80 -> GenreLettering("serif-monospace", spacing = 1f)
    10751 -> GenreLettering("casual", upper = false, size = 21f)
    14 -> GenreLettering("serif", italic = true, upper = false, spacing = 0f, size = 23f)
    9648 -> GenreLettering("sans-serif-smallcaps", spacing = 3f, upper = false, size = 21f)
    36 -> GenreLettering("serif", bold = false, spacing = 5f, size = 17f)
    10402 -> GenreLettering("cursive", upper = false, spacing = 0f, size = 25f)
    10752, 10768 -> GenreLettering("sans-serif-condensed", spacing = 3f, size = 21f)
    37 -> GenreLettering("serif", spacing = 4f, size = 20f)
    10764 -> GenreLettering("sans-serif", italic = true, spacing = 1f)
    AnimeGenre -> GenreLettering("sans-serif-black", italic = true, spacing = 2f, size = 21f)
    else -> GenreLettering("sans-serif-medium", spacing = 1f)
}

// ---- Components ----------------------------------------------------------------

/** The one big, framed hero at the top of a page. Tap the picture or t("More info") to open the title. */
@Composable
internal fun PageHero(
    title: TmdbTitle?,
    label: String,
    genres: Map<Int, String>,
    onOpen: (TmdbTitle) -> Unit,
    position: Pair<Int, Int>? = null,
    onStep: ((Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val metrics = LocalMetrics.current
    val step by rememberUpdatedState(onStep)
    val swipe = if (onStep != null) Modifier.pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(onDragStart = { total = 0f }, onDragEnd = {
            if (abs(total) > 80f) step?.invoke(if (total < 0) 1 else -1)
        }) { _, delta -> total += delta }
    } else Modifier
    Box(modifier.fillMaxWidth().height(metrics.heroHeight).clip(PanelShape).background(SurfaceColor).then(swipe)) {
        Crossfade(title, animationSpec = tween(450), label = "Page hero") { shown ->
            if (shown != null) Box(Modifier.fillMaxSize().clickable(onClickLabel = t("More info about %s", shown.title)) { onOpen(shown) }) {
                // The picture fills the right part of the card; the text sits on the card colour to the left.
                AsyncImage(TmdbImages.url(TmdbImages.HERO, shown.backdropPath ?: shown.posterPath), shown.title,
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().fillMaxWidth(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(
                    0f to Night.copy(alpha = .9f), .38f to Night.copy(alpha = .5f), .78f to Color.Transparent)))
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(.45f to Color.Transparent, 1f to Night.copy(alpha = .86f))))
                Column(Modifier.align(Alignment.TopStart).padding(start = 28.dp, top = 26.dp, end = 28.dp).widthIn(max = 560.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, fontSize = 20.sp, fontWeight = FontWeight.Medium)
                    Text(heroMeta(shown, genres), color = Muted, fontSize = 13.sp)
                }
                Column(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, end = 28.dp, bottom = 88.dp).widthIn(max = 560.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(shown.title, fontSize = if (metrics.compact) 30.sp else 46.sp, lineHeight = if (metrics.compact) 33.sp else 50.sp,
                        fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (shown.overview.isNotBlank() && !metrics.compact) Text(shown.overview, color = Color(0xFFC9CED0),
                        fontSize = 13.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (title == null) Text("Henter …", Modifier.align(Alignment.Center), color = Color.LightGray)
        Box(Modifier.align(Alignment.TopEnd).padding(20.dp).size(44.dp).clip(CircleShape).background(Color.White)
            .clickable(onClickLabel = t("More info")) { title?.let(onOpen) }, contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.MoreHoriz, t("More info"), tint = Night)
        }
        Row(Modifier.align(Alignment.BottomStart).padding(start = 28.dp, bottom = 24.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill(t("Watch now"), Icons.Outlined.PlayArrow, primary = true) { title?.let(onOpen) }
            Pill(t("More info")) { title?.let(onOpen) }
        }
        if (position != null && position.second > 1) Row(Modifier.align(Alignment.BottomEnd).padding(end = 18.dp, bottom = 30.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            repeat(position.second) { i ->
                val active = i == position.first
                Box(Modifier.size(24.dp).clip(CircleShape).clickable(onClickLabel = t("Show hero %s", i + 1)) {
                    onStep?.invoke(i - position.first)
                }, contentAlignment = Alignment.Center) {
                    Box(Modifier.size(width = if (active) 18.dp else 7.dp, height = 7.dp)
                        .background(if (active) Color.White else Color(0x66FFFFFF), CircleShape))
                }
            }
        }
    }
}

@Composable
internal fun Modifier.heroNavigation(count: Int, step: (Int) -> Unit): Modifier {
    val move by rememberUpdatedState(step)
    if (count < 2) return this
    return onPreviewKeyEvent { event ->
        when {
            event.type != KeyEventType.KeyDown -> false
            event.key == Key.DirectionLeft -> { move(-1); true }
            event.key == Key.DirectionRight -> { move(1); true }
            else -> false
        }
    }.focusable()
        .pointerInput(Unit) {
            var drag = 0f
            detectHorizontalDragGestures(onDragStart = { drag = 0f }, onDragEnd = {
                if (abs(drag) >= 54.dp.toPx()) move(if (drag < 0f) 1 else -1)
            }) { change, amount ->
                drag += amount
                change.consume()
            }
        }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                var lastScroll = Long.MIN_VALUE
                while (true) {
                    val event = awaitPointerEvent()
                    if (event.type != PointerEventType.Scroll) continue
                    val change = event.changes.firstOrNull() ?: continue
                    val delta = change.scrollDelta
                    if (abs(delta.x) <= abs(delta.y)) continue
                    if (lastScroll == Long.MIN_VALUE || change.uptimeMillis - lastScroll >= 280L) {
                        move(if (delta.x > 0f) 1 else -1)
                    }
                    lastScroll = change.uptimeMillis
                    change.consume()
                }
            }
        }
}

/** Home's hero: four titles (film, serie, film, serie) that change every 20 seconds. Swipe or tap the dots to step. */
internal val LocalHeroLibrary = staticCompositionLocalOf<Library?> { null }

@Composable
internal fun HomeHeroCarousel(
    items: List<TmdbTitle>, genres: Map<Int, String>, liked: Set<String>, onLike: (TmdbTitle) -> Unit, onOpen: (TmdbTitle) -> Unit,
    showReleaseDate: Boolean = false, allowTrailer: Boolean = true, compact: Boolean = false,
    animateHeight: Boolean = false, emptyLabel: String? = null,
) {
    var index by remember(items) { mutableIntStateOf(0) }
    val library = LocalHeroLibrary.current
    val platform = LocalPlatform.current
    var trailerPlaying by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(items, index, trailerPlaying) {
        if (items.size > 1 && trailerPlaying == null) {
            delay(HomeHeroRotateMs)
            index = nextHeroIndex(index, items.size)
        }
    }
    val current = items.getOrNull(index)
    if (current == null && emptyLabel == null) return
    val shape = RoundedCornerShape(22.dp)
    val text = Color(0xFFF9F8FF)
    BoxWithConstraints(Modifier.fillMaxWidth().heroNavigation(items.size) { step ->
        index = nextHeroIndex(index, items.size, step)
    }) {
        val peek = if (items.size > 1) maxWidth * .17f else 0.dp
        val fullHeight = ((maxWidth - peek) * .515f).coerceIn(160.dp, 520.dp)
        val targetHeight = if (compact) (fullHeight * .62f).coerceAtLeast(160.dp) else fullHeight
        val height = if (animateHeight) {
            animateDpAsState(targetHeight, tween(durationMillis = 320), label = "Home hero height").value
        } else targetHeight
        if (current == null) {
            Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
                Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(height).clip(shape).background(SurfaceColor),
                    contentAlignment = Alignment.CenterStart) {
                    Text(emptyLabel.orEmpty(), Modifier.padding(24.dp), color = text, fontSize = 22.sp)
                }
            }
            return@BoxWithConstraints
        }
        val detail = produceState<TmdbDetails?>(null, current.ref) {
            value = null
            value = (Catalog.details(current.ref) as? TmdbResult.Ok)?.value
        }.value
        val trailer = detail?.takeIf { allowTrailer && it.ref == current.ref }?.trailerKey
        val upcoming = (detail?.date ?: current.date)?.let { it > no.aura.box.today() } == true
        fun openOrTrailer(title: TmdbTitle) {
            if (upcoming && trailer != null && platform.supportsEmbeddedTrailers) trailerPlaying = trailer else onOpen(title)
        }
        Box(Modifier.fillMaxWidth().height(height + 20.dp)) {
            for (offset in minOf(2, items.lastIndex) downTo 1) {
                val behind = items[nextHeroIndex(index, items.size, offset)]
                val inset = if (offset == 1 && items.size > 2) peek * .48f else 0.dp
                Box(Modifier.align(Alignment.BottomEnd).padding(end = inset, bottom = 22.dp)
                    .width(peek + 84.dp).height(height * (if (offset == 1) .85f else .75f))
                    .clip(shape).background(SurfaceColor).clickable { index = nextHeroIndex(index, items.size, offset) }) {
                    AsyncImage(TmdbImages.url(TmdbImages.HERO, behind.backdropPath ?: behind.posterPath), behind.title,
                        Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (offset == 1) .24f else .52f)))
                }
            }
            Box(Modifier.align(Alignment.BottomStart).padding(end = peek).fillMaxWidth().height(height)
                .clip(shape).background(SurfaceColor)) {
                Crossfade(current, animationSpec = tween(380), label = "Featured artwork") { title ->
                    AsyncImage(TmdbImages.url(TmdbImages.HERO, title.backdropPath ?: title.posterPath),
                        title.title, Modifier.fillMaxSize().clickable { openOrTrailer(title) }, contentScale = ContentScale.Crop)
                }
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .13f), .55f to Color.Transparent, 1f to Color.Black.copy(alpha = .72f))))
                val chips = listOfNotNull(
                    detail?.takeIf { it.ref == current.ref }?.runtimeMinutes?.takeIf { it > 0 }?.let {
                        if (it >= 60) "${it / 60} h ${it % 60} min" else "$it min"
                    },
                    current.genreIds.firstNotNullOfOrNull { genres[it] },
                    if (current.ref.type == MediaType.TV) t("Series") else t("Movie"),
                    if (showReleaseDate) current.date else current.year,
                    detail?.takeIf { it.ref == current.ref }?.certification?.takeIf { it.isNotBlank() },
                )
                Row(Modifier.align(Alignment.TopStart).padding(18.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    chips.forEach { chip ->
                        Text(chip, Modifier.clip(CircleShape).background(Color.Black.copy(alpha = .27f))
                            .padding(horizontal = 12.dp, vertical = 5.dp), color = text, fontSize = 12.sp, maxLines = 1)
                    }
                }
                Row(Modifier.align(Alignment.BottomStart).padding(start = 18.dp, end = 72.dp, bottom = 18.dp)
                    .clip(RoundedCornerShape(24.dp)).clickable {
                        openOrTrailer(current)
                    }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color.White.copy(alpha = .22f)),
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.PlayArrow, null, tint = text)
                    }
                    Column {
                        Text(current.title, color = text, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (upcoming && trailer != null && platform.supportsEmbeddedTrailers) t("Watch trailer") else t("More info"), color = text, fontSize = 13.sp)
                    }
                }
                val loved = current.ref.key in liked
                Row(Modifier.align(Alignment.BottomEnd).padding(18.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    if (library != null && platform.device != no.aura.box.Device.TV) {
                        val saved = current.ref.key in library.saved
                        Box(Modifier.size(37.dp).clip(CircleShape)
                            .border(1.dp, text.copy(alpha = .75f), CircleShape).background(Color.Black.copy(alpha = .22f))
                            .clickable(onClickLabel = t(if (saved) "In My List" else "My List")) {
                                library.toggleSaved(current.ref.key)
                                if (!saved) platform.extensions?.watchlistAdded(current.ref)
                            }, contentAlignment = Alignment.Center) {
                            Icon(if (saved) Icons.Outlined.Check else Icons.Outlined.Add, null, Modifier.size(18.dp), tint = text)
                        }
                    }
                    Box(Modifier.size(37.dp).clip(CircleShape)
                        .border(1.dp, text.copy(alpha = .75f), CircleShape).background(Color.Black.copy(alpha = .22f))
                        .clickable(onClickLabel = if (loved) t("Liked") else t("Like")) { onLike(current) }, contentAlignment = Alignment.Center) {
                        Icon(if (loved) Icons.Outlined.Favorite else Icons.Outlined.FavoriteBorder, null,
                            Modifier.size(18.dp), tint = text)
                    }
                }
            }
            if (items.size > 1) Row(Modifier.align(Alignment.TopEnd),
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                items.indices.forEach { dot ->
                    Box(Modifier.size(12.dp).clip(CircleShape)
                        .clickable(onClickLabel = t("Show hero %s", dot + 1)) { index = dot }, contentAlignment = Alignment.Center) {
                        Box(Modifier.size(if (dot == index) 7.dp else 5.dp)
                            .background(text.copy(alpha = if (dot == index) 1f else .28f), CircleShape))
                    }
                }
            }
        }
    }
    trailerPlaying?.let { id -> platform.EmbeddedTrailer(id) { trailerPlaying = null } }

}

/** The row of black 16:9 genre cards under a hero. */
@Composable
internal fun GenreWheel(genres: List<WheelGenre>, title: String = t("Genres"), selectedGenre: Int? = null, onOpen: (WheelGenre) -> Unit) {
    if (genres.isEmpty()) return
    val platform = LocalPlatform.current
    val width = LocalMetrics.current.genreWidth
    val fonts = remember(genres) {
        genres.associate { it.id to genreLettering(it.id).let { l -> l to platform.genreFont(l.typeface, l.bold, l.italic) } }
    }
    Shelf(title) {
        itemsIndexed(genres, key = { _, g -> g.id }) { _, genre ->
            val (source, lit) = rememberHighlight()
            val selected = selectedGenre == genre.id
            val shape = RoundedCornerShape(20.dp)
            val (lettering, family) = fonts.getValue(genre.id)
            Box(Modifier.width(width).aspectRatio(16f / 9f).clip(shape)
                .background(if (selected) Color(0xFF142B27) else Color.Black)
                .border(if (selected || lit) 2.dp else 1.dp, when {
                    selected -> Mint
                    lit -> Color.White
                    else -> Color(0x1FFFFFFF)
                }, shape)
                .hoverable(source)
                .clickable(interactionSource = source, indication = androidx.compose.foundation.LocalIndication.current,
                    onClickLabel = t("Open %s", genre.name)) { onOpen(genre) },
                contentAlignment = Alignment.Center) {
                Text(if (lettering.upper) genre.name.uppercase() else genre.name, fontFamily = family,
                    fontWeight = if (lettering.bold || selected) FontWeight.Bold else FontWeight.Normal,
                    fontStyle = if (lettering.italic) FontStyle.Italic else FontStyle.Normal,
                    fontSize = lettering.size.sp, letterSpacing = lettering.spacing.sp, maxLines = 2,
                    lineHeight = (lettering.size + 3).sp, textAlign = TextAlign.Center,
                    color = if (selected) Mint else Color.White,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }
    }
}

/** One genre opened from the wheel: its titles as poster rows. */
internal suspend fun loadGenreRows(genreId: Int, types: List<MediaType>): List<Pair<String, List<TmdbTitle>>> = coroutineScope {
    types.map { type ->
        val id = if (type == MediaType.TV && types.size > 1) tvGenreFor(genreId) else genreId
        type to async {
            titles(Catalog.browse(type, id, latest = false)) to titles(Catalog.browse(type, id, latest = true))
        }
    }.flatMap { (type, items) ->
        val (popular, latest) = items.await()
        if (type == MediaType.MOVIE) listOf(t("Popular movies") to popular, t("New movies") to latest)
        else listOf(t("Popular series") to popular, t("New series") to latest)
    }
}

@Composable
internal fun GenreBrowse(genre: WheelGenre, types: List<MediaType>, onBack: () -> Unit, onOpen: (TmdbTitle) -> Unit) {
    var rows by remember(genre, types) { mutableStateOf<List<Pair<String, List<TmdbTitle>>>?>(null) }
    LaunchedEffect(genre, types) { rows = loadGenreRows(genre.id, types) }
    PlatformBackHandler(true, onBack)
    val animeHero = rows.orEmpty().flatMap { it.second }.distinctBy { it.ref }.filter { it.backdropPath != null }.take(4)
    LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp), contentPadding = PaddingValues(bottom = 28.dp)) {
        item("header") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Pill(t("Back"), Icons.AutoMirrored.Outlined.ArrowBack, onClick = onBack)
                Text(genre.name, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
            }
        }
        if (genre.id == AnimeGenre && animeHero.isNotEmpty()) item("anime-hero") {
            val library = LocalHeroLibrary.current
            HomeHeroCarousel(animeHero, emptyMap(), library?.liked.orEmpty(), { library?.toggleLiked(it.ref.key) }, onOpen)
        }
        val loaded = rows
        if (loaded == null) item("loading") { Text(t("Loading %s …", genre.name), color = Color.LightGray) }
        else if (loaded.all { it.second.isEmpty() }) item("empty") { Text(t("No titles found."), color = Color.LightGray) }
        else loaded.filter { it.second.isNotEmpty() }.forEach { (name, items) ->
            item(name) { ContentRow(name, items, portrait = true, open = onOpen) }
        }
    }
}
