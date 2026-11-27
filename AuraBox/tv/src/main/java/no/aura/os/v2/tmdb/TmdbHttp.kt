package no.aura.os.v2.tmdb

import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors
import kotlin.coroutines.resume

/** One HTTP exchange. [body] is null when the transport failed. */
data class HttpResponse(val code: Int, val body: String?, val retryAfterSeconds: Long? = null)

interface TmdbHttp { suspend fun get(path: String, query: Map<String, String> = emptyMap()): HttpResponse }

/**
 * TMDB API v3 over HTTPS with the read access token as a Bearer header (the token is never put in a URL and never logged; this class has no
 * logging at all). Connect 6 s / read 10 s, body capped at 2 MB. The blocking call runs on a small pool and is cancellable: cancelling the
 * coroutine disconnects the socket.
 */
class UrlConnectionTmdbHttp(private val config: TmdbConfig, private val base: String = "https://api.themoviedb.org/3") : TmdbHttp {
    override suspend fun get(path: String, query: Map<String, String>): HttpResponse {
        if (!config.isConfigured) return HttpResponse(0, null)
        val url = base + path + (if (query.isEmpty()) "" else "?" + query.entries.sortedBy { it.key }.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" })
        return suspendCancellableCoroutine { cont ->
            val conn = try { URL(url).openConnection() as HttpURLConnection } catch (_: Exception) { cont.resume(HttpResponse(0, null)); return@suspendCancellableCoroutine }
            cont.invokeOnCancellation { try { conn.disconnect() } catch (_: Exception) {} }
            pool.execute {
                // A fresh copy on disk answers at once: a cold start shows content without
                // waiting for TMDB. A stale copy is still better than nothing when offline.
                val cached = DiskCache.read(url)
                if (cached != null && cached.second < FRESH_MS) {
                    if (cont.isActive) cont.resume(HttpResponse(200, cached.first))
                    return@execute
                }
                val r = try { exchange(conn) } catch (_: Exception) { HttpResponse(0, null) } finally { try { conn.disconnect() } catch (_: Exception) {} }
                if (r.code == 200 && r.body != null) DiskCache.write(url, r.body)
                val answer = if (r.code == 0 && cached != null) HttpResponse(200, cached.first) else r
                if (cont.isActive) cont.resume(answer)
            }
        }
    }

    private fun exchange(conn: HttpURLConnection): HttpResponse {
        conn.connectTimeout = CONNECT_MS; conn.readTimeout = READ_MS; conn.instanceFollowRedirects = false; conn.useCaches = false
        conn.setRequestProperty("Authorization", "Bearer " + config.bearer())
        conn.setRequestProperty("Accept", "application/json")
        val code = conn.responseCode
        val retry = conn.getHeaderField("Retry-After")?.trim()?.toLongOrNull()
        val stream = (if (code in 200..299) conn.inputStream else conn.errorStream) ?: return HttpResponse(code, null, retry)
        val out = ByteArrayOutputStream(); val buf = ByteArray(8192)
        stream.use { s ->
            while (true) { val n = s.read(buf); if (n < 0) break; if (out.size() + n > MAX_BODY) return HttpResponse(code, null, retry); out.write(buf, 0, n) }
        }
        return HttpResponse(code, out.toString("UTF-8"), retry)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /**
     * TMDB answers kept on disk (bodies only; the token is never stored), so the
     * catalogue survives restarts. Set [dir] once at app start; null disables it.
     */
    object DiskCache {
        @Volatile var dir: java.io.File? = null
        private const val MAX_FILES = 800

        private fun file(url: String): java.io.File? = dir?.let { d ->
            val hash = java.security.MessageDigest.getInstance("SHA-1").digest(url.toByteArray())
                .joinToString("") { "%02x".format(it) }
            java.io.File(d, hash)
        }

        /** Body and age in ms, or null. */
        fun read(url: String): Pair<String, Long>? = try {
            file(url)?.takeIf { it.isFile }?.let { it.readText() to (System.currentTimeMillis() - it.lastModified()) }
        } catch (_: Exception) { null }

        fun write(url: String, body: String) {
            try {
                val f = file(url) ?: return
                f.parentFile?.mkdirs()
                val tmp = java.io.File(f.path + ".tmp")
                tmp.writeText(body)
                tmp.renameTo(f)
                prune(f.parentFile)
            } catch (_: Exception) {}
        }

        private fun prune(d: java.io.File?) {
            val files = d?.listFiles() ?: return
            if (files.size <= MAX_FILES) return
            files.sortedBy { it.lastModified() }.take(files.size - MAX_FILES + MAX_FILES / 8).forEach { it.delete() }
        }
    }

    companion object {
        /** How long a disk copy is used without asking TMDB again. */
        const val FRESH_MS = 3 * 60 * 60 * 1000L
        const val CONNECT_MS = 6_000; const val READ_MS = 10_000; const val MAX_BODY = 2 * 1024 * 1024
        private val pool = Executors.newFixedThreadPool(4) { r -> Thread(r, "tmdb-http").apply { isDaemon = true } }
    }
}
