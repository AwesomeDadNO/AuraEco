package no.aura.box.jvm

import io.ktor.http.URLBuilder
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import io.ktor.http.takeFrom

// Only allow publicly routable unicast addresses in the public plugin transport.
internal fun publicStoreAddress(address: ByteArray): Boolean {
    if (address.size != 4 && address.size != 16) return false
    val bytes = address.map { it.toInt() and 255 }
    val (a, b, c) = bytes
    if (bytes.size == 4) return when {
        a == 0 || a == 10 || a == 127 || a >= 224 -> false
        a == 100 && b in 64..127 -> false
        a == 169 && b == 254 -> false
        a == 172 && b in 16..31 -> false
        a == 192 && (b == 168 || b == 0 && c in setOf(0, 2) || b == 88 && c == 99) -> false
        a == 198 && (b in 18..19 || b == 51 && c == 100) -> false
        a == 203 && b == 0 && c == 113 -> false
        else -> true
    }
    return a in 0x20..0x3f &&
        !(a == 0x20 && b == 0x01 && (c <= 1 || c == 0x0d && bytes[3] == 0xb8)) &&
        !(a == 0x20 && b == 0x02) && !(a == 0x3f && b == 0xff)
}

private val domainName = Regex("(?:[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?\\.)+[a-zA-Z]{2,63}")

internal fun publicPluginUrl(raw: String, acceptStremio: Boolean = false): Url? {
    val text = raw.trim().let {
        if (acceptStremio && it.startsWith("stremio://", ignoreCase = true)) "https://" + it.drop(10) else it
    }
    if (text.length > 8192 || !text.startsWith("https://", ignoreCase = true) ||
        text.any { it.isWhitespace() || it.isISOControl() || it == '\\' }) return null
    return runCatching { Url(text) }.getOrNull()?.takeIf {
        it.protocol == URLProtocol.HTTPS && it.user == null && it.password == null && it.fragment.isEmpty() &&
            it.port in 1..65535 && it.host.length <= 253 && domainName.matches(it.host) &&
            !it.host.endsWith(".localhost", true) && !it.host.endsWith(".local", true)
    }
}

internal fun publicPluginRedirect(url: Url, location: String): Url? {
    if (location.length > 8192 || location.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null
    val next = runCatching { URLBuilder(url).takeFrom(location).build().toString() }.getOrNull()
        ?.let { publicPluginUrl(it) } ?: return null
    return next.takeIf { it.host.equals(url.host, true) && it.port == url.port }
}
