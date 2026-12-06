package no.aura.box.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.box.AuraAmpAction
import no.aura.box.AuraAmpUpcomingTrack
import no.aura.box.auraAmpArtwork
import no.aura.box.AuraAmpCompanion
import no.aura.box.AuraAmpWidgetState
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Properties
import java.util.concurrent.TimeUnit

internal object DesktopAuraAmpCompanion : AuraAmpCompanion {
    private val mac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
    private val windows = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
    private val home = Path.of(System.getProperty("user.home"))
    private const val BundleId = "no.aura.amp.desktop"
    private data class Detection(val command: List<String>?, val checkedAtNanos: Long)
    @Volatile private var detection: Detection? = null

    private val ampDataDir: Path = when {
        mac -> home.resolve("Library/Application Support/AuraAmp Desktop")
        windows -> (System.getenv("APPDATA")?.let(Path::of) ?: home).resolve("AuraAmp Desktop")
        else -> (System.getenv("XDG_DATA_HOME")?.let(Path::of) ?: home.resolve(".local/share")).resolve("auraamp-desktop")
    }

    override suspend fun installed(): Boolean = withContext(Dispatchers.IO) {
        val now = System.nanoTime()
        val previous = detection
        if (previous != null) {
            val interval = if (previous.command == null) 10 else 30
            if (now - previous.checkedAtNanos < TimeUnit.SECONDS.toNanos(interval.toLong())) {
                return@withContext previous.command != null
            }
        }
        val command = runCatching { findLaunchCommand() }.getOrNull()
        detection = Detection(command, now)
        command != null
    }

    override suspend fun widget(): AuraAmpWidgetState? = withContext(Dispatchers.IO) {
        readAuraAmpWidget(ampDataDir.resolve("companion"), System.currentTimeMillis())
    }

    override suspend fun control(action: AuraAmpAction): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val folder = ampDataDir.resolve("companion")
            if (readAuraAmpWidget(folder, System.currentTimeMillis())?.canControl != true) return@withContext false
            val requests = folder.resolve("transport")
            if (!Files.isDirectory(requests, LinkOption.NOFOLLOW_LINKS)) return@withContext false
            val pending = Files.createTempFile(requests, "pending-", ".tmp")
            try {
                Files.writeString(pending, action.command)
                Files.move(pending, pending.resolveSibling(pending.fileName.toString().removeSuffix(".tmp") + ".request"))
                true
            } finally { Files.deleteIfExists(pending) }
        }.getOrDefault(false)
    }

    override fun open(): Boolean {
        val launcher = detection?.command ?: return false
        return runCatching {
            val target = Path.of(launcher.last())
            val exists = if (mac) Files.isDirectory(target) else Files.isRegularFile(target)
            if (!exists) {
                detection = null
                return false
            }
            ProcessBuilder(launcher).redirectError(ProcessBuilder.Redirect.DISCARD)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            true
        }.getOrDefault(false)
    }

    private fun findLaunchCommand(): List<String>? {
        if (mac) {
            val names = listOf("AuraAmp Desktop.app", "AuraAmp.app")
            val appDirs = listOf(Path.of("/Applications"), home.resolve("Applications"))
            val apps = appDirs.flatMap { dir -> names.map(dir::resolve) }
            val installedApp = apps.firstOrNull(::matchesBundle) ?: commandOutput(
                listOf("/usr/bin/mdfind", "kMDItemCFBundleIdentifier == '$BundleId'"),
            ).firstNotNullOfOrNull { match -> runCatching { Path.of(match) }.getOrNull()?.takeIf(::matchesBundle) }
            return installedApp?.let { listOf("/usr/bin/open", "-a", it.toString()) }
        }

        if (windows) {
            val machineDirs = listOf("ProgramFiles", "ProgramFiles(x86)").mapNotNull { System.getenv(it)?.let(Path::of) }
            val local = System.getenv("LOCALAPPDATA")?.let(Path::of)
            val roots = machineDirs + listOfNotNull(local, local?.resolve("Programs"))
            return roots.map { it.resolve("AuraAmp Desktop/AuraAmp Desktop.exe") }
                .firstOrNull { Files.isRegularFile(it) }?.let { listOf(it.toString()) }
        }

        val packageLaunchers = listOf(
            Path.of("/opt/auraamp-desktop/bin/AuraAmp Desktop"),
            Path.of("/opt/AuraAmp Desktop/bin/AuraAmp Desktop"),
            Path.of("/usr/lib/auraamp-desktop/bin/AuraAmp Desktop"),
        )
        val pathLaunchers = System.getenv("PATH").orEmpty().split(java.io.File.pathSeparator).filter(String::isNotBlank)
            .map { Path.of(it).resolve("auraamp-desktop") }
        return (packageLaunchers + pathLaunchers).firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
            ?.let { listOf(it.toString()) }
    }

    private fun matchesBundle(path: Path): Boolean {
        val info = path.resolve("Contents/Info.plist")
        return Files.isRegularFile(info) &&
            commandOutput(listOf("/usr/bin/plutil", "-extract", "CFBundleIdentifier", "raw", "-o", "-", info.toString()))
                .firstOrNull() == BundleId
    }

    private fun commandOutput(args: List<String>): List<String> {
        val process = ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start()
        try {
            if (!process.waitFor(2, TimeUnit.SECONDS) || process.exitValue() != 0) return emptyList()
            return process.inputStream.bufferedReader().useLines { lines -> lines.take(16).toList() }
        } finally {
            process.destroyForcibly()
        }
    }
}

