package no.aura.amp.desktop.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO

/** Opens native macOS/Desktop file picker and encodes chosen image as compact <=128KB Base64 JPEG (same as AuraBox). */
object DesktopProfilePhotoPicker {
    suspend fun pickProfilePhotoBase64(): String? = withContext(Dispatchers.IO) {
        val dialog = FileDialog(null as Frame?, "Velg profilbilde", FileDialog.LOAD)
        val chosen = try {
            dialog.isVisible = true
            dialog.files.firstOrNull()
        } finally {
            dialog.dispose()
        } ?: return@withContext null

        runCatching {
            if (chosen.length() > 15_000_000L) return@runCatching null
            ImageIO.createImageInputStream(chosen).use { input ->
                val reader = ImageIO.getImageReaders(input).asSequence().firstOrNull() ?: return@runCatching null
                try {
                    reader.input = input
                    val stride = ((maxOf(reader.getWidth(0), reader.getHeight(0)) + 319) / 320).coerceAtLeast(1)
                    val params = reader.defaultReadParam.apply { setSourceSubsampling(stride, stride, 0, 0) }
                    val source = reader.read(0, params)
                    val rgb = BufferedImage(source.width, source.height, BufferedImage.TYPE_INT_RGB)
                    val g = rgb.createGraphics()
                    try {
                        g.drawImage(source, 0, 0, null)
                    } finally {
                        g.dispose()
                    }
                    val out = ByteArrayOutputStream()
                    ImageIO.write(rgb, "jpg", out)
                    val bytes = out.toByteArray()
                    if (bytes.size in 1..128_000) Base64.getEncoder().encodeToString(bytes) else null
                } finally {
                    reader.dispose()
                }
            }
        }.getOrNull()
    }
}
