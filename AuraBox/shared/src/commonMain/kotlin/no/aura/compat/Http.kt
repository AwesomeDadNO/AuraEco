package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.io.readByteArray

/** One HTTP answer: [code] 0 = the request never got an answer; [body] null = no body or over the size cap. */
class HttpExchange(val code: Int, val body: String?, val headers: Map<String, String> = emptyMap())

/**
 * The HTTP calls the TV app made with HttpURLConnection, on Ktor (OkHttp on Android, Java's HttpClient on desktop,
 * NSURLSession on iPad). Redirects are never followed (one could carry a token to another host), TLS verification is
 * the platform's and is never relaxed, bodies are capped, and nothing is logged.
 */
object Http {
    val client: HttpClient by lazy {
        auraHttpClient {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout)
        }
    }

    /** For pictures: follows redirects (CDNs use them), and also trusts the paired AuraCore's key. */
    val images: HttpClient by lazy { auraHttpClient() }

    suspend fun send(
        method: String,
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        contentType: String? = null,
        connectTimeoutMs: Long = 6_000,
        readTimeoutMs: Long = 12_000,
        maxBody: Int = 4 * 1024 * 1024,
        keepHeaders: Set<String> = emptySet(),
    ): HttpExchange = try {
        client.prepareRequest(url) {
            this.method = HttpMethod.parse(method.uppercase())
            timeout {
                connectTimeoutMillis = connectTimeoutMs
                socketTimeoutMillis = readTimeoutMs
                requestTimeoutMillis = connectTimeoutMs + readTimeoutMs * 3
            }
            if (headers.keys.none { it.equals("Accept", true) }) header("Accept", "application/json")
            headers.forEach { (k, v) -> if (!k.equals("Content-Type", true)) header(k, v) }
            if (body != null) setBody(ByteArrayContent(body, contentType?.let(ContentType::parse) ?: ContentType.Application.Json))
        }.execute { r ->
            val bytes = r.bodyAsChannel().readRemaining(maxBody.toLong() + 1).readByteArray()
            val kept = keepHeaders.mapNotNull { h -> r.headers[h]?.let { h to it } }.toMap()
            HttpExchange(r.status.value, if (bytes.size > maxBody) null else bytes.decodeToString(), kept)
        }
    } catch (e: CancellationException) {
        // A Ktor timeout can be a CancellationException; only a real cancellation of the caller is passed on.
        if (!currentCoroutineContext().isActive) throw e
        HttpExchange(0, null)
    } catch (_: Throwable) {
        HttpExchange(0, null)
    }
}
