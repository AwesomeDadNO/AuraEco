@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package no.aura.box.jvm

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readRemaining
import kotlinx.cinterop.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import platform.posix.*

private const val MAX_PLUGIN_DOCUMENT = 65_536
private val resolverDispatcher = Dispatchers.IO.limitedParallelism(4)

private val client = HttpClient(CIO) {
    followRedirects = false
    expectSuccess = false
    engine {
        proxy = null
        dnsResolver = { host -> withContext(resolverDispatcher) { publicAddresses(host) } }
        requestTimeout = 7_000
        endpoint.connectTimeout = 4_000
        endpoint.socketTimeout = 5_000
    }
}

internal suspend fun iosStoreJson(endpoint: String): String? = withTimeoutOrNull(7_000) {
    var url = publicPluginUrl(endpoint) ?: return@withTimeoutOrNull null
    try {
        repeat(4) {
            val answer = client.prepareGet(url) {
                header(HttpHeaders.Accept, "application/json, text/plain")
            }.execute { response ->
                val status = response.status.value
                if (status in 200..299) {
                    val bytes = response.bodyAsChannel().readRemaining(MAX_PLUGIN_DOCUMENT.toLong() + 1).readByteArray()
                    null to bytes.takeIf { it.size <= MAX_PLUGIN_DOCUMENT }?.decodeToString(throwOnInvalidSequence = true)
                } else {
                    response.headers[HttpHeaders.Location].takeIf { status in setOf(301, 302, 303, 307, 308) } to null
                }
            }
            val location = answer.first ?: return@withTimeoutOrNull answer.second
            url = publicPluginRedirect(url, location) ?: return@withTimeoutOrNull null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        return@withTimeoutOrNull null
    }
    null
}

// CIO connects to this numeric address and retains the URL host for TLS and HTTP.
private fun publicAddresses(host: String): List<String> = memScoped {
    val hints = alloc<addrinfo>()
    memset(hints.ptr, 0, sizeOf<addrinfo>().convert())
    hints.ai_family = AF_UNSPEC
    hints.ai_socktype = SOCK_STREAM
    hints.ai_protocol = IPPROTO_TCP
    val result = alloc<CPointerVar<addrinfo>>()
    if (getaddrinfo(host, null, hints.ptr, result.ptr) != 0) return@memScoped emptyList()
    val start = result.value ?: return@memScoped emptyList()
    try {
        val addresses = mutableListOf<String>()
        val numeric = allocArray<ByteVar>(NI_MAXHOST)
        var current: CPointer<addrinfo>? = start
        while (current != null) {
            val row = current.pointed
            val address = row.ai_addr ?: return@memScoped emptyList()
            val bytes = when (row.ai_family) {
                AF_INET -> address.reinterpret<sockaddr_in>().pointed.sin_addr.ptr.reinterpret<ByteVar>().readBytes(4)
                AF_INET6 -> address.reinterpret<sockaddr_in6>().pointed.sin6_addr.ptr.reinterpret<ByteVar>().readBytes(16)
                else -> return@memScoped emptyList()
            }
            if (!publicStoreAddress(bytes)) return@memScoped emptyList()
            if (getnameinfo(address, row.ai_addrlen, numeric, NI_MAXHOST.convert(), null, 0u, NI_NUMERICHOST) != 0)
                return@memScoped emptyList()
            addresses += numeric.toKString()
            current = row.ai_next
        }
        addresses.distinct()
    } finally {
        freeaddrinfo(start)
    }
}
