package no.aura.box.jvm

import no.aura.box.AuraIptvId
import no.aura.box.AuraIptvUrl
import no.aura.box.AuraPluginPage
import no.aura.box.manifestPages

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import no.aura.box.AuraStoreDeveloper
import no.aura.box.AuraStoreSource
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.obj
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress

internal const val MAX_MANIFEST = 65_536
/** Stream answers can be large (Stremio add-ons such as AIOStreams list hundreds of results); manifests keep [MAX_MANIFEST]. */
internal const val MAX_STORE_RESPONSE = 1_048_576
internal const val MAX_STORE_URL = 8192
private val pluginId = Regex("[a-z][a-z0-9-]*(?:\\.[a-z][a-z0-9-]*)+")
private val pluginVersion = Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[a-zA-Z0-9.-]+)?(?:\\+[a-zA-Z0-9.-]+)?")
private val endpointPath = Regex("/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_.-]+)*")
private val domainHost = Regex("(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z][a-z0-9-]{1,62}")

private val ipLiteral = Regex("[0-9.]+|[0-9a-fA-F:]+")

/**
 * A plugin or media URL AuraStore may open: public HTTPS domains only, as v1 requires. With [local]
 * (the developer switch) also this computer and the home network, over http as well.
 */
internal fun storeUrl(raw: String, local: Boolean = AuraStoreDeveloper.localPlugins): HttpUrl? {
    if (raw.length !in 1..MAX_STORE_URL || raw.any { ch -> ch.isWhitespace() || ch.isISOControl() || ch == '\\' }) return null
    if (!raw.startsWith("https://", ignoreCase = true) && !(local && raw.startsWith("http://", ignoreCase = true))) return null
    val url = raw.toHttpUrlOrNull()?.takeIf { it.username.isEmpty() && it.password.isEmpty() && it.fragment == null } ?: return null
    val public = url.isHttps && domainHost.matches(url.host) && !url.host.endsWith(".local") && !url.host.endsWith(".localhost")
    return url.takeIf { public || (local && localStoreHost(url.host)) }
}

/** This computer or the home network: what only the developer switch opens up. */
internal fun localStoreHost(host: String): Boolean =
    host == "localhost" || host.endsWith(".local") || host.endsWith(".localhost") ||
        (ipLiteral.matches(host) && runCatching { !publicStoreAddress(InetAddress.getByName(host)) }.getOrDefault(false))

private fun HttpUrl.origin(): String = newBuilder().encodedPath("/").query(null).build().toString().removeSuffix("/")

internal data class StorePlugin(
    val id: String, val name: String, val publisher: String, val description: String, val version: String,
    val manifestUrl: HttpUrl, val path: String, val types: Set<String>, val namespaces: Set<String>,
    val mediaOrigins: Set<String>, val document: String, val usesStremio: Boolean = false,
    /** Origin-relative path of the plugin's settings (`capabilities.settings` or, in a Stremio manifest, `aura.settings`). */
    val settingsPath: String? = null,
    val pages: List<AuraPluginPage> = emptyList(),
    val streamNamespaces: Map<String, Set<String>> = emptyMap(),
) {
    val origin get() = manifestUrl.origin()
    val local get() = localStoreHost(manifestUrl.host)
    val settingsUrl get() = settingsPath?.let { manifestUrl.newBuilder().encodedPath(it).query(null).build().toString() }
    override fun toString() = "StorePlugin(id=$id, origin=$origin)"
    fun request(ref: TitleRef, imdb: String?, season: Int?, episode: Int?): String? {
        val movie = ref.type == MediaType.MOVIE
        val type = if (movie) "movie" else "episode"
        if (type !in types || (!movie && ((season ?: 0) <= 0 || (episode ?: 0) <= 0))) return null
        val accepted = streamNamespaces[type] ?: namespaces
        val includeTmdb = "tmdb" in accepted
        val validImdb = imdb?.takeIf { "imdb" in accepted && it.matches(Regex("tt[0-9]{1,10}")) }
        if (usesStremio) {
            val id = validImdb ?: if (includeTmdb) "tmdb:${ref.id}" else return null
            val videoId = if (movie) id else "$id:$season:$episode"
            return manifestUrl.newBuilder().removePathSegment(manifestUrl.pathSize - 1)
                .addPathSegment("stream").addPathSegment(if (movie) "movie" else "series")
                .addPathSegment("$videoId.json").build().toString()
        }
        if (!includeTmdb && validImdb == null) return null
        return manifestUrl.newBuilder().encodedPath(path).query(null)
            .addQueryParameter("type", type).apply {
                if (includeTmdb) addQueryParameter("tmdbId", ref.id.toString())
                if (validImdb != null) addQueryParameter("imdbId", validImdb)
                if (!movie) { addQueryParameter("season", season.toString()); addQueryParameter("episode", episode.toString()) }
            }.build().toString()
    }
}

