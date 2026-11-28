package no.aura.box

data class AuraSyncResume(val refKey: String, val title: String, val season: Int?, val episode: Int?,
    val positionMs: Long, val fraction: Float, val updatedAtMs: Long)

data class AuraVideoSync(val saved: Set<String>, val liked: Set<String>, val resume: List<AuraSyncResume>)

private val mediaKey = Regex("""tmdb:(?:(movie|tv):)?([0-9]+)(?::s([0-9]+)e([0-9]+))?""")

fun parseAuraVideoSync(root: Map<String, Any?>): AuraVideoSync {
    fun rows(value: Any?) = (value as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
    fun key(id: Any?, type: Any?): String? {
        val match = mediaKey.matchEntire(id as? String ?: return null) ?: return null
        val kind = match.groupValues[1].ifEmpty { if (type == "movie") "movie" else "tv" }
        return "tmdb:$kind:${match.groupValues[2]}"
    }
    val saved = rows(root["watchlist"]).mapNotNull { key(it["media_id"], it["media_type"]) }.toSet()
    val liked = rows((root["likes"] as? Map<*, *>)?.get("media")).mapNotNull {
        key(it["entity_id"], it["media_type"])
    }.toSet()
    val resume = rows(root["continue_watching"]).mapNotNull { item ->
        val id = item["media_id"] as? String ?: return@mapNotNull null
        val ref = key(id, item["media_type"]) ?: return@mapNotNull null
        val match = mediaKey.matchEntire(id) ?: return@mapNotNull null
        val season = (item["season"] as? Number)?.toInt()?.takeIf { it > 0 } ?: match.groupValues[3].toIntOrNull()
        val episode = (item["episode"] as? Number)?.toInt()?.takeIf { it > 0 } ?: match.groupValues[4].toIntOrNull()
        val position = (item["position_ms"] as? Number)?.toLong() ?: return@mapNotNull null
        val duration = (item["duration_ms"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return@mapNotNull null
        if (ref.startsWith("tmdb:tv:") && (season == null || episode == null) || position < 0) return@mapNotNull null
        AuraSyncResume(ref, (item["title"] as? String).orEmpty(), season, episode, position,
            (position.toDouble() / duration).toFloat().coerceIn(0f, 1f),
            (item["updated_at_ms"] as? Number)?.toLong() ?: 0)
    }
    return AuraVideoSync(saved, liked, resume)
}
