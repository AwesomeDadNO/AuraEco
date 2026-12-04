package no.aura.amp.desktop.core

import java.io.BufferedInputStream
import java.io.File
import java.io.RandomAccessFile
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Desktop port of AuraAmp Android's `AuraPlayMediaServer`:
 *  - Serves local MP3/FLAC/WAV/M4A files on demand to a paired AuraBox TV when casting via AuraPlay v2 (`media.open`).
 *  - Security: 256-bit unguessable token, locked to the paired receiver's IP, 2-hour expiry, HTTP Range (206) support.
 */
class AuraPlayMediaServer {
    private data class Share(
        val file: File,
        val allowedIp: String,
        val expiresAtMs: Long,
    )

    private val random = SecureRandom()
    private val shares = ConcurrentHashMap<String, Share>()
    private val executor = Executors.newCachedThreadPool { r ->
        Thread(r, "aura-play-media-http").apply { isDaemon = true }
    }
    @Volatile private var server: ServerSocket? = null
    @Volatile private var running = false

    fun offer(file: File, receiverIp: String): String? {
        if (!file.isFile || !file.canRead()) return null
        val port = ensureStarted() ?: return null
        val host = localLanAddress() ?: return null
        val token = randomToken()
        shares[token] = Share(
            file = file,
            allowedIp = normalizeIp(receiverIp),
            expiresAtMs = System.currentTimeMillis() + SHARE_TTL_MS,
        )
        pruneExpired()
        return "http://$host:$port/media/$token"
    }

    fun revokeAll() {
        shares.clear()
    }

    fun stop() {
        running = false
        shares.clear()
        runCatching { server?.close() }
        server = null
    }

    @Synchronized
    private fun ensureStarted(): Int? {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        return runCatching {
            val s = ServerSocket(0)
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
                sock.soTimeout = 15_000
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
                if (!path.startsWith("/media/")) {
                    writeSimple(out, 404, "Not Found")
                    return
                }
                val token = path.removePrefix("/media/").substringBefore('?')
                val share = shares[token]
                if (share == null || System.currentTimeMillis() > share.expiresAtMs || !share.file.isFile) {
                    shares.remove(token)
                    writeSimple(out, 404, "Not Found")
                    return
                }
                val remoteIp = normalizeIp(sock.inetAddress.hostAddress.orEmpty())
                if (share.allowedIp.isNotBlank() && share.allowedIp != remoteIp && remoteIp != "127.0.0.1") {
                    writeSimple(out, 403, "Forbidden")
                    return
                }

                val fileLength = share.file.length()
                val contentType = mimeTypeFor(share.file.extension)
                var start = 0L
                var end = (fileLength - 1L).coerceAtLeast(0L)
                var partial = false

                if (!rangeHeader.isNullOrBlank() && rangeHeader.startsWith("bytes=")) {
                    val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                    val dash = spec.indexOf('-')
                    if (dash >= 0) {
                        val sStr = spec.substring(0, dash).trim()
                        val eStr = spec.substring(dash + 1).trim()
                        if (sStr.isNotEmpty()) {
                            start = sStr.toLongOrNull()?.coerceIn(0L, fileLength - 1) ?: 0L
                            end = eStr.toLongOrNull()?.coerceIn(start, fileLength - 1) ?: (fileLength - 1)
                            partial = true
                        } else if (eStr.isNotEmpty()) {
                            val suffix = eStr.toLongOrNull()?.coerceAtLeast(1L) ?: 1L
                            start = (fileLength - suffix).coerceAtLeast(0L)
                            end = (fileLength - 1L).coerceAtLeast(0L)
                            partial = true
                        }
                    }
                }

                val contentLength = (end - start + 1L).coerceAtLeast(0L)
                val headers = buildString {
                    if (partial) {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Range: bytes $start-$end/$fileLength\r\n")
                    } else {
                        append("HTTP/1.1 200 OK\r\n")
                    }
                    append("Content-Type: $contentType\r\n")
                    append("Content-Length: $contentLength\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(headers.toByteArray(Charsets.US_ASCII))
                if (method == "GET" && contentLength > 0) {
                    RandomAccessFile(share.file, "r").use { raf ->
                        raf.seek(start)
                        val buf = ByteArray(64 * 1024)
                        var remaining = contentLength
                        while (remaining > 0) {
                            val read = raf.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            remaining -= read
                        }
                    }
                }
                out.flush()
            }
        }
    }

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

    private fun writeSimple(out: java.io.OutputStream, code: Int, reason: String) {
        val msg = "HTTP/1.1 $code $reason\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
        out.write(msg.toByteArray(Charsets.US_ASCII))
        out.flush()
    }

    private fun randomToken(): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun pruneExpired() {
        val now = System.currentTimeMillis()
        shares.entries.removeIf { it.value.expiresAtMs < now }
    }

    private fun normalizeIp(ip: String): String =
        ip.trim().removePrefix("::ffff:").substringBefore('%')

    private fun mimeTypeFor(ext: String): String = when (ext.lowercase()) {
        "flac" -> "audio/flac"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "m4a", "aac" -> "audio/mp4"
        "ogg", "opus" -> "audio/ogg"
        else -> "application/octet-stream"
    }

    private fun localLanAddress(): String? = runCatching {
        NetworkInterface.getNetworkInterfaces()?.asSequence()
            ?.filter { it.isUp && !it.isLoopback && !it.isVirtual }
            ?.flatMap { it.inetAddresses.asSequence() }
            ?.filterIsInstance<Inet4Address>()
            ?.firstOrNull { it.isSiteLocalAddress }
            ?.hostAddress
            ?: InetAddress.getLocalHost().hostAddress
    }.getOrNull()

    companion object {
        private const val SHARE_TTL_MS = 2 * 60 * 60 * 1000L
    }
}
