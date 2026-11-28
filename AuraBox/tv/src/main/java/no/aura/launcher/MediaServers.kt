package no.aura.launcher

import android.content.Context
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.os.v2.mediaserver.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbTitle
import java.util.UUID
import android.util.LruCache

internal data class ServerMatch(val account: ServerAccount, val entry: MediaEntry)
internal const val ServerProfile = "owner"
internal val LocalMediaServers = staticCompositionLocalOf<MediaServers?> { null }

internal enum class VideoServerState { UNKNOWN, AVAILABLE, UNAVAILABLE }

internal fun hasConnectedVideoServer(accountCount: Int, reachable: Boolean, libraryTypes: List<LibraryType>): Boolean =
    accountCount > 0 && reachable && libraryTypes.any { it == LibraryType.MOVIES || it == LibraryType.SHOWS }

internal fun stableVideoServerState(previous: VideoServerState, loading: Boolean, resolved: Boolean): VideoServerState = when {
    loading -> previous
    resolved -> VideoServerState.AVAILABLE
    else -> VideoServerState.UNAVAILABLE
}

internal class MediaServers(context: Context) {
    private val host = context.applicationContext
    private val identity = host.getSharedPreferences("aura_server_device", 0).let { settings ->
        ClientIdentity(settings.getString("device", null) ?: UUID.randomUUID().toString().also {
            settings.edit().putString("device", it).apply()
        }, "0.1")
    }
    val service = MediaServerService(KeystoreMediaAccountStore(host), UrlConnectionMediaHttp(), identity)
    var accounts by mutableStateOf<List<ServerAccount>>(emptyList())
        private set
    var ready by mutableStateOf(false)
        private set
    var videoServerState by mutableStateOf(VideoServerState.UNKNOWN)
        private set
    val hasConnectedVideoServer: Boolean get() = videoServerState == VideoServerState.AVAILABLE
    private var videoLibraries: Map<ServerAccount, List<MediaLibrary>> = emptyMap()
    private val searchSlots = Semaphore(3)
    private val cache = LruCache<String, Pair<Long, List<ServerMatch>>>(120)

    suspend fun refreshImportedAccounts() { service.invalidateAccounts(ServerProfile); refresh() }

    suspend fun refresh() {
        accounts = service.accounts(ServerProfile)
        cache.evictAll()
        ready = true
        refreshVideoState()
    }

    private suspend fun refreshVideoState() {
        val resolved = linkedMapOf<ServerAccount, List<MediaLibrary>>()
        var reachable = false
        for (account in accounts) {
            when (val result = service.libraryPlayback.libraries(ServerProfile, account)) {
                is MediaResult.Ok -> {
                    reachable = true
                    val video = result.value.filter { it.type == LibraryType.MOVIES || it.type == LibraryType.SHOWS }
                    if (video.isNotEmpty()) resolved[account] = video
                }
                is MediaResult.Failure -> Unit
            }
        }
        videoLibraries = resolved
        videoServerState = stableVideoServerState(
            previous = videoServerState,
            loading = false,
            resolved = hasConnectedVideoServer(accounts.size, reachable, resolved.values.flatten().map { it.type }),
        )
    }

    suspend fun recentServerVideos(limit: Int = 15): List<TmdbTitle> {
        if (!hasConnectedVideoServer || limit <= 0) return emptyList()
        val entries = buildList {
            for ((account, libraries) in videoLibraries) {
                for (library in libraries) {
                    val page = service.libraryPlayback.items(ServerProfile, account, library, limit = limit)
                    if (page is MediaResult.Ok) addAll(page.value.items)
                    if (size >= limit * 2) break
                }
            }
        }
        val selected = entries
            .filter { it.type == EntryType.MOVIE || it.type == EntryType.SERIES }
            .distinctBy { "${it.type}:${it.tmdbId ?: it.title.lowercase()}" }
        return buildList {
            for (entry in selected) {
                val id = entry.tmdbId ?: continue
                val type = if (entry.type == EntryType.MOVIE) MediaType.MOVIE else MediaType.TV
                val ref = no.aura.os.v2.tmdb.TitleRef(type, id)
                val details = (Catalog.details(ref) as? no.aura.os.v2.tmdb.TmdbResult.Ok)?.value ?: continue
                add(TmdbTitle(ref, details.title, details.overview, details.posterPath, details.backdropPath,
                    details.date, details.voteAverage, details.voteCount, emptyList()))
                if (size >= limit) break
            }
        }
    }

