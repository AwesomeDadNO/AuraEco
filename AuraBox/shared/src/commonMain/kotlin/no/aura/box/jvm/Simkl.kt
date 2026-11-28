package no.aura.box.jvm

import kotlinx.datetime.todayIn

import kotlinx.coroutines.IO

import no.aura.box.t
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.os.v2.simkl.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject

/** One t("Continue watching") entry (the TV app's ResumeItem without Android intents). */
internal data class ResumeItem(
    val id: String, val title: String, val artwork: String?, val source: String, val updatedAt: Long,
    val ref: TitleRef? = null, val season: Int? = null, val episode: Int? = null,
    val position: Long = 0, val progress: Float = 0f,
) {
    val subtitle get() = listOfNotNull(source, episode?.let { "S$season E$it" }).joinToString(" · ")
}

/** The TV app's SIMKL owner profile id. */
internal const val ServerProfile = "owner"

/** SIMKL (AUTH V2 device flow, read-only), from the TV app: Min liste and Fortsett å se. */
internal class Simkl(env: JvmEnv) {
    val client = SimklV2Client(no.aura.box.AuraKeys.SIMKL_CLIENT_ID)
    private val tokens = env.simklTokens
    private val prefs = env.prefs("aura_simkl_library")
    private val mutex = Mutex()
    private var snapshot = load()
    var connected by mutableStateOf(tokens.has(ServerProfile))
        private set
    var watchlist by mutableStateOf<Set<String>>(emptySet())
        private set
    var progress by mutableStateOf<List<ResumeItem>>(emptyList())
        private set
    var status by mutableStateOf<String?>(null)
        private set
    var syncing by mutableStateOf(false)
        private set

    init { if (connected) publish(snapshot) }

    suspend fun connect(bundle: String): Boolean {
        val saved = mutex.withLock {
            val success = withContext(Dispatchers.IO) { tokens.save(ServerProfile, bundle) }
            if (success) {
                snapshot = SimklSnapshot()
                listOf("activities", "library", "playback").forEach { prefs.putString(it, null) }
                publish(snapshot)
                connected = true
            }
            success
        }
        if (saved) sync()
        return saved
    }

    suspend fun sync() = mutex.withLock {
        if (!connected || !client.configured) return@withLock
        syncing = true
        try {
            val token = withContext(Dispatchers.IO) { tokens.get(ServerProfile) }
            val result = token?.let {
                client.sync(it, snapshot) { updated -> withContext(Dispatchers.IO) { tokens.save(ServerProfile, updated) } }
            }
            if (result == null) {
                status = t("Could not sync SIMKL. Try again.")
            } else {
                snapshot = result
                prefs.putString("activities", result.activities.toString())
                prefs.putString("library", result.library.toString())
                prefs.putString("playback", result.playback.toString())
                publish(result)
                status = t("My List and Continue watching are synced.")
            }
        } finally { syncing = false }
    }

    suspend fun addToWatchlist(ref: TitleRef) {
        val success = mutex.withLock {
            if (!connected || !client.configured) return@withLock false
            val bundle = withContext(Dispatchers.IO) { tokens.get(ServerProfile) } ?: return@withLock false
            val added = client.addToPlanToWatch(bundle, ref) { updated ->
                withContext(Dispatchers.IO) { tokens.save(ServerProfile, updated) }
            }
            if (!added) {
                val scope = runCatching { JSONObject(bundle).optString("scope") }.getOrDefault("")
                status = if ("media:write" !in scope.split(' '))
                    t("Reconnect SIMKL to allow AuraBox to update your watchlist.")
                else t("Could not add this title to SIMKL. Try again.")
            }
            added
        }
        if (success) sync()
    }

