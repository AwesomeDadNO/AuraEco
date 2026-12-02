package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Storefront
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.ArtistEvent
import com.aura.amp.data.ArtistLinks
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.ArtistSection
import com.aura.amp.data.Detail
import com.aura.amp.data.DetailNavigator
import com.aura.amp.data.FollowManager
import com.aura.amp.data.MusicVideo
import com.aura.amp.data.Release
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.ArtistPage
import com.aura.amp.repository.ArtistRepository
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import java.text.SimpleDateFormat
import java.util.Locale

/** Discography filters on the artist page and its "Show all" page. */
internal val DISCOGRAPHY_FILTERS = listOf("Popular", "Albums", "Singles & EPs", "Compilations")

internal fun filterReleases(all: List<Release>, filter: String): List<Release> = when (filter) {
    "Albums" -> all.filter { it.type.equals("album", true) }
    "Singles & EPs" -> all.filter { it.type.equals("single", true) || it.type.equals("ep", true) }
    "Compilations" -> all.filter { it.type.equals("compile", true) }
    "Popular" -> all.sortedByDescending { it.fans }
    else -> all
}

/**
 * Artist page — one scrollable list: hero, play/follow, popular songs, discography, music videos, concerts,
 * fans-also-like and the official website (where the merch store lives). "Show all" opens a sub-page.
 */
