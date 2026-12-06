package no.aura.box.jvm

import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.network.selector.SelectorManager
import io.ktor.network.sockets.Datagram
import io.ktor.network.sockets.InetSocketAddress
import io.ktor.network.sockets.ServerSocket
import io.ktor.network.sockets.Socket
import io.ktor.network.sockets.aSocket
import io.ktor.network.sockets.openReadChannel
import io.ktor.network.sockets.openWriteChannel
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.copyTo
import io.ktor.utils.io.readUTF8Line
import io.ktor.utils.io.writeStringUtf8
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import no.aura.compat.ConcurrentHashMap
import no.aura.compat.Http
import no.aura.compat.hex
import no.aura.compat.secureRandomBytes
import no.aura.compat.synchronized

private val selector by lazy { SelectorManager(Dispatchers.IO) }

internal actual suspend fun lanBroadcastProbe(payload: ByteArray, port: Int, windowMs: Long): List<Pair<String, String>> {
    val out = mutableListOf<Pair<String, String>>()
    val ds = try { aSocket(selector).udp().bind(InetSocketAddress("0.0.0.0", 0)) { broadcast = true } } catch (e: Exception) { return out }
    try {
        listOf("255.255.255.255").forEach { target ->
            runCatching { ds.send(Datagram(Buffer().apply { write(payload) }, InetSocketAddress(target, port))) }
        }
        withTimeoutOrNull(windowMs) {
            while (isActive) {
                val dg = ds.receive()
                val host = (dg.address as? InetSocketAddress)?.hostname ?: continue
                out += dg.packet.readByteArray().decodeToString() to host
            }
        }
    } catch (e: Exception) {
        // broadcast not allowed (iPadOS needs the multicast entitlement) or no network: the address can be typed instead
    } finally { ds.close() }
    return out
}

/** The JVM StreamProxy's loopback relay on ktor-network + the shared Ktor client (NSURLSession). */
internal actual class StreamProxy actual constructor() {
    private class Target(val url: String, val headers: Map<String, String>)
    private val targets = ConcurrentHashMap<String, Target>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var server: ServerSocket? = null
    private var port = 0

    private fun start(): Int = synchronized(this) {
        if (server != null) return@synchronized port
        val s = runBlocking { aSocket(selector).tcp().bind("127.0.0.1", 0) }
        server = s
        port = (s.localAddress as InetSocketAddress).port
        scope.launch {
            while (isActive) {
                val socket = try { s.accept() } catch (e: Exception) { break }
                launch { handle(socket) }
            }
        }
        port
    }

    actual fun serve(url: String, headers: Map<String, String>): String {
        if (targets.size > 4000) targets.keys.take(1000).forEach { targets.remove(it) }
        val id = secureRandomBytes(24).hex()
        targets[id] = Target(url, headers)
        return "http://127.0.0.1:${start()}/$id"
    }

    private suspend fun handle(socket: Socket) {
        try {
            val remote = (socket.remoteAddress as? InetSocketAddress)?.hostname
            if (remote != "127.0.0.1" && remote != "::1" && remote != "localhost") return
            val input = socket.openReadChannel()
            val out = socket.openWriteChannel(autoFlush = false)
            val request = withTimeout(30_000) { input.readUTF8Line(8192) } ?: return
            val parts = request.split(' ')
            val method = parts.getOrNull(0) ?: return
            val target = targets[parts.getOrNull(1)?.trimStart('/') ?: ""]
            var range: String? = null
            while (true) {
                val line = withTimeout(30_000) { input.readUTF8Line(8192) } ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
            }
            if (target == null || method !in setOf("GET", "HEAD")) {
                out.writeStringUtf8("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"); out.flush(); return
            }
            Http.client.prepareRequest(target.url) {
                this.method = HttpMethod.parse(method)
                timeout { connectTimeoutMillis = 8_000; socketTimeoutMillis = 30_000; requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
                target.headers.forEach { (k, v) -> header(k, v) }
                range?.let { header("Range", it) }
            }.execute { r ->
                val sb = StringBuilder("HTTP/1.1 ${r.status.value} ${r.status.description}\r\n")
                for (h in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) r.headers[h]?.let { sb.append("$h: $it\r\n") }
                sb.append("Connection: close\r\n\r\n")
                out.writeStringUtf8(sb.toString())
                if (method == "GET" && r.status.value in 200..299) r.bodyAsChannel().copyTo(out)
                out.flush()
            }
        } catch (e: Exception) {
            // the player closed the connection or the server stopped answering
        } finally {
            runCatching { socket.close() }
        }
    }
}

internal actual fun createGuardTransport(
    env: JvmEnv,
    vault: no.aura.connect.storage.SecureStorage,
): no.aura.corelink.CoreGuardTransport? = null
