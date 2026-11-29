package no.aura.plugins.iptv

object M3uParser {
    private val tvgIdRegex = Regex("""tvg-id=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val tvgNameRegex = Regex("""tvg-name=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val tvgLogoRegex = Regex("""tvg-logo=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val groupTitleRegex = Regex("""group-title=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val tvgChnoRegex = Regex("""tvg-chno=["']([^"']*)["']""", RegexOption.IGNORE_CASE)

    fun parse(content: String): List<IptvChannel> {
        val channels = mutableListOf<IptvChannel>()
        var currentTvgId: String? = null
        var currentTvgLogo: String? = null
        var currentGroup = "Generelt"
        var currentName: String? = null
        var currentNumber = 0
        var idIndex = 1

        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEach

            if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                currentTvgId = tvgIdRegex.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                currentTvgLogo = tvgLogoRegex.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                currentGroup = groupTitleRegex.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() } ?: "Generelt"
                currentNumber = tvgChnoRegex.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0

                val commaIndex = line.lastIndexOf(',')
                val titleFromTvgName = tvgNameRegex.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }
                currentName = if (commaIndex != -1 && commaIndex + 1 < line.length) {
                    line.substring(commaIndex + 1).trim()
                } else {
                    titleFromTvgName ?: "Kanal $idIndex"
                }
            } else if (!line.startsWith("#") && (line.startsWith("http://") || line.startsWith("https://") || line.startsWith("rtmp://"))) {
                val name = currentName ?: "Kanal $idIndex"
                val id = currentTvgId ?: "ch_$idIndex"
                channels.add(
                    IptvChannel(
                        id = id,
                        name = name,
                        logoUrl = currentTvgLogo,
                        streamUrl = line,
                        group = currentGroup,
                        tvgId = currentTvgId,
                        channelNumber = currentNumber.takeIf { it > 0 } ?: idIndex
                    )
                )
                idIndex++
                currentTvgId = null
                currentTvgLogo = null
                currentGroup = "Generelt"
                currentName = null
                currentNumber = 0
            }
        }
        return channels
    }
}
