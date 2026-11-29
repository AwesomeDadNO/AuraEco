package no.aura.plugins.iptv

import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import io.ktor.http.encodeURLPathPart
import io.ktor.http.encodeURLParameter

object XtreamCodesClient {
    suspend fun fetchChannels(serverUrl: String, username: String, password: String): List<IptvChannel> {
        val base = serverUrl.trim().removeSuffix("/")
        val user = username.trim()
        val pass = password.trim()
        if (base.isEmpty() || user.isEmpty() || pass.isEmpty()) return emptyList()

        val categories = fetchCategories(base, user, pass)
        val streamsUrl = "$base/player_api.php?username=${user.encodeURLParameter()}&password=${pass.encodeURLParameter()}&action=get_live_streams"
        val body = iptvGet(streamsUrl) ?: return emptyList()

        val list = (Json.parse(body) as? List<*>) ?: return emptyList()
        return list.mapNotNull { item ->
            val obj = item.obj() ?: return@mapNotNull null
            val streamId = (obj["stream_id"] as? Number)?.toInt()
                ?: (obj["stream_id"] as? String)?.toIntOrNull()
                ?: return@mapNotNull null
            val name = (obj["name"] as? String)?.trim() ?: return@mapNotNull null
            val catId = (obj["category_id"] as? String) ?: (obj["category_id"] as? Number)?.toString() ?: ""
            val group = categories[catId] ?: "Generelt"
            val icon = (obj["stream_icon"] as? String)?.trim()?.takeIf { it.startsWith("http") }
            val epgId = (obj["epg_channel_id"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
            val num = (obj["num"] as? Number)?.toInt() ?: 0
            val streamUrl = "$base/live/${user.encodeURLPathPart()}/${pass.encodeURLPathPart()}/$streamId.ts"

            IptvChannel(
                id = "xtream_$streamId",
                name = name,
                logoUrl = icon,
                streamUrl = streamUrl,
                group = group,
                tvgId = epgId,
                channelNumber = num
            )
        }
    }

    private suspend fun fetchCategories(base: String, user: String, pass: String): Map<String, String> {
        val catUrl = "$base/player_api.php?username=${user.encodeURLParameter()}&password=${pass.encodeURLParameter()}&action=get_live_categories"
        val body = iptvGet(catUrl) ?: return emptyMap()

        val list = (Json.parse(body) as? List<*>) ?: return emptyMap()
        return list.mapNotNull { item ->
            val obj = item.obj() ?: return@mapNotNull null
            val id = (obj["category_id"] as? String) ?: (obj["category_id"] as? Number)?.toString() ?: return@mapNotNull null
            val name = (obj["category_name"] as? String)?.trim() ?: return@mapNotNull null
            id to name
        }.toMap()
    }
}
