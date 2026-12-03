package no.aura.amp.desktop.core

import no.aura.cortex.AuraGuard
import no.aura.cortex.FileSecureStorage
import java.io.File
import java.net.InetAddress

internal object DesktopStorage {
    val dataDir: File = run {
        val home = System.getProperty("user.home")
        val os = System.getProperty("os.name").lowercase()
        when {
            "mac" in os -> File(home, "Library/Application Support/AuraAmp Desktop")
            "win" in os -> File(System.getenv("APPDATA") ?: home, "AuraAmp Desktop")
            else -> File(System.getenv("XDG_DATA_HOME") ?: "$home/.local/share", "auraamp-desktop")
        }.apply { mkdirs() }
    }

    val deviceName: String = "AuraAmp " + (runCatching {
        InetAddress.getLocalHost().hostName.substringBefore('.')
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Desktop").take(28)

    private val vaults = HashMap<String, AuraGuard.SecureStorage>()

    @Synchronized
    fun vault(namespace: String): AuraGuard.SecureStorage =
        vaults.getOrPut(namespace) { FileSecureStorage(File(dataDir, "vault/$namespace")) }
}
