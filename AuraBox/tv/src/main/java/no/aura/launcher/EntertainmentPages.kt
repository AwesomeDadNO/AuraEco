package no.aura.launcher

import androidx.compose.foundation.background
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import coil.compose.AsyncImage
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.SportsSoccer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.box.HomeMusicPlaylist
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbTitle

internal data class HomeShelfColumns(val continueWeight: Float, val sportsWeight: Float)
internal fun homeShelfColumns(hasSports: Boolean) =
    if (hasSports) HomeShelfColumns(.72f, .28f) else HomeShelfColumns(1f, 0f)

internal data class SportsHomeCard(
    val homeCode: String,
    val awayCode: String,
    val score: String,
    val status: String,
    val providers: List<String>,
)

internal fun sportsHomeCard(match: FootballMatch, installedProviders: List<String>) = SportsHomeCard(
    match.homeCode, match.awayCode, match.score, match.status, installedProviders.distinct().take(4),
)

@Composable
internal fun HomeAmpPlaylists(
    playlists: List<HomeMusicPlaylist>,
    menu: FocusRequester,
    onFocused: (FocusRequester) -> Unit,
    open: (HomeMusicPlaylist) -> Unit,
) {
    if (playlists.isEmpty()) return
    val covers = listOf(R.drawable.hero_nattlys, R.drawable.cover_polarlys, R.drawable.cover_skumring, R.drawable.cover_fjellvind)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("AuraAmp-spillelister", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            itemsIndexed(playlists.take(10), key = { _, list -> list.id }) { index, list ->
                val target = remember { FocusRequester() }
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(10.dp)
                Box(Modifier.width(142.dp).aspectRatio(1f).clip(shape)
                    .focusRequester(target).focusProperties { if (index == 0) left = menu }
                    .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(target) }
                    .clickable(onClickLabel = "Åpne ${list.title}") { open(list) }
                    .border(if (focused) 3.dp else 1.dp, if (focused) Orange else Color(0x35FFFFFF), shape),
                    contentAlignment = Alignment.BottomStart) {
                    if (list.cover != null) {
                        AsyncImage(list.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        Image(painterResource(covers[(list.id.hashCode() and Int.MAX_VALUE) % covers.size]), null,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    }
                    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Night))))
                    Text(list.title, Modifier.padding(11.dp), color = Orange, fontWeight = FontWeight.Bold,
                        maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun SportsWidget(
    modifier: Modifier = Modifier,
    entry: FocusRequester = remember { FocusRequester() },
    menu: FocusRequester? = null,
    onFocused: (FocusRequester) -> Unit = {},
    open: () -> Unit,
) {
    val football = LocalFootball.current
    val configured = football?.configured == true
    val live = football?.let { settings -> selectFavouriteMatch(settings.matches.orEmpty(),
        settings.favoriteTeams.mapTo(mutableSetOf()) { it.id }, settings.favoriteLeagues.mapTo(mutableSetOf()) { it.id }) }
    if (!shouldShowSportsWidget(configured, live != null)) return
    val context = LocalContext.current
    var stations by remember(live?.id, football?.sourceRevision) { mutableStateOf<List<FootballStation>>(emptyList()) }
    LaunchedEffect(live?.id, football?.region, football?.international, football?.sourceRevision) {
        stations = if (live != null && live.id > 0) {
            football.stations(live.id, football.region, football.international).orEmpty()
                .filter { broadcasterApp(context, it.name) != null }
        } else emptyList()
    }
    val card = live?.let { sportsHomeCard(it, stations.map(FootballStation::name)) }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Live og sport", fontSize = 21.sp, fontWeight = FontWeight.Bold)
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(SurfaceColor)
            .border(1.dp, if (focused) Orange else Color(0x33FFFFFF), shape)
            .focusRequester(entry).focusProperties { if (menu != null) left = menu }
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(entry) }
            .clickable(onClickLabel = "Åpne sport", onClick = open)) {
            Image(painterResource(R.drawable.hero_football), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Night.copy(alpha = .16f), Night.copy(alpha = .94f)))))
            Column(Modifier.fillMaxSize().padding(11.dp), verticalArrangement = Arrangement.SpaceBetween) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(live?.league.orEmpty(), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    Text(card?.status.orEmpty(), color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    if (live?.homeLogo != null) AsyncImage(live.homeLogo, null, Modifier.size(28.dp))
                    Text(card?.homeCode.orEmpty(), fontWeight = FontWeight.Bold)
                    Text(card?.score ?: "–", fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                    Text(card?.awayCode.orEmpty(), fontWeight = FontWeight.Bold)
                    if (live?.awayLogo != null) AsyncImage(live.awayLogo, null, Modifier.size(28.dp))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    stations.take(4).forEach { station ->
                        val intent = broadcasterApp(context, station.name)
                        val icon = intent?.component?.packageName?.let { runCatching { context.packageManager.getApplicationIcon(it) }.getOrNull() }
                        if (icon != null) AsyncImage(icon, station.name, Modifier.size(22.dp).clickable {
                            runCatching { context.startActivity(intent) }
                        })
                    }
                }
            }
        }
    }
}

internal fun shouldShowSportsWidget(configured: Boolean, hasMatch: Boolean) = configured && hasMatch

