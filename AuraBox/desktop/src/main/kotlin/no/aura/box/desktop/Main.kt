package no.aura.box.desktop

import no.aura.box.t
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import no.aura.box.*
import no.aura.box.jvm.JvmExtensions
import java.util.prefs.Preferences

/** Settings in the OS's user preferences (macOS plist, Windows registry, ~/.java on Linux). */
private class DesktopStore : KeyValueStore {
    private val prefs = Preferences.userRoot().node("no/aura/box")
    private val secrets by lazy { DesktopEnv.vault("desktop_settings") }
    override fun get(key: String): String? = prefs.get(key, null)
    override fun put(key: String, value: String?) {
        if (value == null) prefs.remove(key) else prefs.put(key, value)
        runCatching { prefs.flush() }
    }
    override fun getSecret(key: String): String? = secrets.get(key) ?: super.getSecret(key)

    override fun putSecret(key: String, value: String?) {
        if (value == null) secrets.remove(key) else secrets.put(key, value)
        super.putSecret(key, null)
    }
}

internal object DesktopPlatform : AuraPlatform {
    override val device = Device.DESKTOP
    override val store: KeyValueStore = DesktopStore()
    override val hasMouse = true
    override val extensions: AuraExtensions = JvmExtensions(DesktopEnv)
    override val notAvailable = listOf(
        t("All apps, Live and TV channels: not available on PC/Mac."),
        t("Multiple profiles (AuraBox has one profile)."),
        t("Location for the weather: set a city in Settings (otherwise the time zone's city)."),
    )
    private val installed: Set<String> by lazy {
        val mgr = org.jetbrains.skia.FontMgr.default
        (0 until mgr.familiesCount).mapTo(HashSet()) { mgr.getFamilyName(it) }
    }
    @OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)
    override fun genreFont(typeface: String, bold: Boolean, italic: Boolean): FontFamily {
        val name = genreFontCandidates(typeface).firstOrNull { it in installed } ?: return FontFamily.SansSerif
        return FontFamily(SystemFont(name, genreFontWeight(typeface, bold), if (italic) FontStyle.Italic else FontStyle.Normal))
    }
}

fun main() = application {
    val state = rememberWindowState(size = DpSize(1440.dp, 900.dp)).also { MainWindow.state = it }
    Window(onCloseRequest = ::exitApplication, state = state, title = "AuraBox") {
        window.minimumSize = java.awt.Dimension(420, 560)
        AuraBoxApp(DesktopPlatform)
    }
}