@Composable
fun ArtistDetailScreen(
    artistName: String,
    artistCoverUrl: String = "",
    artistId: String = "",
    onClose: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    var isFollowing by remember(artistName, artistId) { mutableStateOf(FollowManager.isFollowing(artistName, artistId)) }
    var page by remember(artistName, artistId) { mutableStateOf(ArtistRepository.cachedPage(artistName, artistId)) }
    var videos by remember(artistName) { mutableStateOf(ArtistRepository.cachedVideos(artistName).orEmpty()) }
    var events by remember(artistName) { mutableStateOf(ArtistRepository.cachedEvents(artistName).orEmpty()) }
    var links by remember(artistName) { mutableStateOf(ArtistRepository.cachedLinks(artistName)) }
    var discFilter by remember(artistName, artistId) { mutableStateOf("Popular") }

    LaunchedEffect(artistName, artistId) { page = ArtistRepository.page(artistName, artistId) }
    LaunchedEffect(artistName) { videos = ArtistRepository.videos(context, artistName) }
    LaunchedEffect(artistName) { events = ArtistRepository.events(context, artistName) }
    LaunchedEffect(artistName) { links = ArtistRepository.links(context, artistName) }

    val name = page?.info?.name ?: artistName
    val picture = page?.info?.picture?.ifBlank { null } ?: artistCoverUrl
    val top = page?.top.orEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize().auraBackground(),
        contentPadding = PaddingValues(bottom = 190.dp)
    ) {
        // Hero
        item {
            Box(Modifier.fillMaxWidth().height(320.dp)) {
                if (picture.isNotBlank()) {
                    AsyncImage(model = picture, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else Box(Modifier.fillMaxSize().background(AuraSurfaceVariant))
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color(0x66000000), Color.Transparent, Color(0xF0111113)))
                    )
                )
                RoundIconButton(onClick = onClose, modifier = Modifier.padding(16.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back"), tint = AuraTextPrimary, modifier = Modifier.size(20.dp))
                }
                Column(Modifier.align(Alignment.BottomStart).padding(horizontal = 20.dp, vertical = 16.dp)) {
                    Text(name, style = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.ExtraBold, color = AuraTextPrimary),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    page?.info?.let { info ->
                        val bits = listOfNotNull(
                            info.fans.takeIf { it > 0 }?.let { "${compactNumber(it)} fans" },
                            info.albumCount.takeIf { it > 0 }?.let { "$it releases" }
                        )
                        if (bits.isNotEmpty()) Text(bits.joinToString(" • "), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                    }
                }
            }
        }

        // Follow / shuffle / play
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { isFollowing = FollowManager.toggleFollow(context, name, picture, artistId) },
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, if (isFollowing) AuraOrangeAccent else AuraBorderGlass)
                ) {
                    Icon(if (isFollowing) Icons.Default.Check else Icons.Default.PersonAdd, contentDescription = null,
                        tint = AuraTextPrimary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (isFollowing) "Following" else "Follow", color = AuraTextPrimary, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = {
                    if (top.isNotEmpty()) {
                        if (!AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
                        AudioPlayerManager.playQueue(top, top.indices.random(), context)
                        onTrackSelect(top[0])
                    }
                }) { Icon(Icons.Default.Shuffle, contentDescription = tr("Shuffle"), tint = AuraTextPrimary) }
                Spacer(Modifier.width(6.dp))
                Box(
                    Modifier.size(56.dp).clip(CircleShape).background(AuraOrangeAccent).clickable(enabled = top.isNotEmpty()) {
                        if (AudioPlayerManager.shuffle.value) AudioPlayerManager.toggleShuffle()
                        AudioPlayerManager.playQueue(top, 0, context)
                        onTrackSelect(top[0])
                    },
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Default.PlayArrow, contentDescription = tr("Play"), tint = AuraOnAccent, modifier = Modifier.size(30.dp)) }
            }
        }

        if (page == null) {
            item {
                Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = AuraOrangeAccent)
                }
            }
        }

        // Popular
        if (top.isNotEmpty()) {
            sectionHeader(tr("Popular"), if (top.size > 5) tr("Show more") else null) {
                DetailNavigator.push(Detail.ArtistMore(name, picture, ArtistSection.POPULAR, id = artistId))
            }
            itemsIndexed(top.take(5), key = { i, t -> "top_${t.id}_$i" }) { index, track ->
                Box(Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) {
                    ChartTrackRow(index = index + 1, track = track, onClick = {
                        AudioPlayerManager.playQueue(top, index, context)
                        onTrackSelect(track)
                    })
                }
            }
        }

        // Discography
        val releases = page?.releases.orEmpty()
        if (releases.isNotEmpty()) {
            sectionHeader(tr("Discography"), "Show all") {
                DetailNavigator.push(Detail.ArtistMore(name, picture, ArtistSection.DISCOGRAPHY, discFilter, artistId))
            }
            item {
                FilterChipsRow(
                    filters = DISCOGRAPHY_FILTERS.filter { f -> f == "Popular" || filterReleases(releases, f).isNotEmpty() },
                    selected = discFilter, onSelect = { discFilter = it },
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(filterReleases(releases, discFilter).take(12), key = { it.id }) { r ->
                        ReleaseCard(r, Modifier.width(150.dp)) { DetailNavigator.openAlbum(r.asAlbumTrack()) }
                    }
                }
            }
        }

        // Music videos (YouTube)
        if (videos.isNotEmpty()) {
            sectionHeader(tr("Music videos"), if (videos.size > 6) tr("Show all") else null) {
                DetailNavigator.push(Detail.ArtistMore(name, picture, ArtistSection.VIDEOS, id = artistId))
            }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(videos.take(6), key = { it.videoId }) { v ->
                        VideoCard(v, Modifier.width(240.dp)) { openUrl(context, v.url) }
                    }
                }
            }
        }

        // Concerts (Ticketmaster)
        if (events.isNotEmpty()) {
            sectionHeader(tr("On tour"), if (events.size > 3) tr("Show all") else null) {
                DetailNavigator.push(Detail.ArtistMore(name, picture, ArtistSection.EVENTS, id = artistId))
            }
            items(events.take(3), key = { "${it.date}_${it.venue}_${it.url}" }) { e ->
                EventRow(e, Modifier.padding(horizontal = 20.dp, vertical = 4.dp)) { openUrl(context, e.url) }
            }
        }

        // Fans also like
        val related = page?.related.orEmpty()
        if (related.isNotEmpty()) {
            sectionHeader(tr("Fans also like"), null) {}
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(related, key = { it.id }) { a ->
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.width(100.dp).clickable { ArtistNavigator.open(a.name, a.picture, a.id) }
                        ) {
                            AsyncImage(model = a.picture, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.size(96.dp).clip(CircleShape).background(AuraCard))
                            Spacer(Modifier.height(6.dp))
                            Text(a.name, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }

        // Official website & merch
        links?.homepage?.let { url ->
            item { Spacer(Modifier.height(12.dp)) }
            item { OfficialSiteCard(name, url, Modifier.padding(horizontal = 20.dp)) { openUrl(context, url) } }
        }
    }
}

