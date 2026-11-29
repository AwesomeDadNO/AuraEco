package no.aura.plugins.iptv

import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.toInstant

object XmltvParser {
    private val progRegex = Regex("""<programme\s+([^>]+)>([\s\S]*?)</programme>""", RegexOption.IGNORE_CASE)
    private val attrChannel = Regex("""channel=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val attrStart = Regex("""start=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val attrStop = Regex("""stop=["']([^"']*)["']""", RegexOption.IGNORE_CASE)
    private val titleRegex = Regex("""<title[^>]*>([^<]+)</title>""", RegexOption.IGNORE_CASE)
    private val descRegex = Regex("""<desc[^>]*>([^<]+)</desc>""", RegexOption.IGNORE_CASE)

    fun parse(xmlContent: String): Map<String, List<IptvProgram>> {
        val map = mutableMapOf<String, MutableList<IptvProgram>>()
        val now = kotlin.time.Clock.System.now().epochSeconds

        progRegex.findAll(xmlContent).forEach { match ->
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]

            val channel = attrChannel.find(attrs)?.groupValues?.get(1)?.trim() ?: return@forEach
            val startRaw = attrStart.find(attrs)?.groupValues?.get(1)?.trim() ?: return@forEach
            val stopRaw = attrStop.find(attrs)?.groupValues?.get(1)?.trim() ?: return@forEach

            val startEpoch = parseXmltvTimestamp(startRaw) ?: return@forEach
            val stopEpoch = parseXmltvTimestamp(stopRaw) ?: return@forEach

            // Only keep programs within the last 2 hours to next 24 hours to conserve memory
            if (stopEpoch < now - 7200 || startEpoch > now + 86400) return@forEach

            val title = titleRegex.find(body)?.groupValues?.get(1)?.trim() ?: "Program"
            val desc = descRegex.find(body)?.groupValues?.get(1)?.trim()

            map.getOrPut(channel) { mutableListOf() }.add(
                IptvProgram(
                    title = title,
                    description = desc,
                    startEpochSec = startEpoch,
                    endEpochSec = stopEpoch
                )
            )
        }

        // Sort programs by start time
        return map.mapValues { (_, list) -> list.sortedBy { it.startEpochSec } }
    }

    private fun parseXmltvTimestamp(raw: String): Long? {
        val cleaned = raw.trim()
        if (cleaned.length < 14) return null
        val digits = cleaned.take(14)
        return try {
            val (year, month, day) = listOf(digits.take(4), digits.substring(4, 6), digits.substring(6, 8)).map(String::toInt)
            val (hour, minute, second) = digits.substring(8).chunked(2).map(String::toInt)
            val ldt = LocalDateTime(year, month, day, hour, minute, second)
            // Parse optional timezone e.g. +0100 or -0500
            val tzStr = cleaned.drop(14).trim().take(5)
            val offset = if (tzStr.length == 5 && (tzStr.startsWith("+") || tzStr.startsWith("-"))) {
                UtcOffset.parse(tzStr.take(3) + ":" + tzStr.takeLast(2))
            } else {
                UtcOffset.ZERO
            }
            ldt.toInstant(offset).epochSeconds
        } catch (_: Exception) {
            null
        }
    }
}