    suspend fun add(account: ServerAccount): Boolean =
        service.add(ServerProfile, account).also { if (it) refresh() }

    suspend fun remove(account: ServerAccount): Boolean =
        service.remove(ServerProfile, account).also { if (it) refresh() }

    suspend fun signIn(kind: ServerKind, address: ServerAddress, lan: Boolean, user: String, password: String): MediaResult<ServerAccount> {
        val client = if (kind == ServerKind.EMBY) service.emby else service.jellyfin
        val info = when (val result = client.publicInfo(address)) {
            is MediaResult.Failure -> return result
            is MediaResult.Ok -> result.value
        }
        return client.signIn(address, lan, info, user, password)
    }

    suspend fun matches(title: TmdbTitle): List<ServerMatch> {
        // Only a server with a video library can have the title; without one every
        // poster would search every server (music-only Plex included) for nothing.
        if (accounts.isEmpty() || !hasConnectedVideoServer) return emptyList()
        val key = title.ref.key
        // Cached answers skip the queue: only real server searches wait for a slot.
        cache.get(key)?.takeIf { System.currentTimeMillis() - it.first < 300_000 }?.let { return it.second }
        return searchSlots.withPermit {
            val now = System.currentTimeMillis()
            cache.get(key)?.takeIf { now - it.first < 300_000 }?.let { return@withPermit it.second }
            val expected = if (title.ref.type == MediaType.MOVIE) EntryType.MOVIE else EntryType.SERIES
            val hits = service.search(ServerProfile, title.title).filter { (_, entry) -> entry.type == expected }
                .groupBy { it.first.key }.values.mapNotNull { group ->
                    val exact = group.firstOrNull { (_, entry) -> entry.tmdbId == title.ref.id }
                    val unique = group.filter { (_, entry) ->
                        entry.tmdbId == null && entry.title.equals(title.title, ignoreCase = true) &&
                            entry.year != null && entry.year.toString() == title.year
                    }.distinctBy { it.second.id }.singleOrNull()
                    (exact ?: unique)?.let { ServerMatch(it.first, it.second) }
                }.sortedBy { when (it.account.kind) { ServerKind.PLEX -> 0; ServerKind.JELLYFIN -> 1; ServerKind.EMBY -> 2 } }
            cache.put(key, now to hits)
            hits
        }
    }

    suspend fun open(matches: List<ServerMatch>, season: Int?, episode: Int?): Pair<ServerMatch, ServerPlayback>? {
        for (match in matches) {
            val account = match.account
            val entry = if (match.entry.type == EntryType.SERIES) {
                val sn = season ?: continue
                val en = episode ?: continue
                findEpisode(match, sn, en) ?: continue
            } else match.entry
            val result = service.libraryPlayback.playback(ServerProfile, account, entry)
            if (result is MediaResult.Ok) return match to result.value
        }
        return null
    }

    suspend fun playableMatch(match: ServerMatch, season: Int?, episode: Int?): Boolean =
        match.entry.type != EntryType.SERIES || (season != null && episode != null && findEpisode(match, season, episode) != null)

    private suspend fun findEpisode(match: ServerMatch, season: Int, number: Int): MediaEntry? {
        var start = 0
        while (start < 480) {
            val result = service.libraryPlayback.episodes(ServerProfile, match.account, match.entry, start, season)
            val page = (result as? MediaResult.Ok)?.value ?: return null
            page.items.firstOrNull { it.seasonNumber == season && it.episodeNumber == number }?.let { return it }
            if (page.items.size < 60) return null
            start += page.items.size
        }
        return null
    }
}

@Composable
internal fun rememberServerMatches(title: TmdbTitle): List<ServerMatch> {
    val servers = LocalMediaServers.current
    val accounts = servers?.accounts.orEmpty()
    val video = servers?.hasConnectedVideoServer == true
    var matches by remember(title.ref, accounts, video) { mutableStateOf<List<ServerMatch>>(emptyList()) }
    LaunchedEffect(title.ref, accounts, video) {
        if (servers != null && accounts.isNotEmpty() && video) {
            kotlinx.coroutines.delay(250)
            matches = servers.matches(title)
        }
    }
    return matches
}
