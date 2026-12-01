package no.aura.box.desktop

import no.aura.box.t
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import no.aura.box.jvm.*
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraGuard
import no.aura.cortex.FileSecureStorage
import java.awt.Desktop
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import no.aura.compat.Executor
import java.util.prefs.Preferences
import javax.swing.SwingUtilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Desktop: the TV app's own file storage for secrets (owner-only files, as AuraCortex uses without a Keystore),
 * java.util.prefs for small settings, and playback handed to VLC (or the system's default player).
 */
internal object DesktopEnv : JvmEnv {
    val dataDir: File = run {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").lowercase()
        when {
            "mac" in os -> File(home, "Library/Application Support/AuraBox")
            "win" in os -> File(System.getenv("APPDATA") ?: home, "AuraBox")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "aurabox")
        }.apply { mkdirs() }
    }
    // Built-in Tailscale: the helper ships as an app resource; jpackage drops its executable bit, so it is
    // copied to the data folder once per version and made executable there.
    override val tailnet: no.aura.box.jvm.TailnetLink by lazy {
        no.aura.box.jvm.TailnetHelper(::tailnetBinary, File(dataDir, "tailscale"), vault("aura_tailnet"), deviceName)
    }
    private fun tailnetBinary(): File? {
        val resource = System.getProperty("compose.application.resources.dir")?.let { File(it, "aurabox-tailscale") }
            ?.takeIf(File::isFile) ?: return null
        val dir = File(dataDir, "tailscale").apply { mkdirs() }
        val exe = File(dir, "aurabox-tailscale")
        if (exe.isFile && exe.canExecute() && exe.length() == resource.length()) return exe
        val staged = File.createTempFile("aurabox-tailscale-", ".tmp", dir)
        return try {
            resource.copyTo(staged, overwrite = true)
            if (!staged.setExecutable(true, true)) return null
            java.nio.file.Files.move(staged.toPath(), exe.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            exe
        } catch (_: Exception) { null } finally { staged.delete() }
    }

    override val deviceName = "AuraBox " + (runCatching { InetAddress.getLocalHost().hostName.substringBefore('.') }.getOrNull() ?: "PC").take(30)
    override val deviceType = AuraConnect.DeviceType.DESKTOP
    private val vaults = HashMap<String, AuraGuard.SecureStorage>()
    @Synchronized override fun vault(namespace: String): AuraGuard.SecureStorage =
        vaults.getOrPut(namespace) { FileSecureStorage(File(dataDir, "vault/$namespace")) }
    override fun prefs(namespace: String): JvmPrefs = object : JvmPrefs {
        private val node = Preferences.userRoot().node("no/aura/box/$namespace")
        override fun getString(key: String): String? = node.get(key, null)
        override fun putString(key: String, value: String?): Boolean {
            return runCatching {
                if (value == null) node.remove(key) else if (value.length > Preferences.MAX_VALUE_LENGTH || value == "@file") {
                    val dir = File(dataDir, "prefs").apply { mkdirs() }
                    val destination = File(dir, "$namespace.$key")
                    val temp = File.createTempFile("pref-", ".tmp", dir)
                    try {
                        temp.writeText(value)
                        java.nio.file.Files.move(temp.toPath(), destination.toPath(),
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                    } finally { temp.delete() }
                    node.put(key, "@file")
                } else node.put(key, value)
                node.flush()
                true
            }.getOrDefault(false)
        }
    }.let { base ->
        object : JvmPrefs by base {
            override fun getString(key: String): String? = base.getString(key)?.let {
                if (it == "@file") runCatching { File(dataDir, "prefs/$namespace.$key").readText() }.getOrNull() else it
            }
        }
    }
    override val ultraCodeStore = VaultUltraCodeStore(vault("aura_v2_ultramax"))
    override val simklTokens = VaultSimklTokens(vault("aura_v2_simkl_tokens"))
    override val callbackExecutor = Executor { block -> SwingUtilities.invokeLater(block) }
    override val localCastAudioCache by lazy { no.aura.box.jvm.JvmLocalCastAudioCache(File(dataDir, "cache/auraplay-audio")) }
    override fun audio(): AudioBackend = Vlc.factory?.let(::VlcAudio) ?: ExternalAudio
    override val mediaAccounts = VaultMediaAccountStore(vault("aura_v2_media_servers"))
    override val spotify: SpotifyRedirect = LoopbackSpotifyRedirect

    @Composable
    override fun ScreensaverVideo(resourcePath: String, modifier: androidx.compose.ui.Modifier) =
        VlcScreensaver(resourcePath, modifier)

    override fun setMusicFullscreen(enabled: Boolean) = MainWindow.fullscreen(enabled)

    @Composable
    override fun VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) {
        val vlc = Vlc.factory
        if (vlc != null) { VlcVideoView(vlc, session, expanded, onExpand, onClose); return }
        val title = session.title
        LaunchedEffect(session) { session.sources.firstOrNull()?.resolve()?.let(::openExternally) }
        AlertDialog(onDismissRequest = onClose, title = { Text(title) },
            text = { Text("libVLC ble ikke funnet, så videoen åpnes i systemets standardspiller. Installer VLC (videolan.org) eller bruk et bygg med innebygd libVLC.") },
            confirmButton = { androidx.compose.material3.TextButton(onClose) { Text("OK") } })
    }
}

/** Opens a stream in VLC when installed, else with the system's default handler. The URL is never logged. */
internal fun openExternally(url: String) {
    val os = System.getProperty("os.name").lowercase()
    val vlc = when {
        "mac" in os -> File("/Applications/VLC.app").takeIf { it.exists() }?.let { listOf("open", "-a", "VLC", url) }
        "win" in os -> listOf(System.getenv("ProgramFiles") + "\\VideoLAN\\VLC\\vlc.exe", System.getenv("ProgramFiles(x86)") + "\\VideoLAN\\VLC\\vlc.exe")
            .firstOrNull { File(it).exists() }?.let { listOf(it, url) }
        else -> listOf("/usr/bin/vlc", "/snap/bin/vlc").firstOrNull { File(it).exists() }?.let { listOf(it, url) }
    }
    if (vlc != null && runCatching { ProcessBuilder(vlc).start() }.isSuccess) return
    runCatching { Desktop.getDesktop().browse(URI(url)) }
}

/** Desktop music goes to an external player: AuraBox knows nothing about position or the end of the track. */
private object ExternalAudio : AudioBackend {
    override val inApp = false
    override var listener: AudioBackend.Listener? = null
    override fun load(url: String) = openExternally(url)
    override fun play() {}
    override fun pause() {}
    override fun stop() {}
    override fun seekTo(ms: Long) {}
    override val position = 0L
    override val duration = 0L
    override val seekable = false
    override val ended = false
    override val failed = false
    override fun release() {}
}

/** Spotify's loopback redirect (as in AuraMusicEngine's SpotifyImport.CALLBACK): a one-shot local listener on port 8765. */
private object LoopbackSpotifyRedirect : SpotifyRedirect {
    override val redirectUri = "http://127.0.0.1:8765/callback"
    override suspend fun authorize(authorizeUrl: String, timeoutMs: Long): String? = withContext(Dispatchers.IO) {
        ServerSocket(8765, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            server.soTimeout = timeoutMs.toInt()
            runCatching { Desktop.getDesktop().browse(URI(authorizeUrl)) }
            val socket = runCatching { server.accept() }.getOrNull() ?: return@withContext null
            socket.use { s ->
                val line = s.getInputStream().bufferedReader().readLine().orEmpty()   // GET /callback?code=…&state=… HTTP/1.1
                val path = line.split(' ').getOrNull(1).orEmpty()
                val page = "<html><body style='font-family:sans-serif;background:#080E12;color:#fff'><h2>AuraBox</h2><p>${t("Spotify is connected. You can close this tab.")}</p></body></html>"
                s.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${page.toByteArray().size}\r\nConnection: close\r\n\r\n$page").toByteArray())
                if (path.startsWith("/callback")) "http://127.0.0.1:8765$path" else null
            }
        }
    }
}
