package no.aura.amp.desktop

import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.TrackItem
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.sin
import kotlin.system.exitProcess

/**
 * Headless smoke test that verifies bundled libVLC initializes and genuinely plays audio through [VlcAudioEngine].
 */
fun main() {
    val wav = File.createTempFile("auraamp-vlc-smoke-", ".wav")
    try {
        writeTestWav(wav, durationSec = 2.5, sampleRate = 44100)
        val engine = VlcAudioEngine()
        if (!engine.isEngineAvailable) {
            System.err.println("FAIL: libVLC is NOT available (resources.dir=${System.getProperty("compose.application.resources.dir")})")
            exitProcess(1)
        }
        println("libVLC: loaded successfully")

        val track = TrackItem(
            id = "smoke_wav",
            number = 1,
            title = "VLC Smoke Tone",
            artist = "AuraAmp",
            album = "Diagnostics",
            durationSec = 3,
            artwork = DemoCatalog.artMonochrome,
            localPath = wav.absolutePath,
            origin = "local",
        )

        engine.setQueue(listOf(track), startIndex = 0, autoPlay = true)

        var sawPlaying = false
        var maxPosMs = 0L
        var maxDurMs = 0L
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
            val st = engine.status.value
            val pos = engine.positionMs.value
            val dur = engine.durationMs.value
            if (st == PlaybackStatus.PLAYING) sawPlaying = true
            if (pos > maxPosMs) maxPosMs = pos
            if (dur > maxDurMs) maxDurMs = dur
            if (sawPlaying && maxPosMs >= 300L && maxDurMs >= 2_000L) break
            Thread.sleep(100L)
        }

        val format = engine.audioFormat.value
        println(
            "VlcSmoke result: sawPlaying=$sawPlaying, maxPosMs=$maxPosMs, maxDurMs=$maxDurMs, " +
                "format=${format.displayLabel("(pending)")}, status=${engine.status.value}, error=${engine.errorMessage.value}"
        )

        engine.pause()
        engine.release()

        if (!sawPlaying || maxPosMs <= 0L || maxDurMs < 2_000L) {
            System.err.println("FAIL: libVLC did not report active playback progress")
            exitProcess(1)
        }
        println("PASS: libVLC real audio playback verified!")
        exitProcess(0)
    } finally {
        wav.delete()
    }
}

private fun writeTestWav(file: File, durationSec: Double, sampleRate: Int) {
    val channels = 2
    val bitsPerSample = 16
    val numSamples = (durationSec * sampleRate).toInt()
    val dataSize = numSamples * channels * (bitsPerSample / 8)
    val byteRate = sampleRate * channels * (bitsPerSample / 8)
    val blockAlign = channels * (bitsPerSample / 8)

    RandomAccessFile(file, "rw").use { out ->
        out.setLength(0)
        fun writeLeInt(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
            out.write((v ushr 16) and 0xFF)
            out.write((v ushr 24) and 0xFF)
        }
        fun writeLeShort(v: Int) {
            out.write(v and 0xFF)
            out.write((v ushr 8) and 0xFF)
        }

        out.writeBytes("RIFF")
        writeLeInt(36 + dataSize)
        out.writeBytes("WAVE")
        out.writeBytes("fmt ")
        writeLeInt(16)
        writeLeShort(1) // PCM
        writeLeShort(channels)
        writeLeInt(sampleRate)
        writeLeInt(byteRate)
        writeLeShort(blockAlign)
        writeLeShort(bitsPerSample)
        out.writeBytes("data")
        writeLeInt(dataSize)

        val buf = ByteArray(dataSize)
        var off = 0
        for (i in 0 until numSamples) {
            // Very quiet 440Hz sine wave so it's audible/valid PCM without blasting speakers
            val sample = (sin(2.0 * PI * 440.0 * i / sampleRate) * 1200.0).toInt().toShort()
            for (ch in 0 until channels) {
                buf[off++] = (sample.toInt() and 0xFF).toByte()
                buf[off++] = ((sample.toInt() ushr 8) and 0xFF).toByte()
            }
        }
        out.write(buf)
    }
}
