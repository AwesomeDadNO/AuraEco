package no.aura.box

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.compat.Http
import coil3.compose.AsyncImage
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.layout.ContentScale
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj

// Installed manifests can request host-rendered pages. They never supply executable UI.
data class AuraPluginPage internal constructor(
    val key: String,
    val title: String,
    val iconName: String,
    internal val endpoint: String?,
    internal val layout: String = "grid",
    val order: Int = 100,
    internal val origin: String = "",
) {
    val icon get() = when (iconName) {
        "sensors" -> Icons.Rounded.Sensors
        "tv" -> Icons.Rounded.Tv
        "movie" -> Icons.Rounded.Movie
        "music" -> Icons.Rounded.MusicNote
        "sports" -> Icons.Rounded.SportsSoccer
        "star" -> Icons.Rounded.Star
        else -> Icons.Rounded.Apps
    }
}

internal const val AuraIptvId = "no.aura.iptv"
internal const val AuraIptvUrl = "https://awesomedadno.github.io/AuraStore/plugins/AuraIPTV/manifest.json"
internal const val AuraIptvManifest = """{
  "id":"no.aura.iptv","name":"AuraLive / IPTV","version":"1.0.0","publisher":"AuraSystems",
  "resources":["stream"],"types":["tv"],"aura":{
    "page":{"enabled":true,"route":"iptv","title":"Live TV","icon":"Sensors","layout":"channels_epg","order":40},
    "settings":{"path":"/aura/settings"}
  }
}"""

private val pageId = Regex("[a-z][a-z0-9_-]{0,39}")
private val pagePath = Regex("/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)*")
private fun safePagePath(value: Any?): String? = pluginText(value, 180)
    ?.takeIf { pagePath.matches(it) && it.split('/').none { part -> part == "." || part == ".." } }

private fun AuraPluginPage.itemUrl(raw: Any?): String? {
    val value = pluginText(raw, 260) ?: return null
    val path = if (value.startsWith("$origin/")) value.removePrefix(origin) else value
    return safePagePath(path)?.let { origin + it }
}

private val pageIcons = setOf("apps", "tv", "sensors", "movie", "music", "sports", "star")
private val pageLayouts = setOf("channels_epg", "catalog_rows", "grid")

internal fun pluginText(value: Any?, max: Int) =
    (value as? String)?.trim()?.takeIf { it.length in 1..max && it.none(Char::isISOControl) }

internal fun pluginJson(document: String?) =
    document?.takeIf { it.length <= 65_536 }?.let { runCatching { Json.parse(it).obj() }.getOrNull() }

internal fun manifestPages(root: Map<String, Any?>, origin: String, pluginId: String, manifestBase: String = origin): List<AuraPluginPage>? {
    val aura = root["aura"].obj()
    if ("page" in aura.orEmpty()) {
        val item = aura?.get("page").obj() ?: return null
        if (item["enabled"] == false) return emptyList()
        if (item["enabled"] != true) return null
        val id = pluginText(item["route"], 40)?.takeIf(pageId::matches) ?: return null
        val title = pluginText(item["title"], 60) ?: return null
        val icon = pluginText(item["icon"], 12)?.lowercase()?.takeIf { it in pageIcons } ?: return null
        val layout = pluginText(item["layout"], 20)?.takeIf { it in pageLayouts } ?: return null
        val order = item["order"]?.let { rawOrder ->
            val number = (rawOrder as? Number)?.toDouble() ?: return null
            if (number !in 0.0..1000.0 || number != number.toInt().toDouble()) return null
            number.toInt()
        } ?: 100
        if (pluginId == AuraIptvId && layout == "channels_epg") return listOf(iptvPage().copy(title = title, iconName = icon, order = order))
        val path = item["path"]
        val endpoint = if (path != null) {
            safePagePath(path)?.let { origin + it } ?: return null
        } else {
            val catalog = (root["catalogs"] as? List<*>).orEmpty().mapNotNull { it.obj() }.firstOrNull {
                it["id"] == id
            } ?: return null
            val type = pluginText(catalog["type"], 24)?.takeIf(pageId::matches) ?: return null
            "$manifestBase/catalog/$type/$id.json"
        }
        return listOf(AuraPluginPage("$origin|$pluginId|$id", title, icon, endpoint, layout, order, origin))
    }
    val block = if ("schemaVersion" in root) root["capabilities"].obj() else root["aura"].obj()
    val raw = block?.get("pages") ?: return if (pluginId == AuraIptvId) listOf(iptvPage()) else emptyList()
    val rows = (raw as? List<*>)?.takeIf { it.size in 1..4 } ?: return null
    val pages = rows.map { row ->
        val item = row.obj() ?: return null
        val id = pluginText(item["id"], 40)?.takeIf(pageId::matches) ?: return null
        val title = pluginText(item["title"], 60) ?: return null
        val icon = pluginText(item["icon"], 12)?.takeIf { it in pageIcons } ?: return null
        val path = safePagePath(item["path"]) ?: return null
        AuraPluginPage("$origin|$pluginId|$id", title, icon, origin + path, origin = origin)
    }
    return pages.takeIf { it.distinctBy(AuraPluginPage::key).size == it.size }
}

