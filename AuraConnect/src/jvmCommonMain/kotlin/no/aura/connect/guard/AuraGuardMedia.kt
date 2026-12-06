package no.aura.connect.guard

import java.io.InputStream
import java.io.OutputStream

/** Adapts a single authenticated media response for a local player. */
fun writeAuraGuardMediaResponse(
    response: Map<String, Any?>,
    method: String,
    input: InputStream,
    output: OutputStream,
) {
    val status = (response["status"] as? Number)?.toInt()?.takeIf { it in 200..599 } ?: 502
    val headers = response["headers"] as? Map<*, *>
    val success = status in 200..299
    val head = buildString {
        append("HTTP/1.1 $status AuraGuard\r\n")
        for (name in listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges")) {
            if (name == "Content-Length" && !success) continue
            val value = headers?.get(name) as? String ?: continue
            if (value.all { it in ' '..'~' }) append("$name: $value\r\n")
        }
        if (!success) append("Content-Length: 0\r\n")
        append("Cache-Control: no-store\r\nConnection: close\r\n\r\n")
    }
    output.write(head.toByteArray(Charsets.US_ASCII))
    if (success && method == "GET") input.copyTo(output, 64 * 1024)
    output.flush()
}

/** Keeps one local HTTP response intact while using fresh authenticated requests.
 * Each request transfers at most 8 MiB; interrupted reads resume at the exact byte.
 * The continuation proof stays inside the private transport, never in the player URL.
 */
fun relayAuraGuardMedia(
    method: String,
    range: String?,
    output: OutputStream,
    fetch: (Map<String, String>, (Map<String, Any?>, InputStream) -> Unit) -> Boolean,
): Boolean {
    var started = false
    var offset = 0L
    var end = -1L
    var total = -1L
    var continuation: String? = null
    var validator: String? = null
    var failures = 0
    var done = false
    val buffer = ByteArray(64 * 1024)
    val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")
    while (!done) {
        val first = !started
        val headers = buildMap {
            if (first) {
                range?.takeIf { it.length <= 80 && it.matches(Regex("bytes=[0-9]*-[0-9]*")) }?.let { put("Range", it) }
            } else {
                put("Range", "bytes=$offset-$end")
                continuation?.let { put("X-Aura-Media-Lease", it) }
                validator?.let { put("If-Range", it) }
            }
        }
        var received = false
        val before = offset
        var invalid = false
        try {
            fetch(headers, receive@{ response, input ->
                received = true
                val status = (response["status"] as? Number)?.toInt() ?: 0
                val metadata = response["headers"] as? Map<*, *> ?: emptyMap<Any, Any>()
                fun header(name: String) = metadata[name] as? String
                val length = header("Content-Length")?.toLongOrNull()
                val span = header("Content-Range")?.let(contentRange::matchEntire)?.groupValues?.drop(1)?.map { it.toLongOrNull() ?: -1L }
                if (first) {
                    if (method == "HEAD" || status !in 200..299 || length == null) {
                        writeAuraGuardMediaResponse(response, method, input, output)
                        started = true
                        done = true
                        return@receive
                    }
                    if (length < 0 || status !in listOf(200, 206) ||
                        (status == 206 && (span == null || span[0] < 0 || span[1] < span[0] || span[2] <= span[1] || span[1] - span[0] + 1 != length))) {
                        invalid = true
                        return@receive
                    }
                    offset = if (status == 206) span!![0] else 0L
                    end = if (status == 206) span!![1] else length - 1
                    total = if (status == 206) span!![2] else length
                    continuation = header("X-Aura-Media-Lease")?.takeIf { it.length <= 256 }
                    validator = (header("ETag") ?: header("Last-Modified"))?.takeIf { it.length <= 256 && it.all { c -> c in ' '..'~' } }
                    writeAuraGuardMediaResponse(response, "HEAD", ByteArray(0).inputStream(), output)
                    started = true
                } else if (status != 206 || span == null || span[0] != offset || span[1] != end || span[2] != total || length != end - offset + 1) {
                    invalid = true
                    return@receive
                }
                val chunkEnd = offset + minOf(8L * 1024 * 1024, end - offset + 1)
                while (offset < chunkEnd) {
                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), chunkEnd - offset).toInt())
                    if (count < 0) break
                    if (count == 0) continue
                    output.write(buffer, 0, count)
                    offset += count
                }
                done = offset > end
            })
        } catch (cancelled: java.util.concurrent.CancellationException) {
            throw cancelled
        } catch (_: java.io.IOException) {
            // Keep the last written byte; an authenticated range request resumes it.
        }
        if (done || invalid || !received) break
        if (offset == before) { if (++failures >= 3) break } else failures = 0
    }
    output.flush()
    return started
}
