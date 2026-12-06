package no.aura.box.jvm

import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * A loopback-only HTTP relay for media-server streams. The TV app reads streams itself (ConfinedMediaDataSource) so the
 * server token never reaches the player; here any player (Media3, libVLC) gets `http://127.0.0.1:<port>/<random>` and
 * the relay adds the headers. It serves only URLs registered by [serve], follows no redirects, passes Range through,
 * accepts connections from 127.0.0.1 only, and logs nothing.
 */
internal actual class StreamProxy actual constructor() {
    private class Target(val url: String, val headers: Map<String, String>, val storeMovie: Boolean = false, val stremio: Boolean = false, val guarded: ((String, String?, OutputStream) -> Unit)? = null)
    private val targets = ConcurrentHashMap<String, Target>()
    private val random = SecureRandom()
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "aura-stream-proxy").apply { isDaemon = true } }
    @Volatile private var server: ServerSocket? = null

    @Synchronized private fun start(): Int {
        server?.let { return it.localPort }
        val s = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        server = s
        pool.execute {
            while (!s.isClosed) {
                val socket = runCatching { s.accept() }.getOrNull() ?: break
                pool.execute { handle(socket) }
            }
        }
        return s.localPort
    }

    actual fun serve(url: String, headers: Map<String, String>): String = register(Target(url, headers))

    fun serveStoreMovie(url: String, stremio: Boolean = false): String = register(Target(url, emptyMap(), storeMovie = true, stremio = stremio))

    fun serveGuarded(stream: (String, String?, OutputStream) -> Unit): String =
        register(Target("", emptyMap(), guarded = stream))

    private fun register(target: Target): String {
        if (targets.size > 4000) targets.keys.take(1000).forEach(targets::remove)
        val id = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) } +
            if (target.storeMovie && !target.stremio) ".mp4" else ""
        targets[id] = target
        return "http://127.0.0.1:${start()}/$id"
    }

    private fun handle(socket: Socket) = socket.use { s ->
        runCatching {
            if (!s.inetAddress.isLoopbackAddress) return@runCatching
            s.soTimeout = 30_000
            val input = s.getInputStream()
            val request = readLine(input) ?: return@runCatching
            val parts = request.split(' ')
            val method = parts.getOrNull(0) ?: return@runCatching
            val target = targets[parts.getOrNull(1)?.trimStart('/') ?: ""]
            var range: String? = null
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                if (line.startsWith("Range:", true)) range = line.substringAfter(':').trim()
            }
            val out = s.getOutputStream()
            if (target == null || method !in setOf("GET", "HEAD")) {
                out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); return@runCatching
            }
            target.guarded?.let {
                it(method, range, out)
                return@runCatching
            }
            if (target.storeMovie) {
                AuraStoreNetwork.video(target.url, method, range, out, target.stremio)
                return@runCatching
            }
            val conn = URL(target.url).openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false; conn.connectTimeout = 8_000; conn.readTimeout = 30_000; conn.requestMethod = method
                target.headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
                range?.let { conn.setRequestProperty("Range", it) }
                val code = conn.responseCode
                val sb = StringBuilder("HTTP/1.1 $code ${conn.responseMessage ?: ""}\r\n")
                for (h in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) conn.getHeaderField(h)?.let { sb.append("$h: $it\r\n") }
                sb.append("Connection: close\r\n\r\n")
                out.write(sb.toString().toByteArray())
                if (method == "GET" && code in 200..299) (conn.inputStream).use { it.copyTo(out, 64 * 1024) }
                out.flush()
            } finally { conn.disconnect() }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 8192) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
        }
        return null
    }
}
