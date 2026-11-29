package no.aura.plugins.aurastreams

import java.util.regex.Pattern

object AuraStreamsParser {

    private val SIZE_REGEX = Pattern.compile("([0-9]+(?:\\.[0-9]+)?)\\s*(GB|MB|GiB|MiB)", Pattern.CASE_INSENSITIVE)
    private val SEEDERS_REGEX = Pattern.compile("👤\\s*([0-9]+)|([0-9]+)\\s*seed(?:ers)?", Pattern.CASE_INSENSITIVE)
    private val AUDIO_REGEX = Pattern.compile("\\b(Atmos|TrueHD|DTS-HD(?:\\s*MA)?|DTS|E-?AC-?3|DD\\+?|AC3|AAC|FLAC|PCM|7\\.1|5\\.1)\\b", Pattern.CASE_INSENSITIVE)

    fun parseStreams(jsonMap: Map<String, Any?>, defaultIndexer: String = "AuraStreams"): List<StreamSource> {
        val streamsList = jsonMap["streams"] as? List<*>
            ?: jsonMap["results"] as? List<*>
            ?: jsonMap["sources"] as? List<*>
            ?: return emptyList()

        return streamsList.mapNotNull { item ->
            val obj = item as? Map<*, *> ?: return@mapNotNull null
            parseSingleStream(obj, defaultIndexer)
        }
    }

    private fun parseSingleStream(obj: Map<*, *>, defaultIndexer: String): StreamSource? {
        val url = (obj["url"] as? String)?.trim() ?: return null
        if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) {
            return null
        }

        val name = (obj["name"] as? String).orEmpty().replace('\n', ' ').trim()
        val title = (obj["title"] as? String).orEmpty().replace('\n', ' ').trim()
        val description = (obj["description"] as? String).orEmpty().replace('\n', ' ').trim()
        val fullText = "$name $title $description"

        val resolution = StreamResolution.detect(fullText)
        val hdrType = StreamHdrType.detect(fullText)

        val sizeBytes = extractSizeBytes(fullText)
        val seeders = extractSeeders(fullText)
        val audioCodec = extractAudioCodec(fullText)

        val isCached = isCachedStream(name, title, description, url)
        val debridProvider = detectDebridProvider(fullText, url)

        val displayTitle = when {
            title.isNotBlank() && name.isNotBlank() -> "$name · $title"
            title.isNotBlank() -> title
            name.isNotBlank() -> name
            else -> defaultIndexer
        }

        @Suppress("UNCHECKED_CAST")
        val behaviorHints = obj["behaviorHints"] as? Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val proxyHeaders = behaviorHints?.get("proxyHeaders") as? Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val requestHeaders = proxyHeaders?.get("request") as? Map<String, String> ?: emptyMap()

        return StreamSource(
            url = url,
            headers = requestHeaders,
            title = displayTitle,
            resolution = resolution,
            hdrType = hdrType,
            audioCodec = audioCodec,
            fileSizeBytes = sizeBytes,
            isCached = isCached,
            debridProvider = debridProvider,
            indexerName = defaultIndexer,
            seeders = seeders
        )
    }

    private fun isCachedStream(name: String, title: String, desc: String, url: String): Boolean {
        val t = "$name $title $desc".lowercase()
        return "[rd+]" in t || "[ad+]" in t || "[pm+]" in t || "[tb+]" in t ||
            "⚡" in t || "cached" in t || "instant" in t ||
            "debrid" in url.lowercase() || "torbox" in url.lowercase()
    }

    private fun detectDebridProvider(text: String, url: String): String? {
        val t = "$text $url".lowercase()
        return when {
            "realdebrid" in t || "real-debrid" in t || "[rd" in t -> "RealDebrid"
            "alldebrid" in t || "all-debrid" in t || "[ad" in t -> "AllDebrid"
            "premiumize" in t || "[pm" in t -> "Premiumize"
            "torbox" in t || "[tb" in t -> "TorBox"
            "debridlink" in t || "debrid-link" in t -> "DebridLink"
            "easydebrid" in t -> "EasyDebrid"
            else -> null
        }
    }

    private fun extractSizeBytes(text: String): Long? {
        val matcher = SIZE_REGEX.matcher(text)
        if (matcher.find()) {
            val num = matcher.group(1)?.toDoubleOrNull() ?: return null
            val unit = matcher.group(2)?.uppercase() ?: return null
            val multiplier = when (unit) {
                "GB", "GIB" -> 1024L * 1024L * 1024L
                "MB", "MIB" -> 1024L * 1024L
                else -> 1L
            }
            return (num * multiplier).toLong()
        }
        return null
    }

    private fun extractSeeders(text: String): Int? {
        val matcher = SEEDERS_REGEX.matcher(text)
        if (matcher.find()) {
            val s = matcher.group(1) ?: matcher.group(2)
            return s?.toIntOrNull()
        }
        return null
    }

    private fun extractAudioCodec(text: String): String? {
        val matcher = AUDIO_REGEX.matcher(text)
        return if (matcher.find()) matcher.group(1) else null
    }
}
