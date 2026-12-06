package no.aura.box.desktop

import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.window.WindowDraggableArea
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.window.WindowPlacement
import no.aura.box.ui.AuraAppearance
import no.aura.box.ui.auraBackdrop
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
    private val longValues by lazy { DesktopEnv.prefs("profile_large_values") }
    private val longKeys by lazy { DesktopEnv.prefs("profile_long_keys") }
    private fun storageKey(key: String) = no.aura.compat.Sha256.hash(key.encodeToByteArray())
        .joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }
    override fun get(key: String): String? {
        if (key.length > Preferences.MAX_KEY_LENGTH) return longKeys.getString(storageKey(key))
        return when (val value = prefs.get(key, null)) {
            LARGE_VALUE -> longValues.getString(storageKey(key))
            else -> value
        }
    }
    @Synchronized
    override fun put(key: String, value: String?) {
        if (key.length > Preferences.MAX_KEY_LENGTH) {
            longKeys.putString(storageKey(key), value)
            return
        }
        val previousWasLarge = prefs.get(key, null) == LARGE_VALUE
        val needsLargeStorage = value != null && (value.length > Preferences.MAX_VALUE_LENGTH || value == LARGE_VALUE)
        if (needsLargeStorage && !longValues.putString(storageKey(key), value)) return
        if (value == null) prefs.remove(key) else prefs.put(key, if (needsLargeStorage) LARGE_VALUE else value)
        if (runCatching { prefs.flush() }.isSuccess && previousWasLarge && !needsLargeStorage) {
            longValues.putString(storageKey(key), null)
        }
    }

    private companion object { const val LARGE_VALUE = "@aurabox:profile-large-value" }
    override fun getSecret(key: String): String? = secrets.get(key) ?: super.getSecret(key)

    override fun putSecret(key: String, value: String?) {
        if (value == null) secrets.remove(key) else secrets.put(key, value)
        super.putSecret(key, null)
    }
}

internal object DesktopPlatform : AuraPlatform {
    @androidx.compose.runtime.Composable
    override fun ProfilePhotoPicker(onPhoto: (ByteArray) -> Unit) {
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        androidx.compose.material3.TextButton(onClick = {
            scope.launch {
                val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dialog = java.awt.FileDialog(null as java.awt.Frame?, "Choose profile photo", java.awt.FileDialog.LOAD)
                    val file = try {
                        dialog.isVisible = true
                        dialog.files.firstOrNull()
                    } finally { dialog.dispose() }
                    file?.let(::readProfilePhoto)
                }
                if (bytes != null) onPhoto(bytes)
            }
        }) { androidx.compose.material3.Text(no.aura.box.t("Upload photo")) }
    }

    override val device = Device.DESKTOP
    override val store: KeyValueStore = DesktopStore()
    override val hasMouse = true
    override val auraAmp: AuraAmpCompanion = DesktopAuraAmpCompanion
    override val extensions: AuraExtensions = JvmExtensions(DesktopEnv)
    override val notAvailable = listOf(
        t("Android launcher apps are available on Android devices."),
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

fun main(args: Array<String>) {
    if (args.firstOrNull() == auraGuardCheckFlag) {
        kotlin.system.exitProcess(runAuraGuardCheck(args.drop(1)))
    }
    launchAuraBox()
}

private fun launchAuraBox() = application {
    // AuraStore's developer switch (local plugins): start with AURA_DEVELOPER=1 or -Daura.developer=true.
    no.aura.box.AuraStoreDeveloper.available = System.getenv("AURA_DEVELOPER") == "1" || System.getProperty("aura.developer") == "true"
    val state = rememberWindowState(size = DpSize(1440.dp, 900.dp)).also { MainWindow.state = it }
    val mac = System.getProperty("os.name").startsWith("Mac", ignoreCase = true)
    Window(onCloseRequest = ::exitApplication, state = state, title = "AuraBox") {
        var appearance by remember { mutableStateOf(AuraAppearance.Classic) }
        SideEffect {
            window.minimumSize = java.awt.Dimension(420, 560)
            if (mac) {
                window.background = java.awt.Color(appearance.top.toArgb())
                window.rootPane.putClientProperty("apple.awt.fullWindowContent", true)
                window.rootPane.putClientProperty("apple.awt.transparentTitleBar", true)
                window.rootPane.putClientProperty("apple.awt.windowTitleVisible", false)
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (mac && state.placement != WindowPlacement.Fullscreen) {
                WindowDraggableArea(Modifier.fillMaxWidth().height(30.dp).auraBackdrop(appearance, topOnly = true)) {}
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { AuraBoxApp(DesktopPlatform, onAppearanceChanged = { appearance = it }) }
        }
    }
}

private fun readProfilePhoto(file: java.io.File): ByteArray? = runCatching {
    if (file.length() > 15_000_000) return null
    javax.imageio.ImageIO.createImageInputStream(file).use { input ->
        val reader = javax.imageio.ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return null
        try {
            reader.input = input
            val stride = ((maxOf(reader.getWidth(0), reader.getHeight(0)) + 319) / 320).coerceAtLeast(1)
            val options = reader.defaultReadParam
            options.setSourceSubsampling(stride, stride, 0, 0)
            val source = reader.read(0, options)
            val rgb = java.awt.image.BufferedImage(source.width, source.height, java.awt.image.BufferedImage.TYPE_INT_RGB)
            val graphics = rgb.createGraphics()
            try { graphics.drawImage(source, 0, 0, null) } finally { graphics.dispose() }
            val output = java.io.ByteArrayOutputStream()
            javax.imageio.ImageIO.write(rgb, "jpg", output)
            output.toByteArray().takeIf { it.size in 1..128_000 }
        } finally { reader.dispose() }
    }
}.getOrNull()
