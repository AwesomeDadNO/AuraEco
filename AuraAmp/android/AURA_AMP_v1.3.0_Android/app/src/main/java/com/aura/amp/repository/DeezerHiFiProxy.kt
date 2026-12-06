package com.aura.amp.repository

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Local loopback (`127.0.0.1`) HTTP Range-206 proxy that decrypts Deezer's 2048-byte Blowfish-CBC
 * striped HiFi / 320 kbps / 128 kbps CDN streams on-the-fly with full Range seeking so ExoPlayer
 * and DownloadManager receive genuine FLAC or 320 kbps audio matching the user's Settings choice.
 */
object DeezerHiFiProxy {
    private data class DeezerRoute(
        val cdnUrl: String,
        val blowfishKey: ByteArray,
        val contentType: String,
        val expiresAtMs: Long,
    )

    private data class GuardedRoute(val expiresAtMs: Long, val serve: (String, String?, OutputStream) -> Boolean)
    private val guardedRoutes = ConcurrentHashMap<String, GuardedRoute>()

    fun proxyGuardedStream(serve: (String, String?, OutputStream) -> Boolean): String? {
        val port = ensureStarted() ?: return null
        val now = System.currentTimeMillis()
        guardedRoutes.entries.removeIf { it.value.expiresAtMs <= now }
        if (guardedRoutes.size >= 8_000) return null
        val token = randomToken()
        guardedRoutes[token] = GuardedRoute(now + ROUTE_TTL_MS, serve)
        return "http://127.0.0.1:$port/stream/$token"
    }