    private data class PlaybackUpdate(val ref: TitleRef, val season: Int?, val episode: Int?, val fraction: Float)
    private val playbackUpdates = kotlinx.coroutines.channels.Channel<PlaybackUpdate>(32,
        kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    fun playbackEnded(ref: TitleRef, season: Int?, episode: Int?, position: Long, duration: Long) {
        if (connected && position >= 5_000 && duration > 0) {
            playbackUpdates.trySend(PlaybackUpdate(ref, season, episode, (position.toDouble() / duration).toFloat()))
        }
    }

    suspend fun sendPlaybackUpdates() {
        for (update in playbackUpdates) {
            val sent = mutex.withLock {
                if (!connected) return@withLock false
                val bundle = withContext(Dispatchers.IO) { tokens.get(ServerProfile) } ?: return@withLock false
                client.reportPlayback(bundle, update.ref, update.season, update.episode, update.fraction) { credentials ->
                    withContext(Dispatchers.IO) { tokens.save(ServerProfile, credentials) }
                }
            }
            if (sent) sync()
        }
    }

    suspend fun disconnect() = mutex.withLock {
        val saved = withContext(Dispatchers.IO) {
            val bundle = tokens.get(ServerProfile)
            tokens.clear(ServerProfile)
            bundle
        }
        connected = false
        snapshot = SimklSnapshot()
        listOf("activities", "library", "playback").forEach { prefs.putString(it, null) }
        publish(snapshot)
        status = null
        if (saved != null) client.revoke(saved)
    }

    private fun load() = runCatching {
        SimklSnapshot(JSONObject(prefs.getString("activities") ?: "{}"),
            JSONObject(prefs.getString("library") ?: "{}"),
            JSONArray(prefs.getString("playback") ?: "[]"))
    }.getOrElse { SimklSnapshot() }

    private fun publish(snapshot: SimklSnapshot) {
        val saved = linkedSetOf<String>()
        val next = mutableListOf<ResumeItem>()
        for ((group, mediaKey) in listOf("movies" to "movie", "shows" to "show", "anime" to "anime")) {
            val bucket = snapshot.library.optJSONObject(group) ?: continue
            for (id in bucket.keys()) {
                val row = bucket.optJSONObject(id) ?: continue
                val media = row.optJSONObject(mediaKey) ?: continue
                val ref = ref(mediaKey, media) ?: continue
                if (row.optString("status") == "plantowatch") saved += ref.key
                if (row.optString("status") != "watching" || ref.type != MediaType.TV) continue
                val raw = row.optString("next_to_watch")
                val token = Regex("S([0-9]+)E([0-9]+)", RegexOption.IGNORE_CASE).matchEntire(raw)
                val info = row.optJSONObject("next_to_watch_info")
                val season = info?.optInt("season")?.takeIf { it > 0 } ?: token?.groupValues?.get(1)?.toIntOrNull()
                val episode = info?.optInt("episode")?.takeIf { it > 0 } ?: token?.groupValues?.get(2)?.toIntOrNull()
                if (season == null || episode == null || season <= 0 || episode <= 0) continue
                val date = info?.optString("date").orEmpty().takeIf { it.isNotBlank() }
                if (date != null && date.take(10) > kotlinx.datetime.TimeZone.currentSystemDefault().let { tz -> kotlin.time.Clock.System.todayIn(tz) }.toString()) continue
                next += ResumeItem("simkl:${ref.key}", media.optString("title"), null, t("SIMKL · Next episode"),
                    timestamp(row.optString("last_watched_at")), ref, season, episode)
            }
        }
        val paused = buildList {
            for (i in 0 until snapshot.playback.length()) {
                val row = snapshot.playback.optJSONObject(i) ?: continue
                val mediaKey = listOf("movie", "show", "anime").firstOrNull { row.optJSONObject(it) != null } ?: continue
                val media = row.optJSONObject(mediaKey) ?: continue
                val ref = ref(mediaKey, media) ?: continue
                val detail = row.optJSONObject("episode")
                val season = detail?.optInt(if (mediaKey == "anime" && detail.has("tvdb_season")) "tvdb_season" else "season")
                val episode = detail?.optInt(if (mediaKey == "anime" && detail.has("tvdb_number")) "tvdb_number" else "number")
                if (ref.type == MediaType.TV && (season == null || season <= 0 || episode == null || episode <= 0)) continue
                val fraction = row.optDouble("progress", 0.0).toFloat() / 100f
                if (!fraction.isFinite() || fraction !in 0f..1f) continue
                add(ResumeItem("simkl:${ref.key}", media.optString("title"), null, "SIMKL",
                    timestamp(row.optString("paused_at")), ref, season, episode, progress = fraction))
            }
        }
        watchlist = saved
        progress = (paused.sortedByDescending { it.updatedAt } + next).distinctBy { it.ref }.sortedByDescending { it.updatedAt }.take(30)
    }

    private fun ref(kind: String, media: JSONObject): TitleRef? {
        val id = media.optJSONObject("ids")?.optString("tmdb")?.toIntOrNull()?.takeIf { it > 0 } ?: return null
        val movie = kind == "movie" || (kind == "anime" && media.optString("anime_type") == "movie")
        return TitleRef(if (movie) MediaType.MOVIE else MediaType.TV, id)
    }

    private fun timestamp(value: String) = runCatching { kotlin.time.Instant.parse(value).toEpochMilliseconds() }.getOrDefault(0L)
}

