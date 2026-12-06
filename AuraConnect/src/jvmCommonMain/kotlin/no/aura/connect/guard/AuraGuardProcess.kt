package no.aura.connect.guard

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.InputStream
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Exchanges requests with the packaged Go transport over private inherited pipes. */
class AuraGuardProcess(private val executable: File) {
    suspend fun run(
        command: Map<String, Any?>,
        onEvent: (suspend (Map<String, Any?>) -> Unit)? = null,
        onMedia: ((Map<String, Any?>, InputStream) -> Unit)? = null,
        signDigest: (ByteArray) -> ByteArray,
    ): Map<String, Any?>? {
        if (!executable.isAbsolute || !executable.isFile || !executable.canExecute()) return null
        val process = try {
            ProcessBuilder(executable.path).redirectError(File(if (System.getProperty("os.name").startsWith("Windows")) "NUL" else "/dev/null")).start()
        } catch (_: java.io.IOException) {
            return null
        }
        try {
            val writer = process.outputStream.bufferedWriter(Charsets.UTF_8)
            val reader = process.inputStream.buffered()
            suspend fun send(data: String) = runInterruptible(Dispatchers.IO) {
                writer.write(data)
                writer.newLine()
                writer.flush()
            }
            send(command.toJson().toString())
            var signCount = 0
            var stream: Map<String, Any?>? = null
            while (true) {
                val line = runInterruptible(Dispatchers.IO) { reader.readLineBounded() } ?: break
                val reply = parseObject(line) ?: return null
                when (reply["kind"]) {
                    "sign_p256_sha256" -> {
                        if (++signCount > 2 || stream != null) return null
                        val digest = Base64.getDecoder().decode(reply["digest"] as? String ?: return null)
                        if (digest.size != 32) return null
                        val signature = runInterruptible(Dispatchers.IO) { signDigest(digest) }
                        if (signature.size !in 8..80) return null
                        send(JsonObject(mapOf("Signature" to JsonPrimitive(Base64.getEncoder().encodeToString(signature)))).toString())
                    }
                    "media" -> {
                        if (onMedia == null || stream != null) return null
                        runInterruptible(Dispatchers.IO) { onMedia(reply, reader) }
                        return reply
                    }
                    "stream" -> {
                        if (onEvent == null || stream != null) return null
                        stream = reply
                    }
                    "event" -> {
                        if (onEvent == null || stream == null) return null
                        (reply["body"] as? String)?.let(::parseObject)?.let { onEvent(it) }
                    }
                    "certificate", "response" -> {
                        if (stream != null) return null
                        return reply.takeIf { runInterruptible(Dispatchers.IO) {
                            process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0
                        } }
                    }
                    else -> return null
                }
            }
            return stream
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return null
        } finally {
            if (process.isAlive) process.destroyForcibly()
            runCatching { process.outputStream.close() }
            runCatching { process.inputStream.close() }
        }
    }

    private fun InputStream.readLineBounded(): String? {
        val buffer = java.io.ByteArrayOutputStream()
        repeat(32 * 1024 * 1024) {
            when (val byte = read()) {
                -1 -> return null
                10 -> return buffer.toString(Charsets.UTF_8.name())
                else -> buffer.write(byte)
            }
        }
        return null
    }
}

private fun parseObject(raw: String): Map<String, Any?>? =
    runCatching { (Json.parseToJsonElement(raw) as? JsonObject)?.mapValues { it.value.toValue() } }.getOrNull()

private fun JsonElement.toValue(): Any? = when (this) {
    is JsonNull -> null
    is JsonObject -> mapValues { it.value.toValue() }
    is JsonArray -> map { it.toValue() }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: doubleOrNull
}

private fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is JsonElement -> this
    is String -> JsonPrimitive(this)
    is Boolean -> JsonPrimitive(this)
    is Number -> JsonPrimitive(this)
    is Map<*, *> -> JsonObject(entries.associate { (key, value) -> (key as String) to value.toJson() })
    is Iterable<*> -> JsonArray(map { it.toJson() })
    else -> error("Unsupported AuraGuard request value.")
}
