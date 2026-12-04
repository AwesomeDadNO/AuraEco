package no.aura.amp.desktop.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import java.util.UUID

/** Read-only metadata for AuraBox, scoped to the current desktop user. */
class AuraBoxNowPlayingPublisher {
    private val folder = DesktopStorage.dataDir.toPath().resolve("companion")
    private val snapshot = folder.resolve("now-playing.properties")
    private val writer = UUID.randomUUID().toString()

    @Synchronized
    fun publish(title: String, artist: String, playing: Boolean) {
        runCatching {
            if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
                val posix = Files.getFileStore(folder.parent).supportsFileAttributeView("posix")
                val privatePermissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
                if (posix) Files.createDirectory(folder, privatePermissions) else Files.createDirectory(folder)
            }
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return
            val temporary = Files.createTempFile(folder, "playing-", ".tmp")
            try {
                val fields = Properties().apply {
                    setProperty("version", "1")
                    setProperty("writer", writer)
                    setProperty("publishedAtMs", System.currentTimeMillis().toString())
                    setProperty("title", displayText(title))
                    setProperty("artist", displayText(artist))
                    setProperty("playing", playing.toString())
                }
                Files.newOutputStream(temporary).use { fields.store(it, null) }
                try {
                    Files.move(temporary, snapshot, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temporary, snapshot, StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
    }

    @Synchronized
    fun clear() {
        runCatching {
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)) return
            val current = Files.newInputStream(snapshot, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(8193) }
            if (current.size > 8192) return
            val fields = Properties().apply { current.inputStream().use(::load) }
            if (fields.getProperty("writer") == writer) Files.deleteIfExists(snapshot)
        }
    }

    private fun displayText(value: String): String = value.take(240).filterNot(Char::isISOControl).trim()
}
