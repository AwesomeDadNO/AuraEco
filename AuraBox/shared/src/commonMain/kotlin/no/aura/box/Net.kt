package no.aura.box

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException

/** One HTTP client for the whole app (the platform's engine: OkHttp, Java HttpClient or NSURLSession). */
internal object Net {
    val client: HttpClient by lazy {
        HttpClient {
            followRedirects = false
            expectSuccess = false
            install(HttpTimeout) { connectTimeoutMillis = 6_000; requestTimeoutMillis = 15_000; socketTimeoutMillis = 10_000 }
        }
    }

    /** Body of a 200 answer, or null. Never throws (except cancellation); never logs. */
    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), max: Int = 2 * 1024 * 1024): String? = try {
        val r = client.get(url) {
            header("Accept", "application/json")
            headers.forEach { (k, v) -> header(k, v) }
        }
        if (r.status.value != 200) null else r.bodyAsText().takeIf { it.length <= max }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun encode(s: String): String = buildString {
        for (b in s.encodeToByteArray()) {
            val c = b.toInt() and 0xFF
            if (c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code || c in '0'.code..'9'.code || c.toChar() in "-._~") append(c.toChar())
            else { append('%'); append("0123456789ABCDEF"[c shr 4]); append("0123456789ABCDEF"[c and 15]) }
        }
    }
}
