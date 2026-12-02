package com.aura.amp.repository.sources

import com.aura.amp.i18n.tr

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Blocking JSON GET for the source clients (call on Dispatchers.IO). Status -1 = network failure. */
internal object SourceHttp {
    data class Response(val status: Int, val json: JSONObject?, val retryAfterSeconds: Int = 0)

    fun get(url: String, headers: Map<String, String> = emptyMap()): Response = try {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 8000; readTimeout = 15000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AURA-AMP/2.0")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        val status = conn.responseCode
        val json = if (status in 200..299) {
            runCatching { JSONObject(conn.inputStream.bufferedReader().use { it.readText() }) }.getOrNull()
        } else null
        Response(status, json, conn.getHeaderField("Retry-After")?.toIntOrNull() ?: 0)
    } catch (_: Exception) { Response(-1, null) }

    /** Human message for a failed call, shared wording across sources. */
    fun reason(service: String, status: Int): String = when (status) {
        -1 -> tr("Couldn't reach %s — check the connection", service)
        401 -> tr("%s session expired — connect again", service)
        403 -> tr("%s refused access to this list", service)
        404 -> tr("Not found on %s", service)
        429 -> tr("%s rate limit — try again in a minute", service)
        else -> tr("%s error (%s)", service, status)
    }
}