    private val random = SecureRandom()
    private val routes = ConcurrentHashMap<String, DeezerRoute>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "aura-deezer-hifi-proxy").apply { isDaemon = true }
    }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false

    fun proxyDeezerEncryptedStream(cdnUrl: String, songId: String, contentType: String): String? {
        val port = ensureStarted() ?: return null
        val key = deriveDeezerBlowfishKey(songId)
        val token = randomToken()
        routes[token] = DeezerRoute(
            cdnUrl = cdnUrl,
            blowfishKey = key,
            contentType = contentType,
            expiresAtMs = System.currentTimeMillis() + ROUTE_TTL_MS,
        )
        pruneExpired()
        return "http://127.0.0.1:$port/stream/$token"
    }

    fun deriveDeezerBlowfishKey(songId: String): ByteArray {
        val md5 = MessageDigest.getInstance("MD5").digest(songId.toByteArray(Charsets.US_ASCII))
        val hex = md5.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        val secret = "g4el58wc0zvf9na1"
        val key = ByteArray(16)
        for (i in 0 until 16) {
            key[i] = (hex[i].code xor hex[i + 16].code xor secret[i].code).toByte()
        }
        return key
    }

    private fun decryptDeezerStripe(chunk: ByteArray, length: Int, key: ByteArray): ByteArray {
        if (length != STRIPE_SIZE) return chunk.copyOf(length)
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(DEEZER_IV))
        return cipher.doFinal(chunk, 0, STRIPE_SIZE)
    }

    @Synchronized
    private fun ensureStarted(): Int? {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        return runCatching {
            val s = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            server = s
            running = true
            executor.submit { acceptLoop(s) }
            s.localPort
        }.getOrNull()
    }

    private fun acceptLoop(s: ServerSocket) {
        while (running && !s.isClosed) {
            val client = runCatching { s.accept() }.getOrNull() ?: break
            executor.submit { handleClient(client) }
        }
    }

    private fun handleClient(socket: Socket) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 20_000
                val reader = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(reader) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1]

                var rangeHeader: String? = null
                while (true) {
                    val line = readLine(reader) ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                val out = sock.getOutputStream()
                if (method != "GET" && method != "HEAD") {
                    writeSimple(out, 405, "Method Not Allowed")
                    return
                }
                if (!path.startsWith("/stream/")) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                val token = path.removePrefix("/stream/").substringBefore('?')
                guardedRoutes[token]?.let {
                    if (it.expiresAtMs <= System.currentTimeMillis() || !it.serve(method, rangeHeader, out)) {
                        writeSimple(out, 502, "Bad Gateway")
                    }
                    return
                }
                val route = routes[token]
                if (route == null) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                handleDeezerStriped(route, method, rangeHeader, out)
            }
        }
    }

    private fun handleDeezerStriped(
        route: DeezerRoute,
        method: String,
        rangeHeader: String?,
        out: OutputStream,
    ) {
        val requestedRange = parseRangeHeader(rangeHeader)
        val alignedStart = if (requestedRange != null) {
            (requestedRange.first / STRIPE_SIZE.toLong()) * STRIPE_SIZE.toLong()
        } else {
            0L
        }
        val upstreamRange = when {
            requestedRange == null -> null
            requestedRange.second != null -> "bytes=$alignedStart-${requestedRange.second}"
            alignedStart > 0L -> "bytes=$alignedStart-"
            else -> null
        }

        val conn = (URI(route.cdnUrl).toURL().openConnection() as HttpURLConnection).apply {
            requestMethod = if (method == "HEAD") "HEAD" else "GET"
            connectTimeout = 10_000
            readTimeout = 20_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            if (upstreamRange != null) setRequestProperty("Range", upstreamRange)
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                writeSimple(out, code.coerceIn(400, 599), "Upstream Error")
                return
            }

            val totalSize = parseTotalFromContentRange(conn.getHeaderField("Content-Range"))
                ?: conn.contentLengthLong.takeIf { it > 0L && alignedStart == 0L }
                ?: -1L

            val reqStart = requestedRange?.first ?: 0L
            val reqEnd = when {
                requestedRange?.second != null && totalSize > 0L -> requestedRange.second!!.coerceAtMost(totalSize - 1L)
                requestedRange?.second != null -> requestedRange.second!!
                totalSize > 0L -> totalSize - 1L
                else -> -1L
            }
            val outLength = if (reqEnd >= reqStart) (reqEnd - reqStart + 1L) else -1L
            val isPartial = requestedRange != null && totalSize > 0L

            val headers = buildString {
                if (isPartial) {
                    append("HTTP/1.1 206 Partial Content\r\n")
                    append("Content-Range: bytes $reqStart-$reqEnd/$totalSize\r\n")
                } else {
                    append("HTTP/1.1 200 OK\r\n")
                }
                append("Content-Type: ${route.contentType}\r\n")
                if (outLength >= 0L) append("Content-Length: $outLength\r\n")
                append("Accept-Ranges: bytes\r\n")
                append("Connection: close\r\n\r\n")
            }
            out.write(headers.toByteArray(Charsets.US_ASCII))
            if (method == "HEAD") {
                out.flush()
                return
            }

            conn.inputStream.use { input ->
                var stripeIndex = alignedStart / STRIPE_SIZE.toLong()
                var skipBytes = (reqStart - alignedStart).coerceAtLeast(0L)
                var remainingToWrite = if (outLength >= 0L) outLength else Long.MAX_VALUE
                val stripeBuf = ByteArray(STRIPE_SIZE)

                while (remainingToWrite > 0L) {
                    val read = readFully(input, stripeBuf)
                    if (read <= 0) break

                    val plain = if (stripeIndex % 3L == 0L && read == STRIPE_SIZE) {
                        decryptDeezerStripe(stripeBuf, read, route.blowfishKey)
                    } else {
                        stripeBuf
                    }
                    stripeIndex++

                    val startInChunk = skipBytes.coerceAtMost(read.toLong()).toInt()
                    skipBytes = (skipBytes - startInChunk).coerceAtLeast(0L)
                    val available = read - startInChunk
                    if (available > 0) {
                        val toWrite = minOf(available.toLong(), remainingToWrite).toInt()
                        out.write(plain, startInChunk, toWrite)
                        remainingToWrite -= toWrite
                    }
                }
            }
            out.flush()
        } finally {
            conn.disconnect()
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }

    private fun parseRangeHeader(header: String?): Pair<Long, Long?>? {
        if (header.isNullOrBlank() || !header.startsWith("bytes=")) return null
        val spec = header.removePrefix("bytes=").substringBefore(',').trim()
        val dash = spec.indexOf('-')
        if (dash < 0) return null
        val start = spec.substring(0, dash).trim().toLongOrNull() ?: return null
        val end = spec.substring(dash + 1).trim().toLongOrNull()
        return start.coerceAtLeast(0L) to end
    }

    private fun parseTotalFromContentRange(header: String?): Long? =
        header?.substringAfter('/', "")?.trim()?.toLongOrNull()

    private fun readLine(input: BufferedInputStream): String? {
        val sb = StringBuilder()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) return if (sb.isEmpty()) null else sb.toString()
            if (b == '\n'.code) {
                if (prev == '\r'.code && sb.isNotEmpty()) sb.deleteCharAt(sb.length - 1)
                return sb.toString()
            }
            sb.append(b.toChar())
            prev = b
        }
    }

    private fun writeSimple(out: OutputStream, code: Int, reason: String) {
        val msg = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(msg.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun randomToken(): String {
        val bytes = ByteArray(20)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        routes.entries.removeIf { it.value.expiresAtMs < now }
    }

    private const val STRIPE_SIZE = 2048
    private const val ROUTE_TTL_MS = 3 * 60 * 60 * 1000L
    private val DEEZER_IV = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)
}
