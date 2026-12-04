package no.aura.amp.desktop

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image as SkiaImage
import org.jetbrains.skia.ImageInfo
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapters
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallbackAdapter
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer

/**
 * Pure-Compose muted, seamlessly looping MP4 live wallpaper renderer powered by libVLC's
 * [CallbackVideoSurface], composited cleanly BEHIND the Screensaver UI with zero AWT z-order issues.
 */
@Composable
fun DesktopLiveWallpaper(
    wallpaper: ScreensaverWallpaper,
    modifier: Modifier = Modifier,
) {
    val assetPath = wallpaper.assetPath ?: return
    var currentFrame by remember(assetPath) { mutableStateOf<ImageBitmap?>(null) }

    DisposableEffect(assetPath) {
        val videoFile = extractBundledWallpaper(assetPath)
        val factory = VlcRuntime.videoFactory
        if (videoFile == null || factory == null) {
            return@DisposableEffect onDispose {}
        }

        val targetW = 1280
        val targetH = 720
        val rowBytes = targetW * 4
        val frameBytes = ByteArray(rowBytes * targetH)
        val imageInfo = ImageInfo(targetW, targetH, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)

        val player = runCatching { factory.mediaPlayers().newEmbeddedMediaPlayer() }.getOrNull()
            ?: return@DisposableEffect onDispose {}

        val surface = CallbackVideoSurface(
            object : BufferFormatCallbackAdapter() {
                override fun getBufferFormat(sourceWidth: Int, sourceHeight: Int): BufferFormat =
                    RV32BufferFormat(targetW, targetH)
            },
            object : RenderCallback {
                override fun lock(mediaPlayer: MediaPlayer) = Unit
                override fun unlock(mediaPlayer: MediaPlayer) = Unit
                override fun display(
                    mediaPlayer: MediaPlayer,
                    nativeBuffers: Array<ByteBuffer>,
                    bufferFormat: BufferFormat,
                    displayWidth: Int,
                    displayHeight: Int,
                ) {
                    val buf = nativeBuffers.firstOrNull() ?: return
                    if (buf.remaining() < frameBytes.size) return
                    buf.get(frameBytes, 0, frameBytes.size)
                    runCatching {
                        val skia = SkiaImage.makeRaster(imageInfo, frameBytes, rowBytes)
                        currentFrame = skia.toComposeImageBitmap()
                    }
                }
            },
            true,
            VideoSurfaceAdapters.getVideoSurfaceAdapter(),
        )

        runCatching {
            player.videoSurface().set(surface)
            player.controls().repeat = true
            player.media().play(
                videoFile.absolutePath,
                ":no-audio",
                ":input-repeat=65535",
            )
        }

        onDispose {
            runCatching { player.controls().stop() }
            runCatching { player.release() }
        }
    }

    currentFrame?.let { bmp ->
        Image(
            bitmap = bmp,
            contentDescription = wallpaper.label,
            contentScale = ContentScale.Crop,
            modifier = modifier.fillMaxSize(),
        )
    }
}

private fun extractBundledWallpaper(assetPath: String): File? {
    val fileName = assetPath.substringAfterLast('/')
    val cacheDir = File(DesktopStorage.dataDir, "wallpapers").apply { mkdirs() }
    val target = File(cacheDir, fileName)
    if (target.isFile && target.length() > 10_000L) return target
    val stream = DesktopLiveWallpaperResourceAnchor::class.java.classLoader.getResourceAsStream(assetPath)
        ?: return null
    return runCatching {
        stream.use { input ->
            target.outputStream().use { output -> input.copyTo(output) }
        }
        target
    }.getOrNull()
}

private object DesktopLiveWallpaperResourceAnchor
