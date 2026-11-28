package no.aura.launcher

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.os.v2.simkl.*
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

internal val LocalSimkl = staticCompositionLocalOf<Simkl?> { null }

internal class Simkl(context: Context) {
    val client = SimklV2Client(BuildConfig.SIMKL_CLIENT_ID)
    private val tokens = SimklProfileTokens(context)
    private val prefs = context.getSharedPreferences("aura_simkl_library", 0)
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
                prefs.edit().clear().apply()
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
                status = "Kunne ikke synkronisere SIMKL. Prøv igjen."
            } else {
                snapshot = result
                prefs.edit().putString("activities", result.activities.toString())
                    .putString("library", result.library.toString()).putString("playback", result.playback.toString()).apply()
                publish(result)
                status = "Min liste og Fortsett å se er synkronisert."
            }
        } finally { syncing = false }
    }

    suspend fun addToWatchlist(ref: TitleRef) {
        val added = mutex.withLock {
            if (!connected) return@withLock false
            val bundle = withContext(Dispatchers.IO) { tokens.get(ServerProfile) } ?: return@withLock false
            client.addToPlanToWatch(bundle, ref) { credentials ->
                withContext(Dispatchers.IO) { tokens.save(ServerProfile, credentials) }
            }
        }
        if (added) sync()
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
        prefs.edit().clear().apply()
        publish(snapshot)
        status = null
        if (saved != null) client.revoke(saved)
    }

    private fun load() = runCatching {
        SimklSnapshot(JSONObject(prefs.getString("activities", "{}").orEmpty()),
            JSONObject(prefs.getString("library", "{}").orEmpty()),
            JSONArray(prefs.getString("playback", "[]").orEmpty()))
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
                if (date != null && date.take(10) > java.time.LocalDate.now().toString()) continue
                next += ResumeItem("simkl:${ref.key}", media.optString("title"), null, "SIMKL · Neste episode",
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

    private fun timestamp(value: String) = runCatching { Instant.parse(value).toEpochMilli() }.getOrDefault(0L)
}

@Composable
internal fun SimklSettings(simkl: Simkl) {
    val scope = rememberCoroutineScope()
    var pairing by remember { mutableStateOf(false) }
    var pin by remember { mutableStateOf<SimklPin?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(pairing) {
        if (!pairing) return@LaunchedEffect
        val code = simkl.client.begin()
        if (code == null) {
            note = "Kunne ikke hente koblingskode fra SIMKL."
            pairing = false
            return@LaunchedEffect
        }
        pin = code
        var interval = code.intervalSeconds
        while (true) {
            delay(interval * 1000)
            when (val answer = simkl.client.check(code)) {
                SimklPinStatus.Pending -> Unit
                SimklPinStatus.SlowDown -> interval += 5
                is SimklPinStatus.Failed -> { note = answer.reason; break }
                is SimklPinStatus.Approved -> {
                    note = if (simkl.connect(answer.token)) null else "Kunne ikke lagre SIMKL-tilkoblingen."
                    break
                }
            }
        }
        pin = null
        pairing = false
    }

    if (!simkl.client.configured) Text("SIMKL er ikke konfigurert i dette bygget.", color = Color.LightGray)
    else if (simkl.connected) {
        Text("Tilkoblet · Import til Min liste og Fortsett å se", color = Color.LightGray)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (simkl.syncing) "Synkroniserer …" else "Synkroniser nå") {
                if (!simkl.syncing) scope.launch { simkl.sync() }
            }
            Pill("Koble fra") { scope.launch { simkl.disconnect() } }
        }
    } else if (pairing) {
        val code = pin
        if (code == null) Text("Henter koblingskode …")
        else {
            Text("Åpne ${code.verificationUrl} og skriv inn koden.")
            Text(code.userCode)
        }
        Pill("Avbryt") { pairing = false; pin = null }
    } else Pill("Koble til SIMKL") { note = null; pairing = true }
    (note ?: simkl.status)?.let { Text(it, color = Color.LightGray) }
}
