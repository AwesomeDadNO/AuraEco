package no.aura.box.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/** The regular AuraCore connection check can use the opt-in loopback pilot. */
internal object DesktopAuraGuardHello {
    fun configured(): (suspend (String, String) -> String?)? {
        val directory = System.getenv("AURA_GUARD_PILOT_DIR") ?: return null
        val helper = System.getenv("AURA_GUARD_PILOT_HELPER")
        val address = System.getenv("AURA_GUARD_PILOT_ADDRESS") ?: "127.0.0.1:19445"
        return { token, fingerprint -> run(helper, directory, address, token, fingerprint) }
    }

    internal suspend fun run(helper: String?, directory: String, address: String, token: String, fingerprint: String): String? =
        withContext(Dispatchers.IO) {
            val executable = helper?.let(::File)?.takeIf { it.isAbsolute && it.isFile && it.canExecute() }
                ?: return@withContext null
            val privateDirectory = File(directory).takeIf { it.isAbsolute && it.isDirectory } ?: return@withContext null
            if (token.length !in 1..512) return@withContext null
            val process = runCatching {
                ProcessBuilder(executable.path, "--core-hello", privateDirectory.path, address, fingerprint)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            }.getOrNull() ?: return@withContext null
            val tokenBytes = token.encodeToByteArray()
            try {
                process.outputStream.use { it.write(tokenBytes) }
                if (!process.waitFor(12, TimeUnit.SECONDS) || process.exitValue() != 0) return@withContext null
                process.inputStream.use {
                    it.readNBytes(4097).takeIf { bytes -> bytes.size in 1..4096 }?.decodeToString()
                }
            } catch (_: java.io.IOException) {
                null
            } finally {
                tokenBytes.fill(0)
                if (process.isAlive) process.destroyForcibly()
            }
        }
}
