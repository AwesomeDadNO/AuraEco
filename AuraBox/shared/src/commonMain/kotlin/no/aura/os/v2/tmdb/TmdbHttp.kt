package no.aura.os.v2.tmdb

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException

/** One HTTP exchange. [body] is null when the transport failed. */
data class HttpResponse(val code: Int, val body: String?, val retryAfterSeconds: Long? = null)

interface TmdbHttp { suspend fun get(path: String, query: Map<String, String> = emptyMap()): HttpResponse }

/**
 * TMDB API v3 over HTTPS (Ktor, so it runs on Android, desktop and iOS) with the read access token as a Bearer
 * header. The token is never put in a URL and never logged; this class has no logging at all. Bodies over 2 MB are
 * rejected. Answers are cached in memory by [CachingTmdbRepository]; the TV app's disk cache is not ported.
 */
class KtorTmdbHttp(
    private val config: TmdbConfig,
    private val client: HttpClient,
    private val base: String = "https://api.themoviedb.org/3",
) : TmdbHttp {
    override suspend fun get(path: String, query: Map<String, String>): HttpResponse {
        if (!config.isConfigured) return HttpResponse(0, null)
        return try {
            val r = client.get(base + path) {
                query.entries.sortedBy { it.key }.forEach { parameter(it.key, it.value) }
                header("Authorization", "Bearer " + config.bearer())
                header("Accept", "application/json")
            }
            val body = r.bodyAsText()
            HttpResponse(r.status.value, body.takeIf { it.length <= MAX_BODY }, r.headers["Retry-After"]?.trim()?.toLongOrNull())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            HttpResponse(0, null)
        }
    }

    companion object { const val MAX_BODY = 2 * 1024 * 1024 }
}
