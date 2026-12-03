package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Self-signed AuraCore keys, scoped to the HTTPS host and port they were paired with. */
object AuraTrust {
    private data class Endpoint(val host: String, val port: Int)
    private val pins = MutableStateFlow<Map<Endpoint, String>>(emptyMap())

    val supported: Boolean get() = platformCanPin
    val mediaOverTls: Boolean get() = platformMediaOverTls

    fun setPin(base: String, pin: String?) {
        val url = runCatching { Url(base) }.getOrNull()?.takeIf { it.protocol == URLProtocol.HTTPS } ?: return
        val endpoint = Endpoint(hostKey(url.host), url.port)
        pins.update { if (pin == null) it - endpoint else it + (endpoint to pin) }
        if (pin != null) installPlatformTrust()
    }

    internal fun pin(host: String?, port: Int): String? =
        host?.let { pins.value[Endpoint(hostKey(it), port)] }

    private fun hostKey(host: String) = host.trim('[', ']').lowercase()
}

internal expect val platformCanPin: Boolean
internal expect val platformMediaOverTls: Boolean

/** Makes the platform's own HTTPS code (HttpURLConnection, used by players and older code) accept the pinned key for its HTTPS address. */
internal expect fun installPlatformTrust()

/** A Ktor client whose HTTPS also trusts the paired AuraCore keys. */
expect fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit = {}): HttpClient
