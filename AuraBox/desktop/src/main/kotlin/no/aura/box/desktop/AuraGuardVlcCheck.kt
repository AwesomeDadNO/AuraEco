package no.aura.box.desktop

import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter

private const val pauseEvent = "AURAGUARD_TEST_PAUSE"
private const val pauseAcknowledgment = "AURAGUARD_TEST_PAUSED"

internal fun checkAuraGuardVideo(helper: Path, testDirectory: Path, video: Path): Int {
    val factory = Vlc.createFactory("--intf=dummy", "--vout=dummy", "--aout=dummy")
        ?: error("AuraBox libVLC is unavailable.")
    val player = factory.mediaPlayers().newEmbeddedMediaPlayer()
    val started = CountDownLatch(1)
    val paused = CountDownLatch(1)
    player.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
        override fun playing(mediaPlayer: MediaPlayer) {
            started.countDown()
        }

        override fun paused(mediaPlayer: MediaPlayer) {
            paused.countDown()
        }
    })
    try {
        check(player.media().play(video.toString(), ":vout=dummy", ":no-audio")) { "Could not open test video." }
        check(started.await(5, TimeUnit.SECONDS)) { "Test video did not start." }
        val startupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (player.status().time() <= 0 && System.nanoTime() < startupDeadline) {
            Thread.sleep(50)
        }
        check(player.status().isPlaying && player.status().time() > 0) { "Test video did not advance." }

        val process = ProcessBuilder(helper.toString(), testDirectory.toString()).apply {
            redirectError(ProcessBuilder.Redirect.INHERIT)
            environment()["AURA_GUARD_TEST_PLAYBACK"] = "1"
            environment()["AURA_GUARD_TEST_VLC_PAUSE"] = "1"
        }.start()
        var confirmed = false
        val monitor = Thread {
            try {
                process.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (line != pauseEvent) {
                            println(line)
                            continue
                        }
                        check(!confirmed && player.status().isPlaying) { "Unexpected pause request." }
                        player.controls().setPause(true)
                        check(paused.await(3, TimeUnit.SECONDS)) { "AuraBox libVLC did not report pause." }
                        val position = player.status().time()
                        Thread.sleep(250)
                        check(position > 0 && player.status().time() == position && !player.status().isPlaying) {
                            "AuraBox video did not remain paused."
                        }
                        process.outputStream.bufferedWriter().use { writer ->
                            writer.write(pauseAcknowledgment)
                            writer.newLine()
                        }
                        confirmed = true
                    }
                }
            } catch (failure: Exception) {
                System.err.println(failure.message ?: "AuraGuard video check failed.")
                process.destroyForcibly()
            }
        }.apply {
            isDaemon = true
            name = "AuraGuard-video-check"
        }
        try {
            monitor.start()
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                System.err.println("AuraGuard video check timed out.")
                return 1
            }
            monitor.join(1000)
            if (process.exitValue() != 0 || monitor.isAlive || !confirmed) return 1
            println("AuraBox libVLC played the video and confirmed pause after an authenticated key change.")
            return 0
        } finally {
            if (process.isAlive) process.destroyForcibly()
            if (monitor.isAlive) {
                monitor.interrupt()
                monitor.join(3500)
            }
        }
    } finally {
        player.controls().stop()
        player.release()
        factory.release()
    }
}
