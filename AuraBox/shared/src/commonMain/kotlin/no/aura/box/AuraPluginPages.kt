package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import no.aura.compat.Http
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle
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
    if (value.startsWith("https://") || value.startsWith("http://")) return value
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

internal data class PluginItem(
    val title: String,
    val description: String?,
    val image: String?,
    val backdrop: String?,
    val stream: String?,
    val group: String?,
    val id: String?,
    val type: String?,
    val year: String?,
    val rating: Double?,
    val hero: Boolean = false,
) {
    fun toTmdbTitle(): TmdbTitle? {
        val rawId = id ?: return null
        val (mediaType, idInt) = if (rawId.startsWith("tmdb:")) {
            val parsedType = if (type == "series" || type == "tv") MediaType.TV else MediaType.MOVIE
            val parsedId = rawId.removePrefix("tmdb:").toIntOrNull() ?: return null
            parsedType to parsedId
        } else {
            val parsedId = rawId.toIntOrNull() ?: return null
            val parsedType = if (type == "series" || type == "tv") MediaType.TV else MediaType.MOVIE
            parsedType to parsedId
        }
        return TmdbTitle(
            ref = TitleRef(mediaType, idInt),
            title = title,
            overview = description.orEmpty(),
            posterPath = image,
            backdropPath = backdrop,
            date = year,
            voteAverage = rating,
            voteCount = if (rating != null && rating > 0) 1000 else 0,
            genreIds = emptyList()
        )
    }
}

