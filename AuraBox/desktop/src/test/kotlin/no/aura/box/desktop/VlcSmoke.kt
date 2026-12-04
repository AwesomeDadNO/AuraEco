package no.aura.box.desktop

import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Checks video decoding headless. Run ./gradlew :desktop:vlcSmoke -Pvideo=URL. */
fun main(args: Array<String>) {
    val source = args.singleOrNull()?.takeIf { it.isNotBlank() } ?: error("Set -Pvideo to a video file or URL.")
    val factory = checkNotNull(Vlc.factory) { "libVLC could not be loaded." }
    val receivedFrame = CountDownLatch(1)
    val surface = object : BufferFormatCallback, RenderCallback {
        override fun getBufferFormat(w: Int, h: Int): BufferFormat = RV32BufferFormat(w, h)
        override fun newFormatSize(a: Int, b: Int, c: Int, d: Int) {}
        override fun allocatedBuffers(b: Array<out ByteBuffer>) {}
        override fun lock(m: MediaPlayer) {}
        override fun unlock(m: MediaPlayer) {}
        override fun display(m: MediaPlayer, b: Array<out ByteBuffer>, f: BufferFormat, w: Int, h: Int) {
            receivedFrame.countDown()
        }
    }
    val video = factory.mediaPlayers().newEmbeddedMediaPlayer()
    try {
        video.videoSurface().set(factory.videoSurfaces().newVideoSurface(surface, surface, true))
        video.audio().setVolume(0)
        check(video.media().play(source)) { "libVLC could not start the video." }
        check(receivedFrame.await(8, TimeUnit.SECONDS)) { "libVLC decoded no video frames." }
        println("libVLC: decoded a video frame")
    } finally {
        video.controls().stop()
        video.release()
        factory.release()
    }
}
