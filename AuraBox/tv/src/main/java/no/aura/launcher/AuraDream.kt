package no.aura.launcher

import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.service.dreams.DreamService
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import java.text.DateFormat
import java.util.Date

/**
 * AuraBox ambient mode as the Android TV system screensaver (Settings → System → Ambient mode / Screen saver).
 * Plays the same looping, silent backgrounds as AuraBox's ambient mode and follows its choices
 * (Settings → Ambient mode: fixed background or change every 1/3 min), with a clock in the corner.
 */
class AuraDream : DreamService() {
    private var player: ExoPlayer? = null
    private val main = Handler(Looper.getMainLooper())
    private lateinit var clock: TextView
    private var current: String? = null

    private val clips: List<String> by lazy {
        assets.list("screensaver").orEmpty().filter { it.endsWith(".mp4") }.map { it.removeSuffix(".mp4") }.sorted()
    }
    private val prefs get() = getSharedPreferences("aura_amp_screensaver", MODE_PRIVATE)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = true
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val view = PlayerView(this).apply {
            useController = false
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            setShutterBackgroundColor(Color.BLACK)
        }
        root.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        clock = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            setShadowLayer(12f, 0f, 2f, Color.argb(160, 0, 0, 0))
        }
        root.addView(clock, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, 72, 56) })
        setContentView(root)
        player = ExoPlayer.Builder(this).build().also {
            it.volume = 0f
            it.repeatMode = Player.REPEAT_MODE_ONE
            view.player = it
        }
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        if (no.aura.box.VideoActivity.active) {
            finish()
            return
        }
        play(prefs.getString("clip", null)?.takeIf { it in clips } ?: clips.firstOrNull() ?: return)
        tick.run()
        scheduleShuffle()
    }

    override fun onDreamingStopped() {
        main.removeCallbacksAndMessages(null)
        player?.stop()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        main.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        super.onDetachedFromWindow()
    }

    private fun play(clip: String) {
        current = clip
        player?.apply {
            setMediaItem(MediaItem.fromUri(Uri.parse("asset:///screensaver/$clip.mp4")))
            prepare()
            play()
        }
    }

    /** Same rule as in AuraBox: "shuffle" minutes 0 = keep the chosen background, else change every N minutes. */
    private fun scheduleShuffle() {
        val minutes = prefs.getString("shuffle", null)?.toIntOrNull()?.takeIf { it in setOf(0, 1, 3) } ?: 1
        if (minutes <= 0 || clips.size < 2) return
        main.postDelayed({
            play(clips.filterNot { it == current }.random())
            scheduleShuffle()
        }, minutes * 60_000L)
    }

    private val tick = object : Runnable {
        override fun run() {
            clock.text = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())
            main.postDelayed(this, 15_000L)
        }
    }
}