@Composable
internal fun PluginDocumentPage(
    page: AuraPluginPage,
    entry: Modifier = Modifier,
    load: suspend (String) -> String?,
    onSettings: (() -> Unit)?,
    play: ((String, String) -> Unit)?,
    onOpenTitle: ((TmdbTitle) -> Unit)? = null
) {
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
            PluginItem(
                title = title,
                description = summary.joinToString(" · ").ifEmpty { null },
                image = page.itemUrl(row["image"] ?: row["logo"] ?: row["poster"]),
                backdrop = page.itemUrl(row["backdrop"] ?: row["banner"]),
                stream = page.itemUrl(row["stream"]),
                group = pluginText(row["group"], 60),
                id = pluginText(row["id"] ?: row["imdbId"] ?: row["tmdbId"], 60),
                type = pluginText(row["type"], 20),
                year = pluginText(row["year"] ?: row["releaseYear"], 10),
                rating = (row["rating"] as? Number)?.toDouble() ?: (row["voteAverage"] as? Number)?.toDouble(),
                hero = row["hero"] == true
            )
        }
    }
    var group by remember(page.key) { mutableStateOf<String?>(null) }
    val heroes = remember(rows) {
        val tagged = rows.filter { it.hero && (it.backdrop != null || it.image != null) }
        if (tagged.isNotEmpty()) tagged else rows.groupBy { it.group }.values.mapNotNull { it.firstOrNull { item -> item.backdrop != null } }.take(5)
    }
    var heroIndex by remember(heroes) { mutableIntStateOf(0) }
    val currentHero = heroes.getOrNull(heroIndex)

    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(page.title, fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ retry++ }, entry) { Text(t("Refresh")) }
                if (onSettings != null) OutlinedButton(onSettings) { Text(t("Settings")) }
            }
        }
        pluginText(document?.get("description"), 900)?.let { Text(it, color = Color.LightGray) }
        if (loading) CircularProgressIndicator()
        else if (document == null) Text(t("Could not load the plugin page."))

        when (page.layout) {
            "catalog_rows" -> LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                if (currentHero != null) {
                    item("hero") {
                        val heroTmdb = currentHero.toTmdbTitle()
                        Box(Modifier.fillMaxWidth().height(260.dp).clip(RoundedCornerShape(12.dp))) {
                            AsyncImage(
                                currentHero.backdrop ?: currentHero.image.orEmpty(),
                                null,
                                Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000), Color(0xEE111111)))))
                            Column(Modifier.align(Alignment.BottomStart).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                currentHero.group?.let {
                                    Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.primary) {
                                        Text(it, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }
                                Text(currentHero.title, fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    currentHero.year?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
                                    currentHero.rating?.let { Text("⭐ ${((it * 10).toInt() / 10.0)}", color = Color(0xFFFFB800), fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
                                }
                                currentHero.description?.let { Text(it, maxLines = 2, color = Color(0xFFDDDDDD), fontSize = 13.sp) }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (heroTmdb != null && onOpenTitle != null) {
                                        Button(onClick = { onOpenTitle(heroTmdb) }) {
                                            Text(t("Play"))
                                        }
                                        OutlinedButton(onClick = { onOpenTitle(heroTmdb) }) {
                                            Text(t("Details"))
                                        }
                                    } else if (currentHero.stream != null && play != null) {
                                        Button(onClick = { play(currentHero.stream, currentHero.title) }) {
                                            Text(t("Play"))
                                        }
                                    }
                                    if (heroes.size > 1) {
                                        OutlinedButton(onClick = { heroIndex = (heroIndex + 1) % heroes.size }) {
                                            Text("Neste (${heroIndex + 1}/${heroes.size})")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                rows.groupBy { it.group }.forEach { (name, items) ->
                    item(name ?: "catalog_row") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (name != null) Text(name, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                items(items) { item ->
                                    PluginPosterCard(item, play, onOpenTitle)
                                }
                            }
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
                    items(rows.filter { group == null || it.group == group }) { PluginCard(it, play, onOpenTitle, Modifier.fillMaxWidth()) }
                }
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(144.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(rows) { PluginCard(it, play, onOpenTitle, Modifier.fillMaxWidth()) }
            }
        }
    }
}

@Composable
private fun PluginPosterCard(item: PluginItem, play: ((String, String) -> Unit)?, onOpenTitle: ((TmdbTitle) -> Unit)?) {
    val tmdb = item.toTmdbTitle()
    val onClick = {
        if (tmdb != null && onOpenTitle != null) {
            onOpenTitle(tmdb)
        } else if (item.stream != null && play != null) {
            play(item.stream, item.title)
        }
    }
    Column(Modifier.width(135.dp).clickable(onClick = onClick), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.width(135.dp).height(200.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF222222))) {
            if (item.image != null) {
                AsyncImage(item.image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
            if (item.rating != null && item.rating > 0) {
                Surface(
                    shape = RoundedCornerShape(bottomEnd = 6.dp),
                    color = Color(0xCC000000),
                    modifier = Modifier.align(Alignment.TopStart)
                ) {
                    Text("⭐ ${((item.rating * 10).toInt() / 10.0)}", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color(0xFFFFB800))
                }
            }
        }
        Text(item.title, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        item.year?.let { Text(it, fontSize = 12.sp, color = Color.Gray) }
    }
}

@Composable
private fun PluginCard(item: PluginItem, play: ((String, String) -> Unit)?, onOpenTitle: ((TmdbTitle) -> Unit)?, modifier: Modifier) {
    val tmdb = item.toTmdbTitle()
    val onClick = {
        if (tmdb != null && onOpenTitle != null) {
            onOpenTitle(tmdb)
        } else if (item.stream != null && play != null) {
            play(item.stream, item.title)
        }
    }
    val content: @Composable ColumnScope.() -> Unit = {
        item.image?.let { AsyncImage(it, null, Modifier.fillMaxWidth().height(88.dp), contentScale = ContentScale.Fit) }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.title, fontWeight = FontWeight.SemiBold)
            item.description?.let { Text(it, maxLines = 3) }
        }
    }
    if (tmdb != null || item.stream != null) Card(onClick = onClick, modifier = modifier, content = content)
    else Card(modifier = modifier, content = content)
}
