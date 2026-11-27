package no.aura.box.desktop

import no.aura.box.jvm.AudioBackend
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.nio.ByteBuffer

/** Checks the bundled libVLC: plays an audio URL and decodes video frames headless. `./gradlew :desktop:vlcSmoke -Paudio=URL -Pvideo=URL`. */
fun main(args: Array<String>) {
    val factory = Vlc.factory ?: run { println("libVLC: NOT FOUND"); System.exit(1); return }
    println("libVLC: loaded")
    val audio = VlcAudio(factory)
    var playing = false
    audio.listener = object : AudioBackend.Listener {
        override fun playingChanged(p: Boolean) { playing = p }
        override fun ended() {}
        override fun error() { println("audio: ERROR") }
    }
    audio.load(args[0]); audio.play()
    Thread.sleep(5000)
    println("audio: playing=$playing position=${audio.position} ms duration=${audio.duration} ms")
    audio.stop(); audio.release()
    var frames = 0; var size = ""
    val surface = object : BufferFormatCallback, RenderCallback {
        override fun getBufferFormat(w: Int, h: Int): BufferFormat { size = "${w}x$h"; return RV32BufferFormat(w, h) }
        override fun newFormatSize(a: Int, b: Int, c: Int, d: Int) {}
        override fun allocatedBuffers(b: Array<out ByteBuffer>) {}
        override fun lock(m: MediaPlayer) {}
        override fun unlock(m: MediaPlayer) {}
        override fun display(m: MediaPlayer, b: Array<out ByteBuffer>, f: BufferFormat, w: Int, h: Int) { frames++ }
    }
    val video = factory.mediaPlayers().newEmbeddedMediaPlayer()
    video.videoSurface().set(factory.videoSurfaces().newVideoSurface(surface, surface, true))
    video.audio().setVolume(0)
    video.media().play(args[1])
    Thread.sleep(8000)
    println("video: frames=$frames size=$size")
    video.controls().stop(); video.release(); factory.release()
    System.exit(0)
}