/** "Show all" pages under an artist: all popular songs, the full discography, all videos, all concerts. */
@Composable
fun ArtistMoreScreen(detail: Detail.ArtistMore, onClose: () -> Unit, onTrackSelect: (Track) -> Unit) {
    val context = LocalContext.current
    var page by remember(detail.name, detail.id) { mutableStateOf<ArtistPage?>(ArtistRepository.cachedPage(detail.name, detail.id)) }
    var videos by remember(detail.name) { mutableStateOf(ArtistRepository.cachedVideos(detail.name).orEmpty()) }
    var events by remember(detail.name) { mutableStateOf(ArtistRepository.cachedEvents(detail.name).orEmpty()) }
    var filter by remember(detail) { mutableStateOf(detail.filter.ifBlank { "Popular" }) }
    LaunchedEffect(detail) {
        when (detail.section) {
            ArtistSection.VIDEOS -> videos = ArtistRepository.videos(context, detail.name)
            ArtistSection.EVENTS -> events = ArtistRepository.events(context, detail.name)
            else -> page = ArtistRepository.page(detail.name, detail.id)
        }
    }
    val title = when (detail.section) {
        ArtistSection.POPULAR -> "Popular"
        ArtistSection.DISCOGRAPHY -> "Discography"
        ArtistSection.VIDEOS -> tr("Music videos")
        ArtistSection.EVENTS -> tr("On tour")
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().auraBackground(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column {
                DetailTopBar(title = title, onClose = onClose)
                Text(detail.name, style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary),
                    modifier = Modifier.padding(start = 58.dp))
            }
        }
        when (detail.section) {
            ArtistSection.POPULAR -> {
                val top = page?.top.orEmpty()
                itemsIndexed(top, key = { i, t -> "p_${t.id}_$i" }) { index, track ->
                    ChartTrackRow(index = index + 1, track = track, onClick = {
                        AudioPlayerManager.playQueue(top, index, context)
                        onTrackSelect(track)
                    })
                }
            }
            ArtistSection.DISCOGRAPHY -> {
                val all = page?.releases.orEmpty()
                item {
                    FilterChipsRow(
                        filters = DISCOGRAPHY_FILTERS.filter { f -> f == "Popular" || filterReleases(all, f).isNotEmpty() },
                        selected = filter, onSelect = { filter = it }
                    )
                }
                // Two-column grid built from rows (keeps the whole page one scrollable list).
                items(filterReleases(all, filter).chunked(2), key = { row -> row.joinToString { it.id } }) { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        row.forEach { r -> ReleaseCard(r, Modifier.weight(1f)) { DetailNavigator.openAlbum(r.asAlbumTrack()) } }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            ArtistSection.VIDEOS -> items(videos, key = { it.videoId }) { v ->
                VideoCard(v, Modifier.fillMaxWidth()) { openUrl(context, v.url) }
            }
            ArtistSection.EVENTS -> items(events, key = { "${it.date}_${it.venue}_${it.url}" }) { e ->
                EventRow(e) { openUrl(context, e.url) }
            }
        }
        val empty = when (detail.section) {
            ArtistSection.VIDEOS -> videos.isEmpty()
            ArtistSection.EVENTS -> events.isEmpty()
            ArtistSection.POPULAR -> page != null && page!!.top.isEmpty()
            ArtistSection.DISCOGRAPHY -> page != null && page!!.releases.isEmpty()
        }
        if (empty) item { Text(tr("Nothing here yet."), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary)) }
    }
}

// ----- Building blocks ----------------------------------------------------------------------------------------

private fun LazyListScope.sectionHeader(title: String, action: String?, onAction: () -> Unit) {
    item {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            if (action != null) {
                Text(action, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent),
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onAction() }.padding(6.dp))
            }
        }
    }
}