internal fun readAuraAmpWidget(folder: Path, nowMillis: Long): AuraAmpWidgetState? = runCatching {
    val snapshot = folder.resolve("now-playing.properties")
    if (!Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS) ||
        !Files.isRegularFile(snapshot, LinkOption.NOFOLLOW_LINKS)) return null
    val content = Files.newInputStream(snapshot, LinkOption.NOFOLLOW_LINKS).use { it.readNBytes(24_577) }
    if (content.size > 24_576) return null
    val fields = Properties().apply { content.inputStream().use(::load) }
    if (fields.getProperty("version") !in setOf("1", "2")) return null
    val publishedAt = fields.getProperty("publishedAtMs")?.toLongOrNull() ?: return null
    if (publishedAt <= 0 || publishedAt > nowMillis || nowMillis - publishedAt > 12_000) return null
    val title = fields.getProperty("title", "").take(240).filterNot(Char::isISOControl).trim()
    if (title.isBlank()) return null
    val artist = fields.getProperty("artist", "").take(240).filterNot(Char::isISOControl).trim()
    val playing = fields.getProperty("playing")?.toBooleanStrictOrNull() ?: return null
    val positionMs = fields.getProperty("positionMs")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    val durationMs = fields.getProperty("durationMs")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
    val playlistCount = fields.getProperty("playlistCount")?.toIntOrNull()?.coerceAtLeast(0) ?: 0
    fun text(key: String) = fields.getProperty(key, "").take(240).filterNot(Char::isISOControl).trim()
    val upcoming = (1..2).mapNotNull { index ->
        val track = text("next$index.title").takeIf(String::isNotBlank) ?: return@mapNotNull null
        val trackDur = fields.getProperty("next$index.durationMs")?.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
        AuraAmpUpcomingTrack(track, text("next$index.artist"), auraAmpArtwork(fields.getProperty("next$index.artwork")), trackDur)
    }
    AuraAmpWidgetState(
        title = title,
        artist = artist,
        playing = playing,
        artwork = auraAmpArtwork(fields.getProperty("artwork")),
        canControl = fields.getProperty("transport") == "1",
        upcoming = upcoming,
        playlist = text("playlist").ifBlank { null },
        positionMs = positionMs,
        durationMs = durationMs,
        playlistTrackCount = playlistCount,
    )
}.getOrNull()
