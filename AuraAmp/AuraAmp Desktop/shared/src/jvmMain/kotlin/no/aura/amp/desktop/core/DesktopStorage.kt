package no.aura.amp.desktop.core

import no.aura.connect.storage.SecureStorage
import java.io.File
import java.net.InetAddress
import java.util.Properties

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

    private val vaults = HashMap<String, SecureStorage>()

    @Synchronized
    fun vault(namespace: String): SecureStorage =
        vaults.getOrPut(namespace) { ScopedFileSecureStorage(File(dataDir, "vault/$namespace.properties")) }

    fun openExternalUrl(url: String): Result<Unit> = runCatching {
        val custom = openBrowserHandler
        if (custom != null) {
            custom(url)
            return@runCatching
        }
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

private class ScopedFileSecureStorage(private val file: File) : SecureStorage {
    private val lock = Any()
    private val props = Properties().also { p ->
        if (file.exists()) {
            runCatching { file.inputStream().use { p.load(it) } }
        }
    }

    override fun get(key: String): String? = synchronized(lock) { props.getProperty(key) }

    override fun put(key: String, value: String) = synchronized(lock) {
        props.setProperty(key, value)
        flushLocked()
    }

    override fun remove(key: String) = synchronized(lock) {
        props.remove(key)
        flushLocked()
    }

    override fun keys(): Set<String> = synchronized(lock) {
        props.stringPropertyNames().toSet()
    }

    private fun flushLocked() {
        runCatching {
            file.parentFile?.mkdirs()
            file.outputStream().use { props.store(it, "AuraAmp Secure Storage") }
            file.setReadable(false, false)
            file.setReadable(true, true)
            file.setWritable(false, false)
            file.setWritable(true, true)
        }
    }
}
