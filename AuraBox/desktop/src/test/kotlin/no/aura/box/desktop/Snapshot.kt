package no.aura.box.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import no.aura.box.AuraBoxApp
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders AuraBox off screen at a few window sizes and writes PNGs, for checking
 * layouts without a display: `./gradlew :desktop:snapshot`.
 * Sizes: desktop window, Android tablet (landscape), iPad (landscape) and phone width.
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/snapshots").apply { mkdirs() }
    val sizes = listOf("desktop" to (1440 to 900), "tablet" to (1280 to 800), "ipad" to (1180 to 820), "phone" to (412 to 900))
    val shots = sizes.map { (name, size) -> Triple(name, size, null as String?) } +
        listOf(Triple("music", 1440 to 900, "Music"), Triple("servers", 1280 to 800, "Servers"), Triple("settings", 1280 to 1600, "Settings"), Triple("music-phone", 412 to 900, "Music"))
    val only = System.getProperty("aura.only")
    for ((name, size, page) in shots.filter { only == null || it.first == only }) {
        val scene = ImageComposeScene(size.first * 2, size.second * 2, Density(2f)) { AuraBoxApp(DesktopPlatform, page) }
        var t = 0L
        // Let the network answer and images load: render frames for ~12 s of wall time.
        repeat(120) { i -> val start = System.nanoTime(); scene.render(t); t += 100_000_000L
            if (only != null) println("frame $i ${(System.nanoTime() - start) / 1_000_000} ms heap ${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1_000_000} MB")
            Thread.sleep(100) }
        val image = scene.render(t)
        File(out, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
        println("wrote ${File(out, "$name.png")}")
    }
    System.exit(0)
}
