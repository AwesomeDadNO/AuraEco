package com.aura.amp

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * AuraPlay v2: lets the TV stream a *local* song from this phone while it is being cast.
 *
 * Each offer is one file, one random 256-bit token, one allowed client address (the TV that asked over the paired,
 * encrypted AuraConnect session) and a limited lifetime. Nothing else on the phone is reachable; every other request
 * gets 404. HTTP Range is supported so the TV can seek. The server stops when casting ends.
 */
class AuraPlayMediaServer {
    private data class Offer(val file: File, val clientHost: String, val expiresAt: Long)

    private val offers = ConcurrentHashMap<String, Offer>()
    private val workers = Executors.newFixedThreadPool(6) { r -> Thread(r, "auraplay-media").apply { isDaemon = true } }
    private val random = SecureRandom()
    @Volatile private var server: ServerSocket? = null

    /** A link for [file] that only [clientHost] may open, valid for [ttlMs]. Null if the server can't start. */
    @Synchronized
    fun offer(file: File, clientHost: String, ttlMs: Long = 6 * 60 * 60_000L): String? {
        val localHost = localAddressToward(clientHost) ?: return null
        val socket = server ?: start() ?: return null
        val token = ByteArray(32).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        offers.entries.removeAll { it.value.expiresAt < now }
        offers[token] = Offer(file, clientHost, now + ttlMs)
        return "http://$localHost:${socket.localPort}/auraplay/$token"
    }

    @Synchronized
    fun stop() {
        offers.clear()
        runCatching { server?.close() }
        server = null
    }

    private fun start(): ServerSocket? = runCatching {
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(0), 16)
        }
    }.getOrNull()?.also { socket ->
        server = socket
        Thread({
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                workers.execute { runCatching { client.use(::handle) } }
            }
        }, "auraplay-media-accept").apply { isDaemon = true }.start()
    }

    private fun handle(client: Socket) {
        client.soTimeout = 20_000
        val input = client.getInputStream()
        val out = client.getOutputStream()
        val requestLine = readLine(input) ?: return
        val headers = mutableMapOf<String, String>()
        while (true) {
            val line = readLine(input) ?: return
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon > 0 && headers.size < 64) headers[line.substring(0, colon).trim().lowercase(Locale.ROOT)] = line.substring(colon + 1).trim()
        }
        val parts = requestLine.split(' ')
        val method = parts.getOrNull(0).orEmpty()
        val path = parts.getOrNull(1).orEmpty()
        val token = path.removePrefix("/auraplay/").takeIf { path.startsWith("/auraplay/") && it.matches(Regex("[0-9a-f]{64}")) }
        val offer = token?.let { offers[it] }
        val clientHost = client.inetAddress?.hostAddress.orEmpty()
        if (method !in setOf("GET", "HEAD") || offer == null || offer.expiresAt < System.currentTimeMillis() ||
            offer.clientHost != clientHost || !offer.file.isFile) {
            respond(out, "404 Not Found", emptyMap())
            return
        }

        val length = offer.file.length()
        val range = headers["range"]?.let { parseRange(it, length) }
        if (headers.containsKey("range") && range == null) {
            respond(out, "416 Range Not Satisfiable", mapOf("Content-Range" to "bytes */$length"))
            return
        }
        val start = range?.first ?: 0L
        val end = range?.second ?: (length - 1)
        val count = (end - start + 1).coerceAtLeast(0)
        val common = mapOf(
            "Content-Type" to mimeType(offer.file),
            "Accept-Ranges" to "bytes",
            "Content-Length" to count.toString(),
            "Cache-Control" to "no-store",
        )
        if (range != null) respond(out, "206 Partial Content", common + ("Content-Range" to "bytes $start-$end/$length"))
        else respond(out, "200 OK", common)
        if (method == "HEAD") return

        RandomAccessFile(offer.file, "r").use { raf ->
            raf.seek(start)
            val buffer = ByteArray(64 * 1024)
            var remaining = count
            while (remaining > 0) {
                val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                if (read <= 0) break
                out.write(buffer, 0, read)
                remaining -= read
            }
        }
        out.flush()
    }

    /** "bytes=a-b", "bytes=a-" or "bytes=-n" → inclusive (start, end), or null if unsatisfiable. */
    private fun parseRange(value: String, length: Long): Pair<Long, Long>? {
        val m = Regex("""^bytes=(\d*)-(\d*)$""").find(value.trim()) ?: return null
        val (a, b) = m.destructured
        if (length <= 0) return null
        return when {
            a.isEmpty() && b.isEmpty() -> null
            a.isEmpty() -> { val n = b.toLongOrNull() ?: return null; (length - n).coerceAtLeast(0) to length - 1 }
            else -> {
                val s = a.toLongOrNull() ?: return null
                val e = b.toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)
                if (s >= length || e < s) null else s to e
            }
        }
    }

    private fun respond(out: OutputStream, status: String, headers: Map<String, String>) {
        val text = buildString {
            append("HTTP/1.1 ").append(status).append("\r\n")
            headers.forEach { (k, v) -> append(k).append(": ").append(v).append("\r\n") }
            if (!headers.containsKey("Content-Length")) append("Content-Length: 0\r\n")
            append("Connection: close\r\n\r\n")
        }
        out.write(text.toByteArray(Charsets.ISO_8859_1))
        out.flush()
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val c = input.read()
            if (c == -1) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }

    private fun mimeType(file: File) = when (file.extension.lowercase(Locale.ROOT)) {
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "wav" -> "audio/wav"
        else -> "application/octet-stream"
    }

    /** This phone's IPv4 address on the interface that routes to [host] (no packets are sent). */
    private fun localAddressToward(host: String): String? = runCatching {
        DatagramSocket().use { s ->
            s.connect(InetAddress.getByName(host), 9)
            (s.localAddress as? Inet4Address)?.hostAddress?.takeIf { it != "0.0.0.0" }
        }
    }.getOrNull()
}
