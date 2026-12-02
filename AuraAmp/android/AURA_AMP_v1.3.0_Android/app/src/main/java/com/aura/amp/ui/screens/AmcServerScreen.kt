package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.DetailNavigator
import com.aura.amp.data.DownloadManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.AmcAlbumItem
import com.aura.amp.repository.AmcDownloadJob
import com.aura.amp.repository.AmcLibrarySummary
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.AmcMusicSearchItem
import com.aura.amp.ui.components.ContextMenuNavigator
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

val PlexampOrange = Color(0xFFFF9F43)

@Composable
fun AmcServerScreen(
    onClose: () -> Unit,
    onTrackSelect: (Track) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()

    val serverName = remember { UserPreferences.getAmcServerName(context).ifBlank { "AuraMusic Companion" } }
    val serverUrl = remember { UserPreferences.getAmcServerUrl(context) }

    // 1. Four Main Scalable Top Tabs
    var selectedTab by remember { mutableStateOf("Hjem") } // Hjem, Artister, Album, Låter
    val mainTabs = listOf("Hjem", "Artister", "Album", "Songs")

    // Dynamic Toolbar States
    var sortOption by remember { mutableStateOf("added_desc") } // added_desc, name, artist, year
    var filterSource by remember { mutableStateOf("All") } // Alle, Lokalt, Torbox Cloud, FLAC / Hi-Res, Musikkvideo
    var inViewFilterQuery by remember { mutableStateOf("") }
    var selectedGenre by remember { mutableStateOf("") }

    val sortOptions = listOf(
        "added_desc" to "Recently added",
        "name" to "Alphabetical (A–Z)",
        "artist" to "Artist",
        "year" to "Release year"
    )
    val sourceFilters = listOf("All", "Torbox Cloud", "FLAC / Hi-Res", "Lokalt", "Musikkvideo")

    var summary by remember { mutableStateOf<AmcLibrarySummary?>(null) }
    var tracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var serverAlbums by remember { mutableStateOf<List<AmcAlbumItem>>(emptyList()) }
    var downloads by remember { mutableStateOf<List<AmcDownloadJob>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }

    // Search Engine States
    var searchQuery by remember { mutableStateOf("") }
    var searchLibraryHits by remember { mutableStateOf<List<Track>>(emptyList()) }
    var searchDiscoverHits by remember { mutableStateOf<List<AmcMusicSearchItem>>(emptyList()) }
    var searchErrorMessage by remember { mutableStateOf<String?>(null) }
    var isSearching by remember { mutableStateOf(false) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    val downloadedIds by DownloadManager.downloaded.collectAsState()

    // Load Data
    LaunchedEffect(sortOption, selectedGenre, filterSource) {
        isLoading = true
        summary = AmcManager.fetchLibrarySummary(context).getOrNull()
        tracks = AmcManager.fetchMusic(context, sort = sortOption, genre = selectedGenre)
        serverAlbums = AmcManager.fetchAlbums(context, sort = if (sortOption == "added_desc") "recent" else sortOption)
        downloads = AmcManager.fetchDownloads(context)
        isLoading = false

        // SSE Event Stream
        AmcManager.listenToEvents(
            context = context,
            onHello = { jobs -> downloads = jobs },
            onLibraryUpdated = {
                scope.launch {
                    summary = AmcManager.fetchLibrarySummary(context).getOrNull()
                    tracks = AmcManager.fetchMusic(context, sort = sortOption, genre = selectedGenre)
                    serverAlbums = AmcManager.fetchAlbums(context, sort = if (sortOption == "added_desc") "recent" else sortOption)
                }
            },
            onDownloadUpdated = { job ->
                downloads = (downloads.filter { it.id != job.id } + job).sortedByDescending { it.id }
            }
        )
    }

    fun performSearch(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) {
            searchLibraryHits = emptyList()
            searchDiscoverHits = emptyList()
            searchErrorMessage = null
            isSearching = false
            return
        }

        searchJob = scope.launch {
            delay(400)
            isSearching = true
            searchErrorMessage = null
            try {
                val res = AmcManager.searchMusic(context, query)
                if (res.superseded) return@launch

                searchLibraryHits = res.libraryTracks
                searchDiscoverHits = res.discoverItems
                searchErrorMessage = res.errorMessage
            } finally {
                if (searchJob == coroutineContext[Job]) isSearching = false
            }
        }
    }

    val filteredTracks = remember(tracks, inViewFilterQuery, filterSource) {
        var res = tracks
        if (inViewFilterQuery.isNotBlank()) {
            res = res.filter {
                it.title.contains(inViewFilterQuery, ignoreCase = true) ||
                it.artist.contains(inViewFilterQuery, ignoreCase = true) ||
                it.album.contains(inViewFilterQuery, ignoreCase = true)
            }
        }
        if (filterSource != "All") {
            res = when (filterSource) {
                "Lokalt" -> res.filter { it.id in downloadedIds || it.origin == "local" }
                "Torbox Cloud" -> res.filter { it.origin == "amc" || it.streamUrl.contains("torbox", ignoreCase = true) }
                "FLAC / Hi-Res" -> res
                "Musikkvideo" -> res.filter { it.title.endsWith(".mp4", true) || it.title.endsWith(".mkv", true) }
                else -> res
            }
        }
        res
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(scrollState)
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Header with discreet Status Indicator
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                IconButton(onClick = onClose) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Back"), tint = AuraTextPrimary)
                }
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(serverName, style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0x222ECC71)
                        ) {
                            Text(
                                text = tr("🟢 AMC connected"),
                                color = AuraStatusGreen,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(serverUrl, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                }
            }

            IconButton(onClick = {
                scope.launch {
                    isLoading = true
                    summary = AmcManager.fetchLibrarySummary(context).getOrNull()
                    tracks = AmcManager.fetchMusic(context, sort = sortOption)
                    serverAlbums = AmcManager.fetchAlbums(context, sort = if (sortOption == "added_desc") "recent" else sortOption)
                    downloads = AmcManager.fetchDownloads(context)
                    isLoading = false
                    Toast.makeText(context, tr("AMC updated!"), Toast.LENGTH_SHORT).show()
                }
            }) {
                Icon(Icons.Default.Refresh, contentDescription = tr("Refresh"), tint = PlexampOrange)
            }
        }

        // 1. Splitt "Oversikt" fra "Bibliotek": Fire Hovedfaner (Hjem, Artister, Album, Låter)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            items(mainTabs) { tab ->
                val isSelected = selectedTab == tab
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(if (isSelected) PlexampOrange else AuraPill)
                        .border(1.dp, if (isSelected) PlexampOrange else AuraBorderGlass, RoundedCornerShape(20.dp))
                        .clickable { selectedTab = tab }
                        .padding(horizontal = 18.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = tab,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = (if (isSelected) AuraOnAccent else AuraTextPrimary))
                    )
                }
            }
        }

        // Global Search & Download Input Bar
        TextField(
            value = searchQuery,
            onValueChange = { searchQuery = it; performSearch(it) },
            placeholder = { Text(tr("Search, or ask the server to download new music …"), color = AuraTextSecondary) },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = tr("Search"), tint = AuraTextSecondary) },
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(24.dp)),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = AuraCard,
                unfocusedContainerColor = AuraCard,
                focusedTextColor = Color.White,
                unfocusedTextColor = Color.White,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent
            )
        )

        // Search Engine Overlay
        if (isSearching) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = PlexampOrange)
                Text(tr("Searching AMC and MusicBrainz …"), fontSize = 12.sp, color = AuraTextSecondary)
            }
        } else if (searchQuery.isNotBlank()) {
            searchErrorMessage?.let { err -> Text(err, style = TextStyle(fontSize = 12.sp, color = PlexampOrange)) }
            if (searchLibraryHits.isNotEmpty()) {
                Text(tr("On the server (%s)", searchLibraryHits.size), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    searchLibraryHits.forEach { track ->
                        CompactTrackRow(track = track, onClick = { AudioPlayerManager.playQueue(searchLibraryHits, searchLibraryHits.indexOf(track), context); onTrackSelect(track) })
                    }
                }
            }

            if (searchDiscoverHits.isNotEmpty()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(tr("Available to download to AMC (%s)", searchDiscoverHits.size), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = PlexampOrange))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    searchDiscoverHits.forEach { item ->
                        AmcDownloadRow(
                            item = item,
                            downloadStarted = downloads.any { it.album.equalsIgnoreCase(item.title) || it.title.contains(item.title, true) },
                            onDownloadClick = {
                                if (item.releaseId.isNotBlank()) {
                                    scope.launch {
                                        val res = AmcManager.startDownload(context, item.releaseId)
                                        if (res.isSuccess) {
                                            Toast.makeText(context, tr("Download started: %s", item.title), Toast.LENGTH_SHORT).show()
                                            downloads = AmcManager.fetchDownloads(context)
                                        } else {
                                            Toast.makeText(context, res.exceptionOrNull()?.message ?: tr("Download failed"), Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }

        // Active Torbox / Server Downloads Section
        val activeJobs = downloads.filter { it.state != "cancelled" }
        if (activeJobs.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.Download, contentDescription = null, tint = PlexampOrange, modifier = Modifier.size(18.dp))
                    Text(tr("Downloads running on the server (%s)", activeJobs.size), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                }
                activeJobs.forEach { job ->
                    AmcDownloadJobCard(job = job, onCancel = {
                        scope.launch { AmcManager.cancelDownload(context, job.id); downloads = AmcManager.fetchDownloads(context) }
                    })
                }
            }
        }

        // TAB 1: HJEM (Kuratert: Hero Continue, Torbox Recent, Mixes, Smarte Samlinger & Vibe-kort)
        if (searchQuery.isBlank() && selectedTab == "Hjem") {
            // Hero Section: Continue / Recent Torbox addition
            val heroTrack = tracks.firstOrNull()
            heroTrack?.let { track ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp))
                        .clickable { AudioPlayerManager.playQueue(tracks, 0, context); onTrackSelect(track) },
                    colors = CardDefaults.cardColors(containerColor = AuraCard)
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier.size(72.dp).clip(RoundedCornerShape(14.dp)).background(AuraSurfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            if (track.coverUrl.isNotBlank()) AsyncImage(model = track.coverUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            else Text("🎧", fontSize = 32.sp)
                        }

                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Surface(shape = RoundedCornerShape(99.dp), color = Color(0x33FF9F43)) {
                                Text(tr("⚡ TorBox / AMC stream"), color = PlexampOrange, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                            Text(track.title, style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(track.artist, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }

                        Box(
                            modifier = Modifier.size(44.dp).clip(CircleShape).background(PlexampOrange),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = tr("Play"), tint = AuraTextPrimary, modifier = Modifier.size(26.dp))
                        }
                    }
                }
            }

            // Hurtig-mikser (Sonic / Mood Mixes)
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                QuickMixCard("🌙 Nattmodus", "Rolige toner", AuraSurfaceVariant, Modifier.weight(1f)) {
                    if (tracks.isNotEmpty()) { AudioPlayerManager.playQueue(tracks.shuffled(), 0, context); onTrackSelect(tracks[0]) }
                }
                QuickMixCard("🔥 Mest spilt", "Dine favoritter", Color(0xFF3E2723), Modifier.weight(1f)) {
                    if (tracks.isNotEmpty()) { AudioPlayerManager.playQueue(tracks, 0, context); onTrackSelect(tracks[0]) }
                }
                QuickMixCard("🎲 Tilfeldig", "Bland bibliotek", Color(0xFF1B5E20), Modifier.weight(1f)) {
                    if (tracks.isNotEmpty()) { val r = tracks.indices.random(); AudioPlayerManager.playQueue(tracks, r, context); onTrackSelect(tracks[r]) }
                }
            }

            // Smarte Samlinger: Sjangere & Vibe-kort
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Smart collections & genres"), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val genreCards = listOf("Rock" to Color(0xFFC0392B), "Electronic" to Color(0xFF8E44AD), "Pop" to Color(0xFFE91E63), "Hip-Hop" to Color(0xFFD35400), "Acoustic" to Color(0xFF27AE60), "Jazz" to Color(0xFF2980B9))
                    items(genreCards) { (genre, bgColor) ->
                        Card(
                            modifier = Modifier
                                .width(110.dp)
                                .height(60.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { selectedGenre = genre; selectedTab = "Songs" },
                            colors = CardDefaults.cardColors(containerColor = bgColor)
                        ) {
                            Box(modifier = Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                                Text(genre, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            }
                        }
                    }
                }
            }

            // Smarte Samlinger: Tiår & Epoker
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(tr("Decades & eras"), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    val decadeCards = listOf("2020-tallet", "2010-tallet", "2000-tallet", "90-tallet", "80-tallet")
                    items(decadeCards) { decade ->
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(AuraCard)
                                .border(1.dp, AuraBorderGlass, RoundedCornerShape(16.dp))
                                .clickable { inViewFilterQuery = decade; selectedTab = "Songs" }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(decade, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        }
                    }
                }
            }

            // Nylig lagt til (Torbox / AMC Max 10)
            if (serverAlbums.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Recently added (TorBox)"), style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                        Text(tr("See all →"), fontSize = 12.sp, color = PlexampOrange, fontWeight = FontWeight.Bold, modifier = Modifier.clickable { selectedTab = "Album" })
                    }
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(serverAlbums.take(10)) { album ->
                            AlbumCardItem(album = album)
                        }
                    }
                }
            }
        }

        // TAB 2: ARTISTER (A–Å Rutenett/Liste med runde bilder og diskografi)
        if (searchQuery.isBlank() && selectedTab == "Artister") {
            val artistsList = remember(tracks) { tracks.distinctBy { it.artist }.sortedBy { it.artist } }
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Artists (A–Z) (%s)", artistsList.size), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                }

                // A-Z Quick Jump Index Bar
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    val alphabet = ('A'..'Z').map { it.toString() } + "#"
                    items(alphabet) { letter ->
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(AuraCard)
                                .clickable {
                                    inViewFilterQuery = letter
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(letter, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    artistsList.forEach { item ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).clickable { ArtistNavigator.open(item.artist, item.coverUrl) },
                            colors = CardDefaults.cardColors(containerColor = AuraCard)
                        ) {
                            Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Box(modifier = Modifier.size(48.dp).clip(CircleShape).background(AuraSurfaceVariant), contentAlignment = Alignment.Center) {
                                    if (item.coverUrl.isNotBlank()) AsyncImage(model = item.coverUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                    else Text("🎤", fontSize = 22.sp)
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(item.artist, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                                    Text(tr("Discography • Songs & albums"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                                }
                            }
                        }
                    }
                }
            }
        }

        // TAB 3: ALBUM (Kvadratiske kort med A-Z sortering & Hurtigvelger)
        if (searchQuery.isBlank() && selectedTab == "Album") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Album (%s)", serverAlbums.size), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                }

                // Sortering Toolbar
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sortOptions) { (key, label) ->
                        val isSel = sortOption == key
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(if (isSel) PlexampOrange else AuraPill)
                                .border(1.dp, if (isSel) PlexampOrange else AuraBorderGlass, RoundedCornerShape(20.dp))
                                .clickable { sortOption = key }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                        ) {
                            Text(label, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = (if (isSel) AuraOnAccent else AuraTextPrimary))
                        }
                    }
                }

                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(serverAlbums) { album ->
                        AlbumCardItem(album = album)
                    }
                }
            }
        }

        // TAB 4: LÅTER (Kompakt 56dp tabell/liste med Sortering, Kilde-filter og Direktekontroll)
        if (searchQuery.isBlank() && selectedTab == "Songs") {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Songs in the library (%s)", filteredTracks.size), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                }

                // 2. Dynamisk Verktøylinje: Sorter etter
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(Icons.Default.FilterList, contentDescription = null, tint = PlexampOrange, modifier = Modifier.size(16.dp))
                    Text(tr("Sort by:"), fontSize = 12.sp, color = AuraTextSecondary)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(sortOptions) { (key, label) ->
                            val isSel = sortOption == key
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(if (isSel) PlexampOrange else AuraPill)
                                    .clickable { sortOption = key }
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                            ) {
                                Text(label, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = (if (isSel) AuraOnAccent else AuraTextPrimary))
                            }
                        }
                    }
                }

                // Kilde-filter (Pills: Alle, Lokalt, Torbox Cloud, FLAC, Musikkvideo)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sourceFilters) { source ->
                        val isSel = filterSource == source
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (isSel) Color(0xFF37474F) else AuraPill)
                                .border(1.dp, if (isSel) PlexampOrange else AuraBorderGlass, RoundedCornerShape(16.dp))
                                .clickable { filterSource = source }
                                .padding(horizontal = 12.dp, vertical = 4.dp)
                        ) {
                            Text(source, fontSize = 11.sp, fontWeight = FontWeight.Bold, color = if (isSel) PlexampOrange else Color.White)
                        }
                    }
                }

                // Direkte-søk i visningen
                OutlinedTextField(
                    value = inViewFilterQuery,
                    onValueChange = { inViewFilterQuery = it },
                    placeholder = { Text(tr("Filter this list …"), fontSize = 12.sp, color = AuraTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedContainerColor = AuraCard, unfocusedContainerColor = AuraCard)
                )

                // 4. Kompakt Listevisning for Låter (56dp Rader)
                if (isLoading) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = PlexampOrange)
                        Text(tr("Loading songs …"), fontSize = 12.sp, color = AuraTextSecondary)
                    }
                } else if (filteredTracks.isEmpty()) {
                    Text(tr("No songs match the chosen filter."), style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary))
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        filteredTracks.forEachIndexed { index, track ->
                            CompactTrackRow(
                                track = track,
                                onClick = {
                                    AudioPlayerManager.playQueue(filteredTracks, index, context)
                                    onTrackSelect(track)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 4. Kompakt listevisning for Låter (56dp høyde):
 * 40x40dp thumbnail, Låttittel i hvitt, Artist • Album i dempet grått, varighet + FLAC badge til høyre.
 */
@Composable
fun CompactTrackRow(
    track: Track,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AuraSurfaceVariant),
                    contentAlignment = Alignment.Center
                ) {
                    if (track.coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = track.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("🎵", fontSize = 16.sp)
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${track.artist}${if (track.album.isNotBlank()) " • ${track.album}" else ""}",
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0x33FF9F43)
                ) {
                    Text("FLAC", color = PlexampOrange, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
                }

                if (track.durationSeconds > 0) {
                    val m = track.durationSeconds / 60
                    val s = track.durationSeconds % 60
                    Text(String.format("%d:%02d", m, s), fontSize = 11.sp, color = AuraTextSecondary)
                }

                IconButton(onClick = { ContextMenuNavigator.open(track) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.MoreVert, contentDescription = tr("Menu"), tint = AuraTextPrimary, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@Composable
fun AlbumCardItem(album: AmcAlbumItem) {
    Column(
        modifier = Modifier
            .width(130.dp)
            .clickable {
                DetailNavigator.openAlbum(
                    Track(
                        id = "amc:${album.id}",
                        title = album.title,
                        artist = album.artist,
                        album = album.title,
                        coverUrl = album.coverUrl,
                        origin = "amc",
                        isAlbum = true
                    )
                )
            },
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .size(130.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(AuraCard),
            contentAlignment = Alignment.Center
        ) {
            if (album.coverUrl.isNotBlank()) {
                AsyncImage(
                    model = album.coverUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                Text("💿", fontSize = 42.sp)
            }

            Surface(
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
                shape = RoundedCornerShape(4.dp),
                color = Color(0xCC000000)
            ) {
                Text("FLAC 24-BIT", color = PlexampOrange, fontSize = 8.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp))
            }
        }

        Text(
            text = album.title,
            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "${album.artist}${if (album.year > 0) " • ${album.year}" else ""}",
            style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun QuickMixCard(
    title: String,
    subtitle: String,
    containerBg: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier = modifier
            .height(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable { onClick() },
        colors = CardDefaults.cardColors(containerColor = containerBg)
    ) {
        Column(
            modifier = Modifier.fillMaxSize().padding(10.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Text(title, style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
            Text(subtitle, style = TextStyle(fontSize = 10.sp, color = AuraTextPrimary.copy(alpha = 0.7f)), maxLines = 1)
        }
    }
}

@Composable
fun AmcDownloadJobCard(
    job: AmcDownloadJob,
    onCancel: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = job.title,
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (job.status.isNotBlank()) job.status else "Tilstand: ${job.state}",
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (job.state != "done") {
                    TextButton(onClick = onCancel, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                        Text(tr("Cancel ×"), fontSize = 11.sp, color = Color(0xFFE74C3C))
                    }
                } else {
                    Text(tr("Done ✓"), fontSize = 11.sp, color = AuraStatusGreen, fontWeight = FontWeight.Bold)
                }
            }

            if (job.state != "done") {
                LinearProgressIndicator(
                    progress = { job.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                    color = PlexampOrange,
                    trackColor = AuraPill
                )
            }
        }
    }
}

private fun String.equalsIgnoreCase(other: String): Boolean = this.equals(other, ignoreCase = true)