internal fun iptvPage() = AuraPluginPage(AuraIptvId, "Live TV", "sensors", null, "channels_epg", 40)

internal suspend fun publicPluginPage(endpoint: String): String? {
    val answer = Http.send("GET", endpoint, maxBody = 65_536)
    return answer.body.takeIf { answer.code in 200..299 }
}

private data class PluginItem(val title: String, val description: String?, val image: String?, val stream: String?, val group: String?)

@Composable
internal fun PluginDocumentPage(page: AuraPluginPage, entry: Modifier, load: suspend (String) -> String?,
                                onSettings: (() -> Unit)?, play: ((String, String) -> Unit)?) {
    var retry by remember(page.key) { mutableIntStateOf(0) }
    var document by remember(page.key) { mutableStateOf<Map<String, Any?>?>(null) }
    var loading by remember(page.key) { mutableStateOf(true) }
    LaunchedEffect(page.key, retry) {
        loading = true
        document = pluginJson(page.endpoint?.let { load(it) })
        loading = false
    }
    val rows = remember(document) {
        val items = (document?.get("items") ?: document?.get("metas")) as? List<*>
        items.orEmpty().take(100).mapNotNull { raw ->
            val row = raw.obj() ?: return@mapNotNull null
            val title = pluginText(row["title"] ?: row["name"], 120) ?: return@mapNotNull null
            val summary = listOfNotNull(pluginText(row["description"], 480), pluginText(row["now"], 160), pluginText(row["next"], 160))
            PluginItem(title, summary.joinToString(" · ").ifEmpty { null },
                page.itemUrl(row["image"] ?: row["logo"] ?: row["poster"]),
                page.itemUrl(row["stream"]),
                pluginText(row["group"], 60))
        }
    }
    var group by remember(page.key) { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(page.title, fontSize = 28.sp, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton({ retry++ }, entry) { Text(t("Refresh")) }
            if (onSettings != null) OutlinedButton(onSettings) { Text(t("Settings")) }
        }
        pluginText(document?.get("description"), 900)?.let { Text(it) }
        if (loading) CircularProgressIndicator()
        else if (document == null) Text(t("Could not load the plugin page."))
        when (page.layout) {
            "catalog_rows" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                rows.groupBy { it.group }.forEach { (name, items) ->
                    item {
                        if (name != null) Text(name, fontWeight = FontWeight.SemiBold)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(items) { PluginCard(it, play, Modifier.width(144.dp)) }
                        }
                    }
                }
            }
            "channels_epg" -> {
                val groups = rows.mapNotNull { it.group }.distinct()
                if (groups.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(group == null, { group = null }, { Text(t("All")) }) }
                    items(groups) { name -> FilterChip(group == name, { group = name }, { Text(name) }) }
                }
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(rows.filter { group == null || it.group == group }) { PluginCard(it, play, Modifier.fillMaxWidth()) }
                }
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(144.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows) { PluginCard(it, play, Modifier.fillMaxWidth()) }
            }
        }
    }
}

@Composable
private fun PluginCard(item: PluginItem, play: ((String, String) -> Unit)?, modifier: Modifier) {
    val content: @Composable ColumnScope.() -> Unit = {
        item.image?.let { AsyncImage(it, null, Modifier.fillMaxWidth().height(88.dp), contentScale = ContentScale.Fit) }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, fontWeight = FontWeight.SemiBold)
            item.description?.let { Text(it, maxLines = 3) }
        }
    }
    val stream = item.stream
    if (stream != null && play != null) Card(onClick = { play(stream, item.title) }, modifier = modifier, content = content)
    else Card(modifier = modifier, content = content)
}
