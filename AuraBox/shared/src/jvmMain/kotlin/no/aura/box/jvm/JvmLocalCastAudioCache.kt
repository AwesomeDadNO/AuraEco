package no.aura.box.jvm

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import no.aura.compat.Sha256

/** A short-lived copy of phone audio. Only complete files are passed to the local player. */
class JvmLocalCastAudioCache(private val directory: File) : LocalCastAudioCache {
    private val lock = Mutex()

    override suspend fun load(senderId: String, ref: String, open: suspend () -> String?): String? = lock.withLock {
        val key = Sha256.hash("$senderId\u0000$ref".encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(directory, "$key.audio")
        withContext(Dispatchers.IO) {
            val now = System.currentTimeMillis()
            file.takeIf { it.isFile && it.length() > 0 && now - it.lastModified() < retentionMs }
                ?.also { it.setLastModified(now) }?.toURI()?.toString()
        }?.let { return@withLock it }

        val url = open() ?: return@withLock null
        withContext(Dispatchers.IO) {
            try {
                if (!directory.isDirectory && !directory.mkdirs()) return@withContext null
                val connection = URI(url).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                try {
                    connection.instanceFollowRedirects = false
                    connection.connectTimeout = 8_000
                    connection.readTimeout = 20_000
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
                    val length = connection.contentLengthLong
                    if (length !in 1L..maxFileBytes) return@withContext null
                    val partial = File.createTempFile("cast-", ".part", directory)
                    try {
                        connection.inputStream.use { input ->
                            partial.outputStream().buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var received = 0L
                                while (received < length) {
                                    ensureActive()
                                    val count = input.read(buffer, 0, minOf(buffer.size.toLong(), length - received).toInt())
                                    if (count < 0) return@withContext null
                                    output.write(buffer, 0, count)
                                    received += count
                                }
                            }
                        }
                        ensureActive()
                        if (!partial.renameTo(file)) return@withContext null
                        file.setLastModified(System.currentTimeMillis())
                        prune(file)
                        file.toURI().toString()
                    } finally {
                        partial.delete()
                    }
                } finally {
                    connection.disconnect()
                }
            } catch (_: IOException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }
    }

    private fun prune(current: File) {
        val threshold = System.currentTimeMillis() - retentionMs
        var kept = current.length()
        directory.listFiles().orEmpty().filter { it != current && it.isFile }
            .sortedByDescending(File::lastModified).forEach { file ->
                if (file.extension == "audio" && file.lastModified() >= threshold && kept + file.length() <= maxCacheBytes) {
                    kept += file.length()
                } else {
                    file.delete()
                }
            }
    }

    private companion object {
        const val maxFileBytes = 128L * 1024 * 1024
        const val maxCacheBytes = 512L * 1024 * 1024
        const val retentionMs = 6L * 60 * 60_000
    }
}

