package no.aura.connect.pairing

import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.Json

class SharedCoreProfileStore(
    private val directory: Path = Path.of(System.getProperty("user.home"), ".aura", "connections"),
) {
    private val json = Json { ignoreUnknownKeys = true }

    fun read(app: AuraApp): SharedCoreProfile? = runCatching {
        if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return null
        val file = path(app)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        val bytes = Files.newInputStream(file, READ, NOFOLLOW_LINKS).use { it.readNBytes(4097) }
        if (bytes.size > 4096) return null
        json.decodeFromString<SharedCoreProfile>(bytes.decodeToString()).takeIf(SharedCoreProfile::isValid)
    }.getOrNull()

    fun publish(app: AuraApp, profile: SharedCoreProfile): Boolean = runCatching {
        require(profile.isValid())
        val posix = "posix" in directory.fileSystem.supportedFileAttributeViews()
        if (posix) Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
        else Files.createDirectories(directory)
        require(Files.isDirectory(directory, NOFOLLOW_LINKS))
        val temporary = if (posix) {
            Files.createTempFile(directory, ".profile-", ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else Files.createTempFile(directory, ".profile-", ".tmp")
        try {
            Files.writeString(temporary, json.encodeToString(profile))
            try {
                Files.move(temporary, path(app), ATOMIC_MOVE, REPLACE_EXISTING)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temporary, path(app), REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temporary)
        }
        true
    }.getOrDefault(false)

    fun clear(app: AuraApp) {
        runCatching {
            if (Files.isDirectory(directory, NOFOLLOW_LINKS)) Files.deleteIfExists(path(app))
        }
    }

    private fun path(app: AuraApp): Path = directory.resolve("${app.application}.json")
}
