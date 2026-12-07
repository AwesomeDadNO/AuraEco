package no.aura.box.desktop

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import no.aura.box.jvm.*
import no.aura.connect.model.Platform
import no.aura.connect.pairing.AuraApp
import no.aura.connect.pairing.DesktopCoreBroker
import no.aura.connect.pairing.SiblingRegistration
import no.aura.connect.storage.LocalSecureStorage
import no.aura.connect.storage.SecureStorage
import java.awt.Desktop
import java.io.File
import java.net.InetAddress
import java.net.URI
import no.aura.compat.Executor
import java.util.prefs.Preferences
import javax.swing.SwingUtilities

/**
 * Desktop: the TV app's own file storage for secrets (owner-only files, as AuraCortex uses without a Keystore),
 * java.util.prefs for small settings, and playback handed to VLC (or the system's default player).
 */
internal object DesktopEnv : JvmEnv {
    private val sharedCoreProfiles = no.aura.connect.pairing.SharedCoreProfileStore()
    override fun readPeerCoreProfile() = sharedCoreProfiles.read(no.aura.connect.pairing.AuraApp.Amp)
    override fun publishCoreProfile(profile: no.aura.connect.pairing.SharedCoreProfile?) {
        val app = no.aura.connect.pairing.AuraApp.Box
        if (profile == null) sharedCoreProfiles.clear(app) else sharedCoreProfiles.publish(app, profile)
    }

    private val siblingBroker by lazy { DesktopCoreBroker(AuraApp.Box) }

    override fun offerSiblingBroker(register: suspend (AuraApp, String) -> SiblingRegistration?) {
        siblingBroker.start({ app, id ->
            if (tailnet.connectedAddress == null) return@start null
            val grant = register(app, id) ?: return@start null
            val ports = listOf("port", "device_port").mapNotNull { name ->
                grant.guardOffer[name]?.toString()?.trim('"')?.toIntOrNull()?.takeIf { it in 1..65535 }
            }.toSet()
            grant.takeIf { tailnet.setGuardPorts(ports) }
        }, tailnet::guardRoute)
    }

    override suspend fun registerFromSibling(id: String) = siblingBroker.registerFromPeer(id)

    override fun auraGuardRoute(base: String, port: Int): String? =
        tailnet.guardRoute(base, port) ?: siblingBroker.peerGuardRoute(base, port)

    override val auraGuardHello = DesktopAuraGuardHello.configured()
    val dataDir: File = run {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").lowercase()
        when {
            "mac" in os -> File(home, "Library/Application Support/AuraBox")
            "win" in os -> File(System.getenv("APPDATA") ?: home, "AuraBox")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "aurabox")
        }.apply { mkdirs() }
    }
    private val guardKeys by lazy { no.aura.connect.guard.DesktopAuraGuardKeys(dataDir, "box") }
    override val auraGuardExecutable: String? get() = guardKeys.transportPath()
    override fun auraGuardPublicKey(pin: String): ByteArray? = guardKeys.publicKey(pin)
    override fun signAuraGuardDigest(pin: String, digest: ByteArray): ByteArray? = guardKeys.sign(pin, digest)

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
    override val deviceType = when {
        "mac" in System.getProperty("os.name").lowercase() -> Platform.DESKTOP_MACOS
        "win" in System.getProperty("os.name").lowercase() -> Platform.DESKTOP_WINDOWS
        else -> Platform.DESKTOP_LINUX
    }
    private val vaults = HashMap<String, SecureStorage>()
    @Synchronized override fun vault(namespace: String): SecureStorage =
        vaults.getOrPut(namespace) {
            System.setProperty("aura.connect.storage.dir", File(dataDir, "vault").absolutePath)
            LocalSecureStorage(namespace)
        }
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
    override val mediaAccounts = VaultMediaAccountStore(vault("aura_v2_media_servers"))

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
