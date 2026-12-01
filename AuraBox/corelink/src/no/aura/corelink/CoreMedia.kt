package no.aura.corelink

internal enum class CoreMediaKind(val path: String, val title: String) {
    Movies("movies", "Movies"), Shows("shows", "TV Shows"),
    HomeVideos("home-videos", "Home videos"), MusicVideos("music-videos", "Music videos"),
}

internal data class CoreMediaItem(
    val id: String, val title: String, val kind: CoreMediaKind, val year: Int?, val tmdbId: Int?,
    val artwork: String?, val overview: String, val summary: String,
)

internal data class CoreMediaFile(
    val title: String, val url: String, val quality: String, val height: Int,
    val season: Int? = null, val episode: Int? = null, val episodeEnd: Int? = null,
)

internal data class CoreMediaPage(val items: List<CoreMediaItem>, val total: Int)

internal class CoreMedia(private val client: AuraCoreClient) {
    suspend fun list(kind: CoreMediaKind, offset: Int, limit: Int): CoreResult =
        client.mediaRequest("/${kind.path}?offset=$offset&limit=$limit&sort=added")

    fun page(result: CoreResult.Ok, kind: CoreMediaKind): CoreMediaPage {
        val items = rows(result.data["items"]).mapNotNull { item(it, kind) }
        return CoreMediaPage(items, result.data.number("total") ?: items.size)
    }

    suspend fun search(query: String, kind: CoreMediaKind): List<CoreMediaItem> {
        val result = client.mediaSearch(query) as? CoreResult.Ok ?: return emptyList()
        val rows = when (kind) {
            CoreMediaKind.Movies -> rows(result.data["movies"])
            CoreMediaKind.Shows -> rows(result.data["shows"])
            else -> rows(result.data["clips"]).filter { clip ->
                clip["kind"] == if (kind == CoreMediaKind.HomeVideos) "home" else "music_video"
            }
        }
        return rows.mapNotNull { item(it, kind) }
    }

    suspend fun match(title: String, id: Int, series: Boolean): CoreMediaItem? {
        val kind = if (series) CoreMediaKind.Shows else CoreMediaKind.Movies
        return search(title, kind).firstOrNull { it.tmdbId == id }
    }

    suspend fun files(item: CoreMediaItem, includeExtras: Boolean = false): List<CoreMediaFile>? {
        val path = when (item.kind) {
            CoreMediaKind.Movies -> "/movies/"
            CoreMediaKind.Shows -> "/shows/"
            else -> "/files/"
        }
        val result = client.mediaRequest(path + item.id) as? CoreResult.Ok ?: return null
        return when (item.kind) {
            CoreMediaKind.Movies -> (rows(result.data["files"]) + if (includeExtras) rows(result.data["extras"]) else emptyList()).mapNotNull(::file)
            CoreMediaKind.Shows -> rows(result.data["seasons"]).flatMap { rows(it["episodes"]) }.mapNotNull(::file)
            else -> listOfNotNull(file(result.data))
        }
    }

    private fun item(row: Map<*, *>, kind: CoreMediaKind): CoreMediaItem? {
        val id = row.text("id").takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,120}")) } ?: return null
        val title = row.text("title").takeIf { it.isNotEmpty() } ?: return null
        return CoreMediaItem(id, title, kind, row.number("year"), row.number("tmdb_id"),
            client.mediaUrl(row["poster_url"], "image"), row.text("overview"),
            if (kind == CoreMediaKind.Shows) row.number("episode_count")?.let { "$it" }.orEmpty()
            else row.text("quality").ifEmpty { row.text("artist") })
    }

    private fun file(row: Map<*, *>): CoreMediaFile? {
        val url = client.mediaUrl(row["stream_url"], "stream") ?: return null
        return CoreMediaFile(row.text("title"), url, row.text("quality"), row.number("height") ?: 0,
            row.number("season"), row.number("episode"), row.number("episode_end"))
    }

    private fun rows(value: Any?) = (value as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()
    private fun Map<*, *>.number(key: String) = (get(key) as? Number)?.toInt()
    private fun Map<*, *>.text(key: String) = (get(key) as? String).orEmpty().take(2000)
}

internal fun coreMediaPath(value: Any?, kind: String): String? {
    val path = value as? String ?: return null
    val resource = path.substringBefore('?')
    val prefix = "/api/v1/media/$kind/"
    if (!resource.startsWith(prefix) || resource.removePrefix(prefix).split('/').any { part ->
            !part.matches(Regex("[A-Za-z0-9_-]{1,120}"))
        }) return null
    return path.takeIf { it.length <= 4096 && it.none { ch -> ch.isWhitespace() || ch.isISOControl() || ch == '#' || ch == '\\' } }
}

