package no.aura.amp.desktop.core

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.attribute.PosixFilePermissions
import java.util.Properties
import java.util.UUID

/** Playback metadata and transport requests for AuraBox, scoped to the current desktop user. */
class AuraBoxNowPlayingPublisher {
    private val folder = DesktopStorage.dataDir.toPath().resolve("companion")
    private val transport = folder.resolve("transport")
    private val snapshot = folder.resolve("now-playing.properties")
    private val writer = UUID.randomUUID().toString()

    @Synchronized
    fun publish(
        title: String,
        artist: String,
        playing: Boolean,
        artwork: String,
        shelf: CompanionShelf,
        positionMs: Long = 0L,
        durationMs: Long = 0L,
    ) {
        runCatching {
            if (Files.notExists(folder, LinkOption.NOFOLLOW_LINKS)) {
                val posix = Files.getFileStore(folder.parent).supportsFileAttributeView("posix")
                val privatePermissions = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))
                if (posix) Files.createDirectory(folder, privatePermissions) else Files.createDirectory(folder)
            }
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) return
            if (Files.notExists(transport, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(transport)
            val temporary = Files.createTempFile(folder, "playing-", ".tmp")
            try {
                val fields = Properties().apply {
                    setProperty("version", "2")
                    setProperty("writer", writer)
                    setProperty("publishedAtMs", System.currentTimeMillis().toString())
                    setProperty("title", displayText(title))
                    setProperty("artist", displayText(artist))
                    setProperty("playing", playing.toString())
                    setProperty("positionMs", positionMs.coerceAtLeast(0L).toString())
                    setProperty("durationMs", durationMs.coerceAtLeast(0L).toString())
                    if (Files.isDirectory(transport, LinkOption.NOFOLLOW_LINKS)) setProperty("transport", "1")
                    if ((artwork.startsWith("https://", ignoreCase = true) || artwork.startsWith("http://", ignoreCase = true)) && artwork.length <= 2048) {
                        setProperty("artwork", artwork)
                    }
                    shelf.playlist?.let { setProperty("playlist", displayText(it)) }
                    if (shelf.playlistCount > 0) setProperty("playlistCount", shelf.playlistCount.toString())
                    shelf.upcoming.take(2).forEachIndexed { index, track ->
                        val prefix = "next${index + 1}"
                        setProperty("$prefix.title", displayText(track.title))
                        setProperty("$prefix.artist", displayText(track.artist))
                        if (track.durationMs > 0L) setProperty("$prefix.durationMs", track.durationMs.toString())
                        if ((track.artwork.startsWith("https://", ignoreCase = true) || track.artwork.startsWith("http://", ignoreCase = true)) && track.artwork.length <= 2048) {
                            setProperty("$prefix.artwork", track.artwork)
                        }
                    }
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

    fun takeTransport(): String? = runCatching {
        if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) ||
            !Files.isDirectory(transport, LinkOption.NOFOLLOW_LINKS)) return null
        val file = Files.newDirectoryStream(transport, "pending-*.request").use { entries ->
            entries.minByOrNull { Files.getLastModifiedTime(it, LinkOption.NOFOLLOW_LINKS).toMillis() }
        } ?: return null
        try {
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
            val age = System.currentTimeMillis() - Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).toMillis()
            if (age !in 0..5_000L) return null
            Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(9).decodeToString() }
                .takeIf { it in setOf("play", "pause", "previous", "next") }
        } finally { Files.deleteIfExists(file) }
    }.getOrNull()

    @Synchronized
    fun clear() {
        runCatching {
            if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) ||
                !Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)) return
            val current = Files.newInputStream(snapshot, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(24_577) }
            if (current.size > 24_576) return
            val fields = Properties().apply { current.inputStream().use(::load) }
            if (fields.getProperty("writer") == writer) Files.deleteIfExists(snapshot)
        }
    }

    private fun displayText(value: String): String = value.take(240).filterNot(Char::isISOControl).trim()
}
