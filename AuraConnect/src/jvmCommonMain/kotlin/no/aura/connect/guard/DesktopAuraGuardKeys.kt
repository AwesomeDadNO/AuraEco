package no.aura.connect.guard

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit

class DesktopAuraGuardKeys(private val data: File, private val scope: String) {
    private val mac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
    private val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    private val fingerprint = Regex("[0-9a-f]{64}")
    private val transport by lazy { executable("auraguard-client") }
    private val signer by lazy { executable("auraguard-keychain") }

    fun endpoint(dialRoute: ((String, Int) -> String?)? = null): AuraGuardEndpoint? = transportPath()?.let {
        AuraGuardEndpoint(AuraGuardProcess(File(it)), ::publicKey, ::sign, dialRoute)
    }

    fun transportPath(): String? = transport?.absolutePath?.takeIf { signer != null }

    fun publicKey(pin: String): ByteArray? = command("public", pin, null)?.takeIf { it.size == 91 }

    fun sign(pin: String, digest: ByteArray): ByteArray? =
        digest.takeIf { it.size == 32 }?.let { command("sign", pin, it) }?.takeIf { it.size in 8..80 }

    private fun command(operation: String, pin: String, digest: ByteArray?): ByteArray? {
        if (!fingerprint.matches(pin)) return null
        val executable = signer ?: return null
        val process = runCatching {
            ProcessBuilder(executable.path, operation, pin, scope).redirectError(File(if (windows) "NUL" else "/dev/null")).start()
        }.getOrNull() ?: return null
        return try {
            process.outputStream.use { output -> digest?.let(output::write) }
            if (!process.waitFor(8, TimeUnit.SECONDS) || process.exitValue() != 0) return null
            process.inputStream.use { it.readNBytes(92) }
        } catch (_: java.io.IOException) {
            null
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun executable(name: String): File? {
        if (!mac && !windows) return null
        val fileName = if (windows) "$name.exe" else name
        val original = System.getProperty("compose.application.resources.dir")
            ?.let { File(it, fileName) }?.takeIf(File::isFile)
        if (original?.canExecute() == true) return original
        val embedded = if (windows) javaClass.getResource("/auraguard/windows-x64/$fileName") else null
        if (original == null && embedded == null) return null
        val dir = File(data, "auraguard").apply { mkdirs() }
        val staged = runCatching { File.createTempFile("$name-", ".tmp", dir) }.getOrNull() ?: return null
        return try {
            (original?.inputStream() ?: embedded!!.openStream()).use { input ->
                staged.outputStream().use(input::copyTo)
            }
            if (mac && !staged.setExecutable(true, true)) return null
            val executable = File(dir, fileName)
            if (!executable.isFile || !sameBinary(staged, executable)) {
                Files.move(staged.toPath(), executable.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            }
            executable
        } catch (_: java.io.IOException) {
            null
        } finally { staged.delete() }
    }
    private fun sameBinary(first: File, second: File): Boolean {
        if (first.length() != second.length()) return false
        fun fingerprint(file: File): ByteArray {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    digest.update(buffer, 0, read)
                }
            }
            return digest.digest()
        }
        return java.security.MessageDigest.isEqual(fingerprint(first), fingerprint(second))
    }

}
