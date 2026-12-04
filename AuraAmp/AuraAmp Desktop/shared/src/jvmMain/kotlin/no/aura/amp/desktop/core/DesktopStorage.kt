package no.aura.amp.desktop.core

import no.aura.cortex.AuraGuard
import no.aura.cortex.FileSecureStorage
import java.io.File
import java.net.InetAddress

/**
 * Cross-JVM storage & platform bridge shared between Desktop (macOS/Win/Linux) and Android TV.
 * Android TV calls [configure] at startup in `MainActivity.onCreate` before instantiating stores.
 */
object DesktopStorage {
    @Volatile private var configuredDataDir: File? = null
    @Volatile private var configuredDeviceName: String? = null
    @Volatile var openBrowserHandler: ((String) -> Unit)? = null

    fun configure(
        dataDir: File,
        deviceName: String? = null,
        openBrowser: ((String) -> Unit)? = null,
    ) {
        dataDir.mkdirs()
        configuredDataDir = dataDir
        if (!deviceName.isNullOrBlank()) configuredDeviceName = deviceName.take(28)
        if (openBrowser != null) openBrowserHandler = openBrowser
    }

    val dataDir: File
        get() = configuredDataDir ?: run {
            val home = System.getProperty("user.home").orEmpty()
            val os = System.getProperty("os.name").orEmpty().lowercase()
            when {
                "mac" in os -> File(home, "Library/Application Support/AuraAmp Desktop")
                "win" in os -> File(System.getenv("APPDATA") ?: home, "AuraAmp Desktop")
                else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "auraamp-desktop")
            }.apply { mkdirs() }
        }

    val deviceName: String
        get() = configuredDeviceName ?: ("AuraAmp " + (runCatching {
            InetAddress.getLocalHost().hostName.substringBefore('.')
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Desktop")).take(28)

    private val vaults = HashMap<String, AuraGuard.SecureStorage>()

    @Synchronized
    fun vault(namespace: String): AuraGuard.SecureStorage =
        vaults.getOrPut(namespace) { FileSecureStorage(File(dataDir, "vault/$namespace")) }

    fun openExternalUrl(url: String): Result<Unit> = runCatching {
        val custom = openBrowserHandler
        if (custom != null) {
            custom(url)
            return@runCatching
        }
        // Desktop fallback via reflection on java.awt.Desktop (avoids compile dependency on Android)
        val opened = runCatching {
            val desktopCls = Class.forName("java.awt.Desktop")
            val isSupported = desktopCls.getMethod("isDesktopSupported").invoke(null) as Boolean
            if (isSupported) {
                val desktop = desktopCls.getMethod("getDesktop").invoke(null)
                desktopCls.getMethod("browse", java.net.URI::class.java).invoke(desktop, java.net.URI(url))
                true
            } else false
        }.getOrDefault(false)
        if (!opened) {
            ProcessBuilder("open", url).start()
        }
    }
}
