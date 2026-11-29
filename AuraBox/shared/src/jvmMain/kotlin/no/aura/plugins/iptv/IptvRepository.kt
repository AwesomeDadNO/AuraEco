package no.aura.plugins.iptv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.box.jvm.JvmPrefs
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

class IptvRepository {
    companion object {
        val instance: IptvRepository by lazy { IptvRepository() }
    }

    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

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
                    !prefs.getString("auraiptv.xtream_user").isNullOrBlank()
            "hdhomerun" -> !prefs.getString("auraiptv.hdhomerun_ip").isNullOrBlank()
            else -> false
        }
    }

    fun reload(prefs: JvmPrefs, scope: CoroutineScope? = null) {
        val runnable = suspend {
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
                                val req = Request.Builder().url(m3uUrl).header("User-Agent", "AuraBox/1.0").build()
                                val body = http.newCall(req).execute().use { it.body.string() }
                                M3uParser.parse(body)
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
                        try {
                            val req = Request.Builder().url(epgUrl).header("User-Agent", "AuraBox/1.0").build()
                            val body = http.newCall(req).execute().use { it.body.string() }
                            XmltvParser.parse(body)
                        } catch (_: Exception) {
                            emptyMap()
                        }
                    }
                } else emptyMap()

                val now = System.currentTimeMillis() / 1000L
                val mapped = rawChannels.map { channel ->
                    val progs = epgMap[channel.tvgId] ?: epgMap[channel.name] ?: emptyList()
                    val current = progs.firstOrNull { it.startEpochSec <= now && now < it.endEpochSec }
                    val next = progs.firstOrNull { it.startEpochSec >= now }
                    IptvChannelWithEpg(channel, current, next)
                }

                val allGroups = listOf("Alle") + mapped.map { it.channel.group }.distinct().sorted()
                withContext(Dispatchers.Main) {
                    channels = mapped
                    categories = allGroups
                    isLoading = false
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    lastError = e.message ?: "Kunne ikke hente kanaler"
                    isLoading = false
                }
            }
        }

        if (scope != null) {
            scope.launch { runnable() }
        } else {
            CoroutineScope(Dispatchers.IO).launch { runnable() }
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
