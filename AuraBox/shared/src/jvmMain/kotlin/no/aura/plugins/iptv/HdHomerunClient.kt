package no.aura.plugins.iptv

import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

object HdHomerunClient {
    private val http = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun fetchLineup(tunerIp: String): List<IptvChannel> {
        val ip = tunerIp.trim().removePrefix("http://").removePrefix("https://").removeSuffix("/")
        if (ip.isEmpty()) return emptyList()

        val url = "http://$ip/lineup.json"
        val req = Request.Builder().url(url).build()
        val body = try {
            http.newCall(req).execute().use { it.body.string() }
        } catch (_: Exception) {
            null
        } ?: return emptyList()

        val list = (Json.parse(body) as? List<*>) ?: return emptyList()
        return list.mapNotNull { item ->
            val obj = item.obj() ?: return@mapNotNull null
            val streamUrl = (obj["URL"] as? String)?.trim() ?: return@mapNotNull null
            val name = (obj["GuideName"] as? String)?.trim() ?: return@mapNotNull null
            val guideNum = (obj["GuideNumber"] as? String)?.trim() ?: ""
            val chNo = guideNum.substringBefore('.').toIntOrNull() ?: 0

            IptvChannel(
                id = "hdhr_${guideNum.replace('.', '_')}",
                name = name,
                streamUrl = streamUrl,
                group = "HDHomeRun",
                channelNumber = chNo
            )
        }
    }
}
