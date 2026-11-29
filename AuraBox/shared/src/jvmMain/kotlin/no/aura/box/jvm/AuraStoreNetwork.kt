package no.aura.box.jvm

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import no.aura.box.I18n
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.OutputStream
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal object AuraStoreNetwork {
    private val transport = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .dns { host ->
            Dns.SYSTEM.lookup(host).also { addresses ->
                if (addresses.isEmpty() || addresses.any { !publicStoreAddress(it) }) throw UnknownHostException()
            }
        }
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()
    // Developer switch only: plugins on this computer or the home network. storeUrl decides which hosts get here.
    private val localTransport = transport.newBuilder().dns(Dns.SYSTEM).build()
    private val jsonClient = transport.newBuilder().callTimeout(7, TimeUnit.SECONDS).build()
    private val videoClient = transport.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()
    // A local aggregator asks several add-ons and debrid services per title; give it longer than a public JSON file.
    private val localJson = localTransport.newBuilder().callTimeout(20, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    private val localVideo = localTransport.newBuilder().readTimeout(20, TimeUnit.SECONDS).build()
    // Saving settings can make a plugin rebuild its configuration, so it gets longer.
    private val settingsClient = transport.newBuilder().callTimeout(40, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()
    private val localSettings = localTransport.newBuilder().callTimeout(40, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

    private fun HttpUrl.isLocal() = localStoreHost(host)
    private val relay by lazy { StreamProxy() }

    suspend fun json(rawUrl: String): String? = runInterruptible(Dispatchers.IO) {
        var url = storeUrl(rawUrl) ?: return@runInterruptible null
        val client = if (url.isLocal()) localJson else jsonClient
        repeat(4) {
            val request = Request.Builder().url(url).header("Accept", "application/json, text/plain").build()
            try {
                client.newCall(request).execute().use { response ->
                    if (response.code in setOf(301, 302, 303, 307, 308)) {
                        val next = response.header("Location")?.let(url::resolve)?.toString()?.let(::storeUrl)
                            ?: return@runInterruptible null
                        if (next.scheme != url.scheme || next.host != url.host || next.port != url.port) return@runInterruptible null
                        url = next
                    } else {
                        if (!response.isSuccessful) return@runInterruptible null
                        val body = response.body.source()
                        if (body.request(MAX_STORE_RESPONSE.toLong() + 1)) return@runInterruptible null
                        return@runInterruptible body.readUtf8().trim().takeIf { it.startsWith('{') || it.startsWith('[') }
                    }
                }
            } catch (_: IOException) { return@runInterruptible null }
        }
        null
    }

    /** A plugin's settings (AuraStore settings extension): GET, or PUT with a JSON body. 200 and 400 answers come back. */
    suspend fun settings(method: String, rawUrl: String, body: String?): String? = runInterruptible(Dispatchers.IO) {
        val url = storeUrl(rawUrl) ?: return@runInterruptible null
        try {
            val request = Request.Builder().url(url)
                .header("Accept", "application/json")
                .header("Accept-Language", I18n.language.code)
                .method(method, body?.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            (if (url.isLocal()) localSettings else settingsClient).newCall(request).execute().use { response ->
                val type = response.body.contentType()
                if (response.code !in setOf(200, 400) || type?.subtype != "json") return@use null
                val buffer = response.body.source()
                if (buffer.request(MAX_MANIFEST.toLong() + 1)) null else buffer.readUtf8()
            }
        } catch (_: IOException) { null }
    }

    fun relay(url: String): String = relay.serveStoreMovie(url)

    fun relayStremio(url: String): String = relay.serveStoreMovie(url, stremio = true)

    fun video(rawUrl: String, method: String, range: String?, output: OutputStream, stremio: Boolean) {
        var url = storeUrl(rawUrl) ?: return unavailable(output)
        repeat(if (stremio) 5 else 1) {
            val request = Request.Builder().url(url).method(method, null)
                .header("Accept", if (stremio) "video/mp4,video/x-matroska,application/octet-stream" else "video/mp4,application/octet-stream")
                .header("Accept-Encoding", "identity")
                .apply { range?.takeIf { it.matches(Regex("bytes=[0-9]+-[0-9]*")) }?.let { header("Range", it) } }.build()
            val client = if (url.isLocal()) localVideo else videoClient
            val response = try { client.newCall(request).execute() } catch (_: IOException) { return unavailable(output) }
            response.use {
                if (stremio && response.code in setOf(301, 302, 303, 307, 308)) {
                    url = response.header("Location")?.let(url::resolve)?.toString()?.let(::storeUrl)
                        ?: return unavailable(output)
                } else {
                    writeVideo(response, method, output, stremio)
                    return
                }
            }
        }
        unavailable(output)
    }

    private fun writeVideo(response: Response, method: String, output: OutputStream, stremio: Boolean) {
        if (response.code !in setOf(200, 206)) return unavailable(output)
        val encoding = response.header("Content-Encoding")
        if (encoding != null && !encoding.equals("identity", ignoreCase = true)) return unavailable(output)
        val body = response.body
        val mediaType = body.contentType()?.let { "${it.type}/${it.subtype}" }
        val supported = if (stremio) setOf(null, "video/mp4", "video/x-matroska", "video/matroska", "application/octet-stream")
            else setOf("video/mp4", "application/octet-stream")
        if (mediaType !in supported) return unavailable(output)
        val contentRange = response.header("Content-Range")
        if (response.code == 206 && (contentRange == null || !contentRange.matches(Regex("bytes [0-9]+-[0-9]+/[0-9]+")))) {
            return unavailable(output)
        }
        val bytes = body.source()
        val contentType = if (method == "GET" && (response.code == 200 || contentRange?.startsWith("bytes 0-") == true)) {
            if (!bytes.request(12)) return unavailable(output)
            val prefix = bytes.peek().readByteArray(12)
            when {
                prefix.decodeToString(4, 8) == "ftyp" -> "video/mp4"
                stremio && prefix.take(4) == listOf<Byte>(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) -> "video/x-matroska"
                else -> return unavailable(output)
            }
        } else if (stremio) mediaType ?: "application/octet-stream" else "video/mp4"
        val headers = buildString {
            append("HTTP/1.1 ${response.code} ${if (response.code == 206) "Partial Content" else "OK"}\r\n")
            append("Content-Type: $contentType\r\n")
            body.contentLength().takeIf { it >= 0 }?.let { append("Content-Length: $it\r\n") }
            if (response.code == 206) append("Content-Range: $contentRange\r\n")
            append("Accept-Ranges: bytes\r\nConnection: close\r\n\r\n")
        }
        output.write(headers.toByteArray())
        if (method == "GET") bytes.inputStream().copyTo(output, 64 * 1024)
        output.flush()
    }

    private fun unavailable(output: OutputStream) {
        output.write("HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
    }
}

internal fun publicStoreAddress(address: InetAddress): Boolean {
    val bytes = address.address.map { it.toInt() and 255 }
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
