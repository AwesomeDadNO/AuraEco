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
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbTitle
import no.aura.os.v2.tmdb.obj
import no.aura.box.ui.HomeHeroCarousel
import no.aura.box.ui.HomePosters
import no.aura.box.ui.LocalHeroLibrary
import no.aura.box.ui.LocalMetrics
import no.aura.box.ui.PageColumn
import no.aura.box.ui.StatusText
import no.aura.box.ui.metricsFor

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
        "home" -> Icons.Rounded.Lightbulb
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

/** AuraHome: the smart home on AuraCore (Home Assistant, Philips Hue, Matter, Google Nest) as an official plugin.
 *  AuraBox draws the page itself; the manifest only adds it to AuraStore, the menu and Settings → Plugins. */
const val AuraHomeId = "no.aura.home"
internal const val AuraHomeUrl = "https://awesomedadno.github.io/AuraStore/plugins/AuraHome/manifest.json"
internal const val AuraHomeManifest = """{
  "id":"no.aura.home","name":"AuraHome","version":"1.0.0","publisher":"AuraSystems",
  "description":"Smart home from AuraCore: rooms, lights, scenes and the doorbell.",
  "resources":[],"types":[],"aura":{
    "page":{"enabled":true,"route":"home","title":"Smart home","icon":"Home","layout":"grid","order":45}
  }
}"""

/** Official plugins AuraBox draws itself: only their own manifest address may claim these ids. */
internal val OfficialPluginUrls = mapOf(AuraIptvId to AuraIptvUrl, AuraHomeId to AuraHomeUrl)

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

private val pageIcons = setOf("apps", "tv", "sensors", "movie", "music", "sports", "star", "home")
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
        if (pluginId == AuraHomeId) return listOf(homePage().copy(title = title, iconName = icon, order = order))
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
internal fun homePage() = AuraPluginPage(AuraHomeId, "Smart home", "home", null, "grid", 45)

