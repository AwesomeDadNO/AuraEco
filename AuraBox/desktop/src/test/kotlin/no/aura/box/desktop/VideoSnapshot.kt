package no.aura.box.desktop

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/** Renders the in-window video player (libVLC frames drawn by Compose) to a PNG: `./gradlew :desktop:videoSnapshot -Pvideo=URL`. */
fun main(args: Array<String>) {
    val factory = Vlc.factory ?: run { println("libVLC: NOT FOUND"); System.exit(1); return }
    val scene = ImageComposeScene(1280, 720, Density(1f)) { VlcVideoView(factory, no.aura.box.jvm.VideoSession("Testvideo", listOf(no.aura.box.jvm.VideoSource("Test", "", "720p") { args[0] })), false, {}, {}) }
    var t = 0L
    repeat(60) { scene.render(t); t += 100_000_000L; Thread.sleep(100) }
    val out = File(args[1]).apply { parentFile.mkdirs() }
    out.writeBytes(scene.render(t).encodeToData(EncodedImageFormat.PNG)!!.bytes)
    println("wrote $out")
    System.exit(0)
}
