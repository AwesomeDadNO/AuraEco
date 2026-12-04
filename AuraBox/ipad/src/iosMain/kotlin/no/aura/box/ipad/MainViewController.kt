package no.aura.box.ipad

import no.aura.box.t
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.window.ComposeUIViewController
import no.aura.box.*
import no.aura.box.jvm.JvmExtensions
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIFont
import platform.UIKit.UIViewController

/** Settings in NSUserDefaults; secrets (API keys typed by the user) in the Keychain. */
private class IpadStore(private val bridge: NativeBridge) : KeyValueStore {
    private val defaults = NSUserDefaults.standardUserDefaults
    override fun get(key: String): String? = defaults.stringForKey("aurabox.$key")
    override fun put(key: String, value: String?) {
        if (value == null) defaults.removeObjectForKey("aurabox.$key") else defaults.setObject(value, "aurabox.$key")
    }
    override fun getSecret(key: String): String? = bridge.keychainGet("no.aura.box.secrets", key)
    override fun putSecret(key: String, value: String?) {
        if (value == null) bridge.keychainRemove("no.aura.box.secrets", key) else bridge.keychainSet("no.aura.box.secrets", key, value)
    }
}

private class IpadPlatform(bridge: NativeBridge) : AuraPlatform {
    override val device = Device.IPAD
    override val store: KeyValueStore = IpadStore(bridge)
    override val hasMouse = false
    override val homeApps: AppCatalog = object : AppCatalog {
        private val shortcuts = listOf(
            AppEntry("https://tv.apple.com/", "Apple TV", null),
            AppEntry("https://www.disneyplus.com/", "Disney+", null),
            AppEntry("https://www.netflix.com/", "Netflix", null),
            AppEntry("https://tv.nrk.no/", "NRK TV", null),
            AppEntry("https://www.primevideo.com/", "Prime Video", null),
            AppEntry("https://play.tv2.no/", "TV 2 Play", null),
        )

        override suspend fun list() = shortcuts
        override fun launch(id: String): Boolean {
            val url = shortcuts.firstOrNull { it.id == id }?.let { NSURL.URLWithString(it.id) } ?: return false
            UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any>(), completionHandler = null)
            return true
        }
    }
    override val auraAmp: AuraAmpCompanion = IosAuraAmpCompanion
    // The shared AuraBox video and AuraConnect integrations.
    override val extensions: AuraExtensions = JvmExtensions(IosEnv(bridge))
    override val notAvailable = listOf(
        t("All apps, Live and TV channels: iPadOS does not provide a list of installed apps."),
        t("Multiple profiles (AuraBox has one profile)."),
        t("Finding devices automatically on the network: iPadOS only allows it with a special Apple permission. Type the address or scan the QR code instead."),
        t("Location for the weather (Core Location): set a city in Settings (otherwise the time zone's city)."),
    )
    private val installed: Set<String> by lazy {
        UIFont.familyNames.mapNotNullTo(HashSet()) { it as? String }
    }
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    override fun genreFont(typeface: String, bold: Boolean, italic: Boolean): FontFamily {
        val name = genreFontCandidates(typeface).firstOrNull { it in installed } ?: return FontFamily.SansSerif
        return FontFamily(SystemFont(name, genreFontWeight(typeface, bold), if (italic) FontStyle.Italic else FontStyle.Normal))
    }
}

/** Called from Swift (ContentView.swift) with the native services (NativeBridge.swift). */
fun MainViewController(bridge: NativeBridge): UIViewController {
    val platform = IpadPlatform(bridge)
    return ComposeUIViewController { AuraBoxApp(platform) }
}