internal object StoreDemo {
    const val id = "no.aura.store.open-films"
    const val name = "Open Films"
    const val attribution = "Big Buck Bunny © 2008 Blender Foundation · CC BY 3.0 · peach.blender.org"
    const val video = "https://media.w3.org/2010/05/bunny/movie.mp4"
}

internal class AuraStore(
    private val prefs: JvmPrefs,
    private val fetch: suspend (String) -> String?,
    private val relay: (String) -> String = { it },
    private val stremioRelay: (String) -> String = relay,
    /** method, URL, JSON body → response JSON (also for 400 answers), or null. */
    private val settingsCall: suspend (String, String, String?) -> String? = { _, _, _ -> null },
) {
    var localPlugins by mutableStateOf(prefs.getBoolean("local-plugins", false).also { AuraStoreDeveloper.localPlugins = it })
        private set

    var demoInstalled by mutableStateOf(prefs.getBoolean("open-films", false))
        private set
    var plugins by mutableStateOf(
        pluginRows(prefs).mapNotNull { row ->
            parse(row["url"] as? String ?: return@mapNotNull null, row["manifest"] as? String ?: return@mapNotNull null, local = true)
                ?.takeUnless { it.id == StoreDemo.id }
        }.distinctBy { it.id to it.origin }
    )
        private set
    val count get() = plugins.size + if (demoInstalled) 1 else 0
    val available get() = demoInstalled || plugins.isNotEmpty()

    /** Installed plugins switched off on this device ("id|origin", and "demo" for Open Films): kept, but never asked. */
    var disabled by mutableStateOf(
        (Json.parse(prefs.getString(DisabledPluginsKey)) as? List<*>).orEmpty().filterIsInstance<String>().take(64).toSet()
    )
        private set

    private fun keyOf(plugin: StorePlugin) = plugin.id + "|" + plugin.origin
    fun isEnabled(plugin: StorePlugin) = keyOf(plugin) !in disabled
    val demoEnabled get() = demoInstalled && "demo" !in disabled

    fun setEnabled(plugin: StorePlugin, enabled: Boolean) = setDisabled(keyOf(plugin), !enabled)
    fun setDemoEnabled(enabled: Boolean) = setDisabled("demo", !enabled)

    private fun setDisabled(key: String, off: Boolean): Boolean {
        val next = if (off) disabled + key else disabled - key
        if (next == disabled) return true
        if (!prefs.putString(DisabledPluginsKey, JsonOut.write(next.toList()))) return false
        disabled = next
        return true
    }

    /** Installed plugins AuraBox may ask now: switched on, and local ones only while the developer switch is on. */
    private val usable get() = plugins.filter { isEnabled(it) && (!it.local || AuraStoreDeveloper.localPlugins) }

    fun active(id: String) = usable.any { it.id == id }

    val pages get() = usable.flatMap { it.pages }.distinctBy { it.key }.sortedBy { it.order }

    fun setLocal(enabled: Boolean): Boolean {
        if (!prefs.putBoolean("local-plugins", enabled)) return false
        localPlugins = enabled
        AuraStoreDeveloper.localPlugins = enabled
        return true
    }

    suspend fun loadSettings(plugin: StorePlugin): PluginSettings? {
        if (plugin.id == "no.aura.streams") {
            return AuraStreamsProfileSettings(prefs).load()
        }
        if (plugin.id == "no.aura.iptv") {
            return AuraIptvProfileSettings(prefs).load()
        }
        val url = plugin.settingsUrl ?: return null
        val stored = prefs.getString(settingsKey(plugin))
        val settings = stored?.let { fetchStoredSettings(url, it) }
        return settings ?: parsePluginSettings(parseStoreJson(settingsCall("GET", url, null)).obj())
    }

    /** Sends changed values; returns the plugin's new settings, or the plugin's own error text. */
    suspend fun saveSettings(plugin: StorePlugin, values: Map<String, Any?>): Pair<PluginSettings?, String?> {
        if (plugin.id == "no.aura.streams") {
            return AuraStreamsProfileSettings(prefs).save(values)
        }
        if (plugin.id == "no.aura.iptv") {
            return AuraIptvProfileSettings(prefs).save(values) to null
        }
        val url = plugin.settingsUrl ?: return null to null
        val answer = parseStoreJson(settingsCall("PUT", url, JsonOut.write(mapOf("values" to values)))).obj()
            ?: return null to null
        if (answer["ok"] != true) return null to (answer["error"] as? String)?.take(300)
        val next = parsePluginSettings(answer["settings"].obj()) ?: return null to null
        val previous = parseStoreJson(prefs.getString(settingsKey(plugin))).obj().orEmpty()
        val acceptedIds = next.sections.flatMap { it.fields }.map { it.id }.toSet()
        val synced = (previous + values).filter { (key, value) ->
            key in acceptedIds && (value == null || value is Boolean || value is String && value.length <= 8192)
        }
        prefs.putString(settingsKey(plugin), JsonOut.write(synced))
        return next to null
    }



    fun supports(titleKey: String): Boolean {
        val ref = TitleRef.parse(titleKey) ?: return false
        val type = if (ref.type == MediaType.MOVIE) "movie" else "episode"
        return (demoEnabled && type == "movie" && ref.id == 10378) || usable.any { type in it.types }
    }

    suspend fun preview(url: String, json: String? = null): StorePlugin? {
        val clean = url.trim()
        val address = if (clean.startsWith("stremio://", ignoreCase = true)) "https://" + clean.substring(10) else clean
        val endpoint = storeUrl(address) ?: return null
        if (json != null) return parse(endpoint.toString(), json)
        fetch(endpoint.toString())?.let { parse(endpoint.toString(), it) }?.let { return it }
        if (endpoint.pathSegments.lastOrNull()?.endsWith(".json", ignoreCase = true) == true) return null
        val candidate = endpoint.newBuilder().encodedPath(endpoint.encodedPath.trimEnd('/') + "/manifest.json").build()
        return fetch(candidate.toString())?.let { parse(candidate.toString(), it) }
    }

    private fun settingsKey(plugin: StorePlugin) = "remote-settings.${plugin.id}|${plugin.origin}"

    private suspend fun fetchStoredSettings(url: String, stored: String): PluginSettings? {
        val values = parseStoreJson(stored).obj() ?: return null
        val result = parseStoreJson(settingsCall("PUT", url, JsonOut.write(mapOf("values" to values)))).obj()
        return if (result?.get("ok") == true) parsePluginSettings(result["settings"].obj()) else null
    }

    suspend fun fetchCatalog(url: String, defaultBadge: String): List<CatalogPluginItem>? {
        val body = fetch(url) ?: return null
        val root = parseStoreJson(body).obj() ?: return null
        val list = root["catalog"] as? List<*> ?: return null
        return list.mapNotNull { item ->
            val row = item.obj() ?: return@mapNotNull null
            val id = row.text("id", 120) ?: return@mapNotNull null
            val name = row.text("name", 80) ?: return@mapNotNull null
            val publisher = row.text("publisher", 80) ?: "Aura"
            val description = row.text("description", 400) ?: ""
            val manifestUrl = row.text("manifestUrl", 240) ?: return@mapNotNull null
            val badge = row.text("badge", 40) ?: defaultBadge
            CatalogPluginItem(id, name, publisher, description, manifestUrl, badge)
        }
    }

    fun setDemo(enabled: Boolean): Boolean {
        if (enabled && !demoInstalled && count >= MaxInstalledPlugins) return false
        if (!prefs.putBoolean("open-films", enabled)) return false
        demoInstalled = enabled
        if (!enabled) setDisabled("demo", false)
        return true
    }

    fun install(plugin: StorePlugin): Boolean {
        if (plugin.id == StoreDemo.id) return false
        val existing = plugins.indexOfFirst { it.id == plugin.id && it.origin == plugin.origin }
        if (existing == -1) return count < MaxInstalledPlugins && save(plugins + plugin)
        return save(plugins.toMutableList().apply { set(existing, plugin) })
    }

    fun remove(plugin: StorePlugin): Boolean {
        if (!save(plugins.filterNot { it.id == plugin.id && it.origin == plugin.origin })) return false
        setDisabled(keyOf(plugin), false) // a later reinstall starts switched on
        return true
    }

    private fun save(items: List<StorePlugin>): Boolean {
        val blob = JsonOut.write(items.map { mapOf("url" to it.manifestUrl.toString(), "manifest" to it.document) })
        if (!prefs.putString("plugins", blob)) return false
        plugins = items
        return true
    }

    suspend fun sources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> = coroutineScope {
        val ref = TitleRef.parse(titleKey) ?: return@coroutineScope emptyList()
        val demo = if (demoEnabled && ref.type == MediaType.MOVIE && ref.id == 10378) {
            listOf(AuraStoreSource("Big Buck Bunny", StoreDemo.name, 0, relay(StoreDemo.video)))
        } else emptyList()

        val auraStreamsInstalled = usable.any { it.id == "no.aura.streams" }
        val auraStreamsDeferred = if (auraStreamsInstalled) {
            async { resolveAuraStreamsSources(ref, imdb, season, episode) }
        } else null

        val imports = usable.filterNot { it.id == "no.aura.streams" }.mapNotNull { plugin ->
            plugin.request(ref, imdb, season, episode)?.let { request -> async { pluginSources(plugin, request) } }
        }
        val external = imports.awaitAll().flatten()
        val internal = auraStreamsDeferred?.await().orEmpty()
        demo + internal + external
    }

    private suspend fun resolveAuraStreamsSources(ref: TitleRef, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> {
        val isMovie = ref.type == MediaType.MOVIE
        if (!isMovie && (season == null || episode == null)) return emptyList()
        val req = no.aura.plugins.aurastreams.StreamRequest(
            type = if (isMovie) no.aura.plugins.aurastreams.StreamRequestType.MOVIE else no.aura.plugins.aurastreams.StreamRequestType.SERIES,
            imdbId = imdb,
            tmdbId = ref.id.toString(),
            season = if (isMovie) null else season,
            episode = if (isMovie) null else episode,
        )
        val debridKeys = mutableListOf<no.aura.plugins.aurastreams.DebridAccountConfig>()
        listOf("torbox", "realdebrid", "alldebrid", "premiumize").forEach { id ->
            val key = prefs.getString("aurastreams.key.$id")?.trim()
            if (!key.isNullOrBlank()) {
                debridKeys.add(no.aura.plugins.aurastreams.DebridAccountConfig(id, id.replaceFirstChar(Char::titlecase), key, true))
            }
        }
        val providers = mutableListOf<no.aura.plugins.aurastreams.StreamProviderConfig>()
        val debridPrefix = debridKeys.firstOrNull()?.let { "${it.providerId}=${it.apiKey}" } ?: ""
        if (prefs.getBoolean("aurastreams.source.torrentio", true)) {
            val tUrl = if (debridPrefix.isNotEmpty()) "https://torrentio.strem.fun/$debridPrefix/manifest.json" else "https://torrentio.strem.fun/manifest.json"
            providers.add(no.aura.plugins.aurastreams.StreamProviderConfig("torrentio", "Torrentio", tUrl, true))
        }
        if (prefs.getBoolean("aurastreams.source.comet", true)) {
            providers.add(no.aura.plugins.aurastreams.StreamProviderConfig("comet", "Comet", "https://comet.elfhosted.com/manifest.json", true))
        }
        if (prefs.getBoolean("aurastreams.source.mediafusion", false)) {
            providers.add(no.aura.plugins.aurastreams.StreamProviderConfig("mediafusion", "MediaFusion", "https://mediafusion.elfhosted.com/manifest.json", true))
        }
        val cachedOnly = prefs.getBoolean("aurastreams.cachedOnly", true)
        val samsungFix = prefs.getBoolean("aurastreams.samsungFix", true)
        val res = no.aura.plugins.aurastreams.StreamResolution.detect(prefs.getString("aurastreams.maxResolution") ?: "2160p")

        val cfg = no.aura.plugins.aurastreams.AuraStreamsConfig(
            providers = providers,
            debridAccounts = debridKeys,
            cachedFirst = cachedOnly,
            preferredResolution = res,
            preferHdr10OnSamsung = samsungFix,
            timeoutSeconds = 7
        )
        val repo = no.aura.plugins.aurastreams.AuraStreamsRepository(
            storage = no.aura.plugins.aurastreams.InMemoryAuraStreamsStorage(cfg)
        )
        val streams = repo.resolveStreams(req).getOrNull().orEmpty()
        return streams.map { source ->
            val label = (if (source.isCached) "⚡ " else "") + source.title
            AuraStoreSource(label, "AuraStreams", source.resolution.height, stremioRelay(source.url))
        }
    }

    private suspend fun pluginSources(plugin: StorePlugin, request: String): List<AuraStoreSource> {
        val rows = parseStoreJson(fetch(request)).obj()?.get("streams") as? List<*> ?: return emptyList()
        val seen = mutableSetOf<String>()
        return rows.take(12).mapNotNull { item ->
            val row = item.obj() ?: return@mapNotNull null
            val url = (row["url"] as? String)?.let(::storeUrl) ?: return@mapNotNull null
            if (plugin.usesStremio) {
                val headers = row["behaviorHints"].obj()?.get("proxyHeaders").obj()
                if (!headers.isNullOrEmpty() || !seen.add(url.toString())) return@mapNotNull null
                val label = listOfNotNull(row["title"] as? String, row["name"] as? String)
                    .asSequence().flatMap { it.lineSequence() }.map(String::trim)
                    .firstOrNull { it.isNotBlank() && it.none(Char::isISOControl) }?.take(120) ?: plugin.name
                return@mapNotNull AuraStoreSource(label, plugin.name, 0, stremioRelay(url.toString()))
            }
            if (row["contentType"] != "video/mp4" || url.origin() !in plugin.mediaOrigins) return@mapNotNull null
            val id = row.text("id", 100) ?: return@mapNotNull null
            val label = row.text("label", 120) ?: return@mapNotNull null
            if (!seen.add(id)) return@mapNotNull null
            val height = (row["height"] as? Double)?.takeIf { it in 1.0..4320.0 }?.toInt() ?: 0
            AuraStoreSource(label, plugin.name, height, relay(url.toString()))
        }
    }

    private fun parse(url: String, document: String, local: Boolean = AuraStoreDeveloper.localPlugins): StorePlugin? {
        val manifest = storeUrl(url, local) ?: return null
        val root = document.takeIf { it.length <= MAX_MANIFEST }?.let(::parseStoreJson).obj() ?: return null
        if ("schemaVersion" !in root) return parseStremio(manifest, root, document)
        if (root["schemaVersion"] != 1.0) return null
        val id = root.text("id", 120)?.takeIf(pluginId::matches) ?: return null
        val version = root.text("version", 50)?.takeIf(pluginVersion::matches) ?: return null
        val name = root.text("name", 80) ?: return null
        val publisher = root.text("publisher", 80) ?: return null
        val description = root.text("description", 400) ?: return null
        val caps = root["capabilities"].obj() ?: return null
        val pages = validatedPages(manifest, root, id) ?: return null
        val settings = caps["settings"].obj()?.let(::pluginPath)
        val streams = caps["streams"].obj()
        if (streams == null) {
            if ("streams" in caps || pages.isEmpty()) return null
            return StorePlugin(id, name, publisher, description, version, manifest, "", emptySet(), emptySet(),
                emptySet(), document, settingsPath = settings, pages = pages)
        }
        val path = pluginPath(streams) ?: return null
        val types = strings(streams["mediaTypes"], 3)?.takeIf { it.all { type -> type in setOf("movie", "episode", "tv") } } ?: return null
        val namespaces = if (types == setOf("tv")) emptySet() else
            strings(streams["idNamespaces"], 2)?.takeIf { it.all { ns -> ns == "tmdb" || ns == "imdb" } } ?: return null
        val origins = if (types == setOf("tv") && streams["mediaOrigins"] == emptyList<Any>()) emptySet() else
            strings(streams["mediaOrigins"], 6)?.map { value ->
                val origin = storeUrl(value, local)?.takeIf { it.encodedPath == "/" && it.query == null } ?: return null
                origin.origin()
            }?.toSet() ?: return null
        return StorePlugin(id, name, publisher, description, version, manifest, path, types, namespaces, origins,
            document, settingsPath = settings, pages = pages)
    }

    private fun validatedPages(manifest: HttpUrl, root: Map<String, Any?>, id: String): List<AuraPluginPage>? {
        val official = storeUrl(AuraIptvUrl)!!
        if (id == AuraIptvId && manifest != official) return null
        val base = manifest.newBuilder().removePathSegment(manifest.pathSize - 1).query(null).build().toString().trimEnd('/')
        return manifestPages(root, manifest.origin(), id, base)
    }

    private fun parseStremio(manifest: HttpUrl, root: Map<String, Any?>, document: String): StorePlugin? {
        val id = root.text("id", 120)?.takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*")) } ?: return null
        val name = root.text("name", 80) ?: return null
        val version = root.text("version", 50)?.takeIf(pluginVersion::matches) ?: return null
        val pages = validatedPages(manifest, root, id) ?: return null
        val resources = (root["resources"] as? List<*>).orEmpty()
        val declaredTypes = (root["types"] as? List<*>).orEmpty().filterIsInstance<String>()
        val globalPrefixes = root["idPrefixes"] as? List<*>
        val supported = mutableMapOf<String, Set<String>>()
        for (resource in resources) {
            val descriptor = resource.obj()
            if (resource != "stream" && descriptor?.get("name") != "stream") continue
            val prefixes = (descriptor?.get("idPrefixes") as? List<*>) ?: globalPrefixes
            val namespaces = buildSet {
                if (prefixes.isNullOrEmpty() || "tt" in prefixes) add("imdb")
                if (prefixes?.any { it == "tmdb" || it == "tmdb:" } == true) add("tmdb")
            }
            val types = (descriptor?.get("types") as? List<*>)?.filterIsInstance<String>() ?: declaredTypes
            for (type in types) {
                val normalized = when (type) {
                    "movie" -> "movie"
                    "series" -> "episode"
                    "tv", "channel" -> "tv"
                    else -> continue
                }
                if (normalized == "tv" || namespaces.isNotEmpty()) {
                    supported[normalized] = supported[normalized].orEmpty() + namespaces
                }
            }
        }
        if (supported.isEmpty() && pages.isEmpty()) return null
        return StorePlugin(id, name, root.text("publisher", 80) ?: manifest.host, root.text("description", 400) ?: "",
            version, manifest, "", supported.keys, supported.values.flatten().toSet(), emptySet(), document,
            usesStremio = true, settingsPath = root["aura"].obj()?.get("settings").obj()?.let(::pluginPath),
            pages = pages, streamNamespaces = supported)
    }

    private fun pluginPath(block: Map<String, Any?>): String? =
        block.text("path", 180)?.takeIf { endpointPath.matches(it) && it.split('/').none { part -> part == "." || part == ".." } }

    private fun strings(raw: Any?, limit: Int): Set<String>? =
        (raw as? List<*>)?.takeIf { it.size in 1..limit }?.map { it as? String ?: return null }?.toSet()

    private fun Map<String, Any?>.text(key: String, max: Int): String? =
        (get(key) as? String)?.trim()?.takeIf { it.length in 1..max && it.none(Char::isISOControl) }
}

private fun parseStoreJson(body: String?): Any? = try { Json.parse(body) } catch (_: IllegalArgumentException) { null }

internal data class CatalogPluginItem(
    val id: String,
    val name: String,
    val publisher: String,
    val description: String,
    val manifestUrl: String,
    val badge: String = "Offisiell",
    val bundledManifest: String? = null,
)