private fun tmdbPath(raw: String?): String? {
    if (raw == null) return null
    if (raw.startsWith("/") && (raw.endsWith(".jpg") || raw.endsWith(".png") || raw.length in 10..60)) return raw
    val match = Regex(".*/t/p/[^/]+(/.*)").find(raw)
    if (match != null) return match.groupValues[1]
    return if (raw.startsWith("/")) raw else null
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
        val ref = TitleRef.parse(rawId) ?: run {
            val mediaType = if (type.equals("series", ignoreCase = true) || type.equals("tv", ignoreCase = true)) MediaType.TV else MediaType.MOVIE
            val id = rawId.removePrefix("tmdb:").toIntOrNull()?.takeIf { it > 0 } ?: return null
            TitleRef(mediaType, id)
        }
        val pPath = tmdbPath(image)
        val bPath = tmdbPath(backdrop) ?: pPath
        return TmdbTitle(
            ref = ref,
            title = title,
            overview = description.orEmpty(),
            posterPath = pPath,
            backdropPath = bPath,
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
    onOpenTitle: ((TmdbTitle) -> Unit)? = null,
    policy: ProfileOptions? = null,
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
            val rawPoster = pluginText(row["poster"] ?: row["image"] ?: row["logo"], 260)
            val rawBackdrop = pluginText(row["backdrop"] ?: row["banner"], 260)
            PluginItem(
                title = title,
                description = summary.joinToString(" · ").ifEmpty { null },
                image = if (rawPoster?.startsWith("/") == true || rawPoster?.contains("/t/p/") == true) rawPoster else page.itemUrl(rawPoster),
                backdrop = if (rawBackdrop?.startsWith("/") == true || rawBackdrop?.contains("/t/p/") == true) rawBackdrop else page.itemUrl(rawBackdrop),
                stream = page.itemUrl(row["stream"]),
                group = pluginText(row["group"], 60),
                id = pluginText(row["tmdbId"] ?: row["tmdb_id"] ?: row["id"] ?: row["imdbId"], 60),
                type = pluginText(row["type"], 20),
                year = pluginText(row["year"] ?: row["releaseYear"], 10),
                rating = (row["rating"] as? Number)?.toDouble() ?: (row["voteAverage"] as? Number)?.toDouble(),
                hero = row["hero"] == true
            )
        }
    }

    if (policy?.restricted == true) {
        val allowed by produceState<List<TmdbTitle>?>(null, rows, policy) {
            value = null
            val refs = rows.mapNotNull { it.toTmdbTitle()?.ref }.distinct()
            value = refs.mapNotNull { ref ->
                val details = (Catalog.details(ref) as? no.aura.os.v2.tmdb.TmdbResult.Ok)?.value ?: return@mapNotNull null
                val title = details.asTitle()
                val rating = details.norwegianCertification?.takeIf { policy.age == ProfileAge.TEEN } ?: details.certification
                title.takeIf { policy.canWatch(rating, details.originalLanguage == "ja",
                    title.genreIds.isEmpty() || 16 in title.genreIds) }
            }
        }
        PageColumn {
            item {
                Text(t(page.title), fontSize = 28.sp, fontWeight = FontWeight.Bold)
                OutlinedButton({ retry++ }, entry) { Text(t("Refresh")) }
            }
            val titles = allowed
            when {
                loading || titles == null -> item { StatusText(t("Loading …")) }
                document == null -> item { StatusText(t("Could not load the plugin page.")) }
                titles.isEmpty() -> item { StatusText(t("No titles are available for this age group.")) }
                else -> item { HomePosters(titles, open = { onOpenTitle?.invoke(it) }, label = t(page.title)) }
            }
        }
        return
    }

    if (page.layout == "catalog_rows") {
        val heroes = remember(rows) {
            val tagged = rows.filter { it.hero }.mapNotNull { it.toTmdbTitle() }.distinctBy { it.ref.key }
            if (tagged.isNotEmpty()) tagged
            else rows.groupBy { it.group }.values.mapNotNull { it.firstOrNull()?.toTmdbTitle() }.distinctBy { it.ref.key }.take(5)
        }
        val list = androidx.compose.foundation.lazy.rememberLazyListState()
        LaunchedEffect(heroes.isNotEmpty()) { if (heroes.isNotEmpty()) list.scrollToItem(0) }
        val library = LocalHeroLibrary.current

        BoxWithConstraints(entry.fillMaxSize()) {
            CompositionLocalProvider(LocalMetrics provides metricsFor(maxWidth, maxHeight)) {
                PageColumn(list) {
                    if (heroes.isNotEmpty()) {
                        item("hero") {
                            HomeHeroCarousel(
                                items = heroes,
                                genres = emptyMap(),
                                liked = library?.liked.orEmpty(),
                                onLike = { library?.toggleLiked(it.ref.key) },
                                onOpen = { onOpenTitle?.invoke(it) }
                            )
                        }
                    }
                    rows.groupBy { it.group }.forEach { (name, items) ->
                        val titles = items.mapNotNull { it.toTmdbTitle() }.distinctBy { it.ref.key }
                        if (titles.isNotEmpty()) {
                            item("row:${name.orEmpty()}") {
                                HomePosters(titles, open = { onOpenTitle?.invoke(it) }, label = t(name.orEmpty()))
                            }
                        }
                    }
                    if (loading) {
                        item("loading") {
                            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                    } else if (document == null) {
                        item("error") {
                            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                StatusText(t("Could not load the plugin page."))
                            }
                        }
                    }
                }
            }
        }
        return
    }

    var group by remember(page.key) { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(t(page.title), fontSize = 28.sp, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ retry++ }, entry) { Text(t("Refresh")) }
                if (onSettings != null) OutlinedButton(onSettings) { Text(t("Settings")) }
            }
        }
        pluginText(document?.get("description"), 900)?.let { Text(it, color = Color.LightGray) }
        if (loading) CircularProgressIndicator()
        else if (document == null) Text(t("Could not load the plugin page."))

        when (page.layout) {
            "channels_epg" -> {
                val groups = rows.mapNotNull { it.group }.distinct()
                if (groups.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(group == null, { group = null }, { Text(t("All")) }) }
                    items(groups) { name -> FilterChip(group == name, { group = name }, { Text(t(name)) }) }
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