@Composable
private fun RoundIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        modifier.size(42.dp).clip(CircleShape).background(Color(0x99000000)).border(1.dp, AuraBorderGlass, CircleShape).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
internal fun FilterChipsRow(filters: List<String>, selected: String, onSelect: (String) -> Unit, modifier: Modifier = Modifier) {
    LazyRow(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(filters) { f ->
            val on = f == selected
            Text(
                f,
                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = if (on) Color.White else AuraTextSecondary),
                modifier = Modifier
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (on) AuraOrangeAccent else AuraCard)
                    .border(1.dp, if (on) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(18.dp))
                    .clickable { onSelect(f) }
                    .padding(horizontal = 14.dp, vertical = 7.dp)
            )
        }
    }
}

@Composable
internal fun ReleaseCard(r: Release, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable { onClick() }) {
        AsyncImage(
            model = r.cover, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(AuraCard)
        )
        Spacer(Modifier.height(6.dp))
        Text(r.title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOf(r.year, r.typeLabel).filter { it.isNotBlank() }.joinToString(" • "),
            style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 1)
    }
}

@Composable
internal fun VideoCard(v: MusicVideo, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.clip(RoundedCornerShape(14.dp)).clickable { onClick() }) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(14.dp)).background(AuraCard)) {
            AsyncImage(model = v.thumbnail, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.Center).size(46.dp).clip(CircleShape).background(Color(0xCC000000)),
                contentAlignment = Alignment.Center
            ) { Icon(Icons.Default.PlayArrow, contentDescription = tr("Play video"), tint = AuraTextPrimary, modifier = Modifier.size(28.dp)) }
        }
        Spacer(Modifier.height(6.dp))
        Text(v.title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOf(v.channel, v.published.take(4)).filter { it.isNotBlank() }.joinToString(" • "),
            style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 1)
    }
}

@Composable
internal fun EventRow(e: ArtistEvent, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val (month, day, weekday) = remember(e.date) { dateParts(e.date) }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp)).clickable { onClick() }.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(
            Modifier.width(52.dp).clip(RoundedCornerShape(12.dp)).background(AuraSurfaceVariant).padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(month, style = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
            Text(day, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, color = AuraTextPrimary))
        }
        Column(Modifier.weight(1f)) {
            Text(listOf(e.city, e.country).filter { it.isNotBlank() }.joinToString(", ").ifBlank { e.name },
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOf(e.venue, listOf(weekday, e.time).filter { it.isNotBlank() }.joinToString(" ")).filter { it.isNotBlank() }.joinToString(" • "),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.Event, contentDescription = tr("Tickets"), tint = AuraOrangeAccent)
    }
}

@Composable
private fun OfficialSiteCard(artist: String, url: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val host = remember(url) { runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull() ?: url }
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(AuraCard)
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(18.dp)).clickable { onClick() }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(AuraOrangeAccent), contentAlignment = Alignment.Center) {
            Icon(Icons.Default.Storefront, contentDescription = null, tint = AuraOnAccent)
        }
        Column(Modifier.weight(1f)) {
            Text(tr("Merch & official website"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text("$artist • $host", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(Icons.Default.Language, contentDescription = null, tint = AuraTextSecondary)
    }
}

internal fun openUrl(context: Context, url: String) {
    if (url.isBlank()) return
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {}
}

private fun compactNumber(n: Long): String = when {
    n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1_000_000.0).replace(".0M", "M")
    n >= 1_000 -> String.format(Locale.US, "%.1fK", n / 1_000.0).replace(".0K", "K")
    else -> n.toString()
}

/** "2026-11-16" → ("NOV", "16", "Mon"). */
private fun dateParts(date: String): Triple<String, String, String> = try {
    val d = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)!!
    Triple(
        SimpleDateFormat("MMM", Locale.US).format(d).uppercase(),
        SimpleDateFormat("d", Locale.US).format(d),
        SimpleDateFormat("EEE", Locale.US).format(d)
    )
} catch (_: Exception) { Triple("", date.takeLast(2), "") }
