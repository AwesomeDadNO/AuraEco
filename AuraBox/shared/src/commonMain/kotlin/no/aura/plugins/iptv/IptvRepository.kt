package no.aura.plugins.iptv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.box.jvm.JvmPrefs
import no.aura.compat.Http
import kotlinx.coroutines.CancellationException
import io.ktor.http.Url

internal fun iptvUrl(raw: String): String? {
    if (!raw.startsWith("https://", true) && !raw.startsWith("http://", true)) return null
    return runCatching { Url(raw) }.getOrNull()?.takeIf {
        it.host.isNotBlank() && it.user == null && it.password == null && it.fragment.isEmpty()
    }?.toString()
}

internal suspend fun iptvGet(raw: String, limit: Int = 12 * 1024 * 1024): String? {
    val url = iptvUrl(raw) ?: return null
    val answer = Http.send("GET", url, headers = mapOf("User-Agent" to "AuraBox/1.0", "Accept" to "*/*"),
        maxBody = limit, readTimeoutMs = 20_000)
    return answer.body.takeIf { answer.code in 200..299 }
}

class IptvRepository {
    companion object {
        val instance: IptvRepository by lazy { IptvRepository() }
    }

    var channels by mutableStateOf<List<IptvChannelWithEpg>>(emptyList())
        private set

    var categories by mutableStateOf<List<String>>(emptyList())
        private set

    var isLoading by mutableStateOf(false)
        private set

    var lastError by mutableStateOf<String?>(null)
        private set

    fun isConfigured(prefs: JvmPrefs): Boolean {
        val type = prefs.getString("auraiptv.type") ?: "m3u"
        return when (type) {
            "m3u" -> !prefs.getString("auraiptv.m3u_url").isNullOrBlank()
            "xtream" -> !prefs.getString("auraiptv.xtream_server").isNullOrBlank() &&
                    !prefs.getString("auraiptv.xtream_user").isNullOrBlank() &&
                    !prefs.getString("auraiptv.xtream_pass").isNullOrBlank()
            "hdhomerun" -> !prefs.getString("auraiptv.hdhomerun_ip").isNullOrBlank()
            else -> false
        }
    }

    fun reload(prefs: JvmPrefs, scope: CoroutineScope) = scope.launch {
        if (isLoading) return@launch
        isLoading = true
        lastError = null
        try {
            val rawChannels = withContext(Dispatchers.IO) {
                val type = prefs.getString("auraiptv.type") ?: "m3u"
                when (type) {
                    "xtream" -> {
                        val server = prefs.getString("auraiptv.xtream_server") ?: ""
                        val user = prefs.getString("auraiptv.xtream_user") ?: ""
                        val pass = prefs.getString("auraiptv.xtream_pass") ?: ""
                        XtreamCodesClient.fetchChannels(server, user, pass)
                    }
                    "hdhomerun" -> {
                        val ip = prefs.getString("auraiptv.hdhomerun_ip") ?: ""
                        HdHomerunClient.fetchLineup(ip)
                    }
                    else -> {
                        val m3uUrl = prefs.getString("auraiptv.m3u_url") ?: ""
                        if (m3uUrl.isNotBlank()) {
                            val body = iptvGet(m3uUrl) ?: error("Playlist unavailable")
                            if (body.lineSequence().any { it.startsWith("#EXT-X-", ignoreCase = true) }) {
                                listOf(IptvChannel("m3u8", "Live TV", streamUrl = m3uUrl))
                            } else M3uParser.parse(body)
                        } else {
                            emptyList()
                        }
                    }
                }
            }

            // Optional XMLTV EPG
            val epgUrl = prefs.getString("auraiptv.epg_url")?.trim()
            val epgMap = if (!epgUrl.isNullOrBlank()) {
                withContext(Dispatchers.IO) {
                    iptvGet(epgUrl, 24 * 1024 * 1024)?.let(XmltvParser::parse).orEmpty()
                }
            } else emptyMap()

            val now = kotlin.time.Clock.System.now().epochSeconds
            val mapped = rawChannels.filter { iptvUrl(it.streamUrl) != null || it.streamUrl.startsWith("rtmp://") }.map { channel ->
                val progs = epgMap[channel.tvgId] ?: epgMap[channel.name] ?: emptyList()
                val current = progs.firstOrNull { it.startEpochSec <= now && now < it.endEpochSec }
                val next = progs.firstOrNull { it.startEpochSec > now }
                IptvChannelWithEpg(channel, current, next)
            }

            val allGroups = listOf("Alle") + mapped.map { it.channel.group }.distinct().sorted()
            withContext(Dispatchers.Main) {
                channels = mapped
                categories = allGroups
                isLoading = false
            }
        } catch (e: CancellationException) {
            isLoading = false
            throw e
        } catch (_: Exception) {
            withContext(Dispatchers.Main) {
                lastError = "Could not load channels."
                isLoading = false
            }
        }
    }

    /** Matches a live match or channel name against available channels */
    fun findChannelForQuery(query: String): IptvChannelWithEpg? {
        val q = query.lowercase().trim()
        if (q.isEmpty()) return null
        return channels.firstOrNull {
            it.channel.name.lowercase().contains(q) ||
                    (it.currentProgram?.title?.lowercase()?.contains(q) == true)
        }
    }
}
