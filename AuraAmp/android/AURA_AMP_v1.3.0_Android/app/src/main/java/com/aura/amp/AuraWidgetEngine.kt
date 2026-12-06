package com.aura.amp

import com.aura.amp.i18n.tr

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.RemoteViews
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.aura.amp.data.PlaylistManager
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.repository.AuraCoreTls
import com.aura.amp.ui.model.Track
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shared rendering, state synchronization, artwork caching and transport action engine for all
 * three AuraAmp home-screen widgets:
 *  - Large (4x3 / 4x4 Focus / Cover Card)
 *  - Medium (4x2 Horizontal Card)
 *  - Compact (4x1 Pill / Quick Bar)
 */
object AuraWidgetEngine {
    const val ACTION_COMMAND = "com.aura.amp.WIDGET_ACTION"
    const val EXTRA_COMMAND = "command"
    const val EXTRA_OPEN_PLAYER = "com.aura.amp.OPEN_PLAYER"

    private const val PREFS = "aura_widget"
    private const val ART_FILE = "aura_widget_art.png"

    private const val KEY_TRACK_ID = "trackId"
    private const val KEY_TITLE = "title"
    private const val KEY_ARTIST = "artist"
    private const val KEY_ALBUM = "album"
    private const val KEY_COVER_URL = "coverUrl"
    private const val KEY_ORIGIN = "origin"
    private const val KEY_BADGE = "badge"
    private const val KEY_POSITION_MS = "positionMs"
    private const val KEY_DURATION_MS = "durationMs"
    private const val KEY_PLAYING = "playing"
    private const val KEY_LIKED = "liked"
    private const val KEY_ART_SOURCE = "artSource"

    private val COLOR_SURFACE = Color.parseColor("#322D2A")
    private val COLOR_PRIMARY_TEXT = Color.parseColor("#EEF3F5")
    private val COLOR_SECONDARY_TEXT = Color.parseColor("#A6A09B")
    private val COLOR_ACCENT = Color.parseColor("#FF7A00")
    private val COLOR_SCROBBLER_BG = Color.parseColor("#3A3531")
    private val COLOR_SCROBBLER_TRACK = Color.parseColor("#5E5854")
    private val COLOR_FALLBACK_ART = Color.parseColor("#3E3834")

    private val artExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "AuraWidgetArt").apply { isDaemon = true }
    }

    @Volatile private var lastLoadedArtKey: String = ""

    private val _openPlayerSignal = MutableStateFlow(0L)
    val openPlayerSignal: StateFlow<Long> = _openPlayerSignal.asStateFlow()

    fun requestOpenPlayer() {
        _openPlayerSignal.value = System.currentTimeMillis()
    }

    fun consumeOpenPlayer() {
        _openPlayerSignal.value = 0L
    }

    enum class WidgetSize { LARGE, MEDIUM, COMPACT }

    @JvmStatic
    fun hasAnyWidgets(context: Context): Boolean {
        val app = context.applicationContext
        val wm = AppWidgetManager.getInstance(app)
        return wm.getAppWidgetIds(ComponentName(app, AuraWidget::class.java)).isNotEmpty() ||
            wm.getAppWidgetIds(ComponentName(app, AuraWidgetLarge::class.java)).isNotEmpty() ||
            wm.getAppWidgetIds(ComponentName(app, AuraWidgetCompact::class.java)).isNotEmpty()
    }

    @JvmStatic
    fun refreshAll(context: Context) {
        val app = context.applicationContext
        val wm = AppWidgetManager.getInstance(app)
        for (id in wm.getAppWidgetIds(ComponentName(app, AuraWidgetLarge::class.java))) {
            draw(app, wm, id, WidgetSize.LARGE)
        }
        for (id in wm.getAppWidgetIds(ComponentName(app, AuraWidget::class.java))) {
            draw(app, wm, id, WidgetSize.MEDIUM)
        }
        for (id in wm.getAppWidgetIds(ComponentName(app, AuraWidgetCompact::class.java))) {
            draw(app, wm, id, WidgetSize.COMPACT)
        }
    }

    /** Called by AudioPlayerManager whenever the active track, cast mirror or playback state changes. */
    @JvmStatic
    fun syncFromPlayer(
        context: Context,
        track: Track?,
        playing: Boolean,
        positionMs: Long,
        durationMs: Long,
        castDeviceName: String? = null,
        localFilePath: String? = null,
    ) {
        val remote = AuraConnectManager.remote.value.takeIf { AuraConnectManager.isCasting }
        val upcoming = if (remote == null) {
            AudioPlayerManager.companionUpcoming().map { Triple(it.title, it.artist, it.coverUrl) }
        } else {
            val index = remote.index - remote.queueOffset
            if (remote.shuffle || index !in remote.queueItems.indices) emptyList()
            else remote.queueItems.drop(index + 1).take(2).map { Triple(it.title, it.artist, it.cover) }
        }
        val qCount = if (remote == null) AudioPlayerManager.queue.value.size else remote.queueItems.size
        val effDur = when {
            durationMs > 0L -> durationMs
            (track?.durationSeconds ?: 0) > 0 -> track!!.durationSeconds * 1000L
            else -> 0L
        }
        AuraAmpCompanionProvider.publish(
            title = track?.title,
            artist = track?.artist,
            playing = playing,
            artwork = track?.coverUrl,
            upcoming = upcoming,
            playlist = AudioPlayerManager.companionPlaylist,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = effDur,
            playlistCount = qCount,
        )
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (track == null) {
            prefs.edit()
                .putString(KEY_TRACK_ID, "")
                .putString(KEY_TITLE, "AURA AMP")
                .putString(KEY_ARTIST, "Ready to play")
                .putString(KEY_ALBUM, "")
                .putString(KEY_COVER_URL, "")
                .putString(KEY_ORIGIN, "")
                .putString(KEY_BADGE, "")
                .putLong(KEY_POSITION_MS, 0L)
                .putLong(KEY_DURATION_MS, 0L)
                .putBoolean(KEY_PLAYING, false)
                .putBoolean(KEY_LIKED, false)
                .putString(KEY_ART_SOURCE, "")
                .apply()
            clearArtworkFile(app)
            if (hasAnyWidgets(app)) refreshAll(app)
            return
        }

        val liked = PlaylistManager.isLiked(track.id) || track.isLiked
        val effectiveDuration = when {
            durationMs > 0L -> durationMs
            track.durationSeconds > 0 -> track.durationSeconds * 1000L
            else -> prefs.getLong(KEY_DURATION_MS, 0L)
        }
        val badge = deriveBadge(track, castDeviceName, localFilePath)
        val artSource = when {
            track.coverUrl.isNotBlank() -> track.coverUrl
            !localFilePath.isNullOrBlank() -> "localfile://$localFilePath"
            else -> ""
        }

        prefs.edit()
            .putString(KEY_TRACK_ID, track.id)
            .putString(KEY_TITLE, track.title.ifBlank { "AURA AMP" })
            .putString(KEY_ARTIST, track.artist)
            .putString(KEY_ALBUM, track.album)
            .putString(KEY_COVER_URL, track.coverUrl)
            .putString(KEY_ORIGIN, track.origin)
            .putString(KEY_BADGE, badge)
            .putLong(KEY_POSITION_MS, positionMs.coerceAtLeast(0L))
            .putLong(KEY_DURATION_MS, effectiveDuration.coerceAtLeast(0L))
            .putBoolean(KEY_PLAYING, playing)
            .putBoolean(KEY_LIKED, liked)
            .putString(KEY_ART_SOURCE, artSource)
            .apply()

        if (hasAnyWidgets(app)) refreshAll(app)
        loadArtworkAsync(app, artSource)
    }

    /** Called by AuraMediaService on playback transitions, Android Auto starts, or state changes. */
    @JvmStatic
    fun syncFromService(
        context: Context,
        title: String?,
        artist: String?,
        album: String?,
        playing: Boolean,
        positionMs: Long,
        durationMs: Long,
        artworkUri: String?,
        mediaUri: String?,
        mimeType: String?,
    ) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val resolvedTitle = title?.takeIf { it.isNotBlank() } ?: "AURA AMP"
        AuraAmpCompanionProvider.publish(
            title = title,
            artist = artist,
            playing = playing,
            artwork = artworkUri,
            positionMs = positionMs.coerceAtLeast(0L),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        val resolvedArtist = artist.orEmpty()
        val resolvedAlbum = album.orEmpty()

        val prevTitle = prefs.getString(KEY_TITLE, "") ?: ""
        val sameTrack = prevTitle.equals(resolvedTitle, ignoreCase = true) && resolvedTitle != "AURA AMP"

        val formatLabel = formatFromMimeOrUri(mimeType, mediaUri)
        val existingBadge = if (sameTrack) (prefs.getString(KEY_BADGE, "") ?: "") else ""
        val sourcePrefix = existingBadge.substringBefore(" • ").trim().ifBlank {
            val activeTrack = AudioPlayerManager.currentTrack.value
            if (activeTrack != null && activeTrack.title.equals(resolvedTitle, ignoreCase = true)) {
                sourceLabelFromOrigin(activeTrack.origin)
            } else if (mediaUri != null && mediaUri.startsWith("file://")) {
                "Local"
            } else {
                "AuraAmp"
            }
        }
        val badge = when {
            resolvedTitle == "AURA AMP" -> ""
            sourcePrefix.startsWith("AuraPlay") -> existingBadge.ifBlank { sourcePrefix }
            formatLabel.isNotBlank() -> "$sourcePrefix • $formatLabel"
            existingBadge.isNotBlank() -> existingBadge
            else -> sourcePrefix
        }

        val artSource = when {
            !artworkUri.isNullOrBlank() -> artworkUri
            sameTrack && !prefs.getString(KEY_ART_SOURCE, "").isNullOrBlank() -> prefs.getString(KEY_ART_SOURCE, "")!!
            !mediaUri.isNullOrBlank() && mediaUri.startsWith("file://") -> "localfile://${Uri.parse(mediaUri).path.orEmpty()}"
            else -> ""
        }

        val editor = prefs.edit()
            .putString(KEY_TITLE, resolvedTitle)
            .putString(KEY_ARTIST, if (resolvedTitle == "AURA AMP" && resolvedArtist.isBlank()) "Ready to play" else resolvedArtist)
            .putString(KEY_ALBUM, resolvedAlbum)
            .putString(KEY_BADGE, badge)
            .putLong(KEY_POSITION_MS, positionMs.coerceAtLeast(0L))
            .putLong(KEY_DURATION_MS, durationMs.coerceAtLeast(0L))
            .putBoolean(KEY_PLAYING, playing)
            .putString(KEY_ART_SOURCE, artSource)

        if (!sameTrack) {
            val active = AudioPlayerManager.currentTrack.value
            val trackId = if (active != null && active.title.equals(resolvedTitle, ignoreCase = true)) active.id else ""
            val liked = if (trackId.isNotBlank()) PlaylistManager.isLiked(trackId) else false
            editor.putString(KEY_TRACK_ID, trackId)
            editor.putBoolean(KEY_LIKED, liked)
        }
        editor.apply()

        if (hasAnyWidgets(app)) refreshAll(app)
        if (artSource.isNotBlank() || !sameTrack) {
            loadArtworkAsync(app, artSource)
        }
    }

    /** Lightweight periodic tick to advance the circular scrobbler ring and horizontal progress bar. */
    @JvmStatic
    fun syncProgress(context: Context, positionMs: Long, durationMs: Long, playing: Boolean) {
        val app = context.applicationContext
        if (!hasAnyWidgets(app)) return
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = if (durationMs > 0L) durationMs else prefs.getLong(KEY_DURATION_MS, 0L)
        prefs.edit()
            .putLong(KEY_POSITION_MS, safePos)
            .putLong(KEY_DURATION_MS, safeDur)
            .putBoolean(KEY_PLAYING, playing)
            .apply()
        refreshAll(app)
    }

    /** Called by PlaylistManager.toggleLike so the heart icon stays synced with the app UI. */
    @JvmStatic
    fun syncLike(context: Context, trackId: String, liked: Boolean) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val currentId = prefs.getString(KEY_TRACK_ID, "") ?: ""
        if (currentId.isNotBlank() && currentId == trackId) {
            prefs.edit().putBoolean(KEY_LIKED, liked).apply()
            if (hasAnyWidgets(app)) refreshAll(app)
        }
    }

    @JvmStatic
    fun draw(context: Context, wm: AppWidgetManager, appWidgetId: Int, defaultSize: WidgetSize) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val title = prefs.getString(KEY_TITLE, "AURA AMP")?.takeIf { it.isNotBlank() } ?: "AURA AMP"
        val artist = prefs.getString(KEY_ARTIST, "Ready to play").orEmpty()
        val album = prefs.getString(KEY_ALBUM, "").orEmpty()
        val badge = prefs.getString(KEY_BADGE, "").orEmpty()
        val positionMs = prefs.getLong(KEY_POSITION_MS, 0L).coerceAtLeast(0L)
        val durationMs = prefs.getLong(KEY_DURATION_MS, 0L).coerceAtLeast(0L)
        val playing = prefs.getBoolean(KEY_PLAYING, false)
        val liked = prefs.getBoolean(KEY_LIKED, false)

        val opts = wm.getAppWidgetOptions(appWidgetId)
        val minW = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0)
        val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)

        val effectiveSize = when {
            defaultSize == WidgetSize.MEDIUM && minH in 1..84 -> WidgetSize.COMPACT
            defaultSize == WidgetSize.MEDIUM && minH >= 190 -> WidgetSize.LARGE
            else -> defaultSize
        }
        val isNarrow = minW in 1..200

        val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val progressInt = (fraction * 1000f).roundToInt().coerceIn(0, 1000)

        val rawCover = loadCachedArtworkBitmap(app)
        val openIntent = openPlayerPendingIntent(app)

        val rv = when (effectiveSize) {
            WidgetSize.LARGE -> buildLargeRemoteViews(
                app, title, artist, album, badge, positionMs, durationMs, fraction, progressInt,
                playing, liked, isNarrow, rawCover, openIntent
            )
            WidgetSize.MEDIUM -> buildMediumRemoteViews(
                app, title, artist, fraction, progressInt, playing, liked, isNarrow, rawCover, openIntent
            )
            WidgetSize.COMPACT -> buildCompactRemoteViews(
                app, title, artist, fraction, progressInt, playing, rawCover, openIntent
            )
        }

        wm.updateAppWidget(appWidgetId, rv)
    }

    private fun buildLargeRemoteViews(
        context: Context,
        title: String,
        artist: String,
        album: String,
        badge: String,
        positionMs: Long,
        durationMs: Long,
        fraction: Float,
        progressInt: Int,
        playing: Boolean,
        liked: Boolean,
        isNarrow: Boolean,
        rawCover: Bitmap?,
        openIntent: PendingIntent,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.aura_widget_large)

        val coverBmp = renderLargeCover(context, rawCover)
        rv.setImageViewBitmap(R.id.widget_art, coverBmp)

        if (badge.isNotBlank() && !isNarrow) {
            rv.setViewVisibility(R.id.widget_badge, View.VISIBLE)
            rv.setTextViewText(R.id.widget_badge, badge)
        } else {
            rv.setViewVisibility(R.id.widget_badge, View.GONE)
        }

        if (!isNarrow) {
            rv.setViewVisibility(R.id.widget_like, View.VISIBLE)
            rv.setImageViewResource(
                R.id.widget_like,
                if (liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart_outline
            )
        } else {
            rv.setViewVisibility(R.id.widget_like, View.GONE)
        }

        rv.setTextViewText(R.id.widget_title, title)
        val subtitle = when {
            artist.isNotBlank() -> artist
            album.isNotBlank() -> album
            else -> tr("Ready to play")
        }
        rv.setTextViewText(R.id.widget_artist, subtitle)
        rv.setTextViewText(R.id.widget_time_current, formatTime(positionMs))
        rv.setTextViewText(R.id.widget_time_total, formatTime(durationMs))
        rv.setProgressBar(R.id.widget_progress, 1000, progressInt, false)

        rv.setImageViewBitmap(
            R.id.widget_play,
            renderScrobblerBitmap(context, 48f, fraction, playing, ringThicknessRatio = 0.088f)
        )

        rv.setOnClickPendingIntent(R.id.widget_root, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_art, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_bottom, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_title, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_artist, openIntent)

        rv.setOnClickPendingIntent(R.id.widget_play, commandPendingIntent(context, "toggle", 201))
        rv.setOnClickPendingIntent(R.id.widget_prev, commandPendingIntent(context, "prev", 202))
        rv.setOnClickPendingIntent(R.id.widget_next, commandPendingIntent(context, "next", 203))
        rv.setOnClickPendingIntent(R.id.widget_like, commandPendingIntent(context, "like", 204))
        return rv
    }

    private fun buildMediumRemoteViews(
        context: Context,
        title: String,
        artist: String,
        fraction: Float,
        progressInt: Int,
        playing: Boolean,
        liked: Boolean,
        isNarrow: Boolean,
        rawCover: Bitmap?,
        openIntent: PendingIntent,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.aura_widget)

        val coverBmp = renderSquareRoundedCover(context, rawCover, targetPx = 220, cornerRadiusPx = 28f)
        rv.setImageViewBitmap(R.id.widget_art, coverBmp)

        rv.setProgressBar(R.id.widget_progress, 1000, progressInt, false)
        if (!isNarrow) {
            rv.setViewVisibility(R.id.widget_like, View.VISIBLE)
            rv.setImageViewResource(
                R.id.widget_like,
                if (liked) R.drawable.ic_widget_heart_filled else R.drawable.ic_widget_heart_outline
            )
        } else {
            rv.setViewVisibility(R.id.widget_like, View.GONE)
        }

        rv.setTextViewText(R.id.widget_meta, buildMetaLine(title, artist))
        rv.setImageViewBitmap(
            R.id.widget_play,
            renderScrobblerBitmap(context, 44f, fraction, playing, ringThicknessRatio = 0.098f)
        )

        rv.setOnClickPendingIntent(R.id.widget_root, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_art, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_meta, openIntent)

        rv.setOnClickPendingIntent(R.id.widget_play, commandPendingIntent(context, "toggle", 201))
        rv.setOnClickPendingIntent(R.id.widget_prev, commandPendingIntent(context, "prev", 202))
        rv.setOnClickPendingIntent(R.id.widget_next, commandPendingIntent(context, "next", 203))
        rv.setOnClickPendingIntent(R.id.widget_like, commandPendingIntent(context, "like", 204))
        return rv
    }

    private fun buildCompactRemoteViews(
        context: Context,
        title: String,
        artist: String,
        fraction: Float,
        progressInt: Int,
        playing: Boolean,
        rawCover: Bitmap?,
        openIntent: PendingIntent,
    ): RemoteViews {
        val rv = RemoteViews(context.packageName, R.layout.aura_widget_compact)

        val coverBmp = renderSquareRoundedCover(context, rawCover, targetPx = 108, cornerRadiusPx = 20f)
        rv.setImageViewBitmap(R.id.widget_art, coverBmp)
        rv.setImageViewBitmap(
            R.id.widget_play,
            renderScrobblerBitmap(context, 36f, fraction, playing, ringThicknessRatio = 0.092f)
        )
        rv.setTextViewText(R.id.widget_meta, buildMetaLine(title, artist))
        rv.setProgressBar(R.id.widget_progress, 1000, progressInt, false)

        rv.setOnClickPendingIntent(R.id.widget_root, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_art, openIntent)
        rv.setOnClickPendingIntent(R.id.widget_meta, openIntent)

        rv.setOnClickPendingIntent(R.id.widget_play, commandPendingIntent(context, "toggle", 201))
        rv.setOnClickPendingIntent(R.id.widget_next, commandPendingIntent(context, "next", 203))
        return rv
    }

    /** Handles Play/Pause, Next, Previous, and Like taps directly without opening the full app. */
    @JvmStatic
    fun handleCommand(context: Context, cmd: String?, pendingResult: BroadcastReceiver.PendingResult?) {
        if (cmd.isNullOrBlank()) {
            pendingResult?.finish()
            return
        }
        val app = context.applicationContext

        if (cmd == "like") {
            try {
                if (PlaylistManager.likedTracks.value.isEmpty()) {
                    PlaylistManager.init(app)
                }
                val activeTrack = AudioPlayerManager.currentTrack.value ?: run {
                    val p = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    val id = p.getString(KEY_TRACK_ID, "").orEmpty()
                    val title = p.getString(KEY_TITLE, "").orEmpty()
                    if (id.isNotBlank() && title.isNotBlank() && title != "AURA AMP") {
                        Track(
                            id = id,
                            title = title,
                            artist = p.getString(KEY_ARTIST, "").orEmpty(),
                            album = p.getString(KEY_ALBUM, "").orEmpty(),
                            coverUrl = p.getString(KEY_COVER_URL, "").orEmpty(),
                            origin = p.getString(KEY_ORIGIN, "deezer").orEmpty().ifBlank { "deezer" },
                        )
                    } else null
                }
                if (activeTrack != null && activeTrack.id.isNotBlank()) {
                    val newLiked = PlaylistManager.toggleLike(app, activeTrack)
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_LIKED, newLiked).apply()
                    refreshAll(app)
                }
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
            return
        }

        // Priority 1: Active AuraPlay cast session (phone mirrors TV).
        if (AuraConnectManager.isCasting) {
            try {
                when (cmd) {
                    "toggle" -> {
                        AuraConnectManager.togglePlay()
                        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        prefs.edit().putBoolean(KEY_PLAYING, !prefs.getBoolean(KEY_PLAYING, false)).apply()
                        refreshAll(app)
                    }
                    "next" -> AuraConnectManager.next()
                    "prev" -> AuraConnectManager.previous()
                }
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
            return
        }

        // Priority 2: Active in-process AudioPlayerManager queue.
        if (AudioPlayerManager.currentTrack.value != null) {
            try {
                when (cmd) {
                    "toggle" -> AudioPlayerManager.togglePlayPause()
                    "next" -> AudioPlayerManager.next()
                    "prev" -> AudioPlayerManager.previous()
                }
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
            return
        }

        // Priority 3: Cold process / Android Auto / Media3 background service.
        val future = MediaController.Builder(
            app,
            SessionToken(app, ComponentName(app, AuraMediaService::class.java))
        ).buildAsync()
        future.addListener({
            try {
                val controller = future.get()
                if (controller.mediaItemCount == 0 && cmd == "toggle") {
                    // Nothing queued yet — open the app so the user can pick something.
                    val open = Intent(app, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(EXTRA_OPEN_PLAYER, true)
                    }
                    app.startActivity(open)
                } else {
                    when (cmd) {
                        "toggle" -> if (controller.isPlaying) controller.pause() else controller.play()
                        "next" -> if (controller.hasNextMediaItem()) controller.seekToNextMediaItem()
                        "prev" -> if (controller.hasPreviousMediaItem()) controller.seekToPreviousMediaItem()
                    }
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    val dur = controller.duration.coerceAtLeast(0L)
                    app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(KEY_PLAYING, controller.isPlaying)
                        .putLong(KEY_POSITION_MS, pos)
                        .apply { if (dur > 0L) putLong(KEY_DURATION_MS, dur) }
                        .apply()
                    refreshAll(app)
                }
                MediaController.releaseFuture(future)
            } catch (_: Exception) {
            } finally {
                pendingResult?.finish()
            }
        }, MoreExecutors.directExecutor())
    }

    // ---- Rendering helpers -----------------------------------------------------------------------------------

    private fun renderScrobblerBitmap(
        context: Context,
        sizeDp: Float,
        fraction: Float,
        playing: Boolean,
        ringThicknessRatio: Float = 0.088f,
    ): Bitmap {
        val density = context.resources.displayMetrics.density.coerceIn(2f, 3.25f)
        val px = (sizeDp * density).roundToInt().coerceIn(72, 168)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        val cx = px / 2f
        val cy = px / 2f
        val stroke = (px * ringThicknessRatio).coerceAtLeast(5f)
        val trackStroke = (stroke * 0.72f).coerceAtLeast(3.5f)
        val radius = (px / 2f) - stroke * 0.65f
        val oval = RectF(cx - radius, cy - radius, cx + radius, cy + radius)

        // Warm dark charcoal circular fill
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_SCROBBLER_BG
        }
        canvas.drawCircle(cx, cy, radius - stroke * 0.25f, bgPaint)

        // Muted full track ring (slightly thinner so the #FF7A00 progress arc reads quickly)
        val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = trackStroke
            color = COLOR_SCROBBLER_TRACK
        }
        canvas.drawOval(oval, trackPaint)

        // Bold active #FF7A00 progress arc starting at 12 o'clock
        val clamped = fraction.coerceIn(0f, 1f)
        if (clamped > 0.001f) {
            val sweep = (clamped * 360f).coerceAtLeast(5f)
            val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = stroke
                strokeCap = Paint.Cap.ROUND
                color = COLOR_ACCENT
            }
            canvas.drawArc(oval, -90f, sweep, false, progressPaint)
        }

        // Crisp white Play / Pause glyph
        val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = COLOR_PRIMARY_TEXT
        }
        if (playing) {
            val barW = px * 0.095f
            val barH = px * 0.34f
            val gap = px * 0.095f
            val corner = barW * 0.35f
            val top = cy - barH / 2f
            val bottom = cy + barH / 2f
            canvas.drawRoundRect(
                RectF(cx - gap / 2f - barW, top, cx - gap / 2f, bottom),
                corner, corner, glyphPaint
            )
            canvas.drawRoundRect(
                RectF(cx + gap / 2f, top, cx + gap / 2f + barW, bottom),
                corner, corner, glyphPaint
            )
        } else {
            val triH = px * 0.35f
            val triW = px * 0.30f
            val offsetX = px * 0.03f // optical center shift for right-pointing triangle
            val left = cx - triW / 2f + offsetX
            val right = cx + triW / 2f + offsetX
            val path = Path().apply {
                moveTo(left, cy - triH / 2f)
                lineTo(right, cy)
                lineTo(left, cy + triH / 2f)
                close()
            }
            canvas.drawPath(path, glyphPaint)
        }

        return bmp
    }

    private fun renderLargeCover(context: Context, source: Bitmap?): Bitmap {
        val base = source ?: decodeFallbackCover(context)
        val targetW = 540
        val targetH = 290
        val out = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (base != null) {
            val scale = maxOf(targetW.toFloat() / base.width, targetH.toFloat() / base.height)
            val dx = (targetW - base.width * scale) / 2f
            val dy = (targetH - base.height * scale) / 2f
            val matrix = Matrix().apply {
                setScale(scale, scale)
                postTranslate(dx, dy)
            }
            canvas.drawBitmap(base, matrix, paint)
        } else {
            canvas.drawColor(COLOR_FALLBACK_ART)
        }

        // Gentle bottom gradient fade into the #322D2A surface panel for a clean seam
        val fadePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, targetH * 0.65f, 0f, targetH.toFloat(),
                Color.TRANSPARENT,
                Color.argb(170, Color.red(COLOR_SURFACE), Color.green(COLOR_SURFACE), Color.blue(COLOR_SURFACE)),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, targetH * 0.65f, targetW.toFloat(), targetH.toFloat(), fadePaint)

        // Subtle top scrim so white heart icon & orange pill stay legible on bright covers
        val topScrim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, targetH * 0.34f,
                Color.argb(100, 12, 12, 14),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, targetW.toFloat(), targetH * 0.34f, topScrim)

        return out
    }

    private fun renderSquareRoundedCover(
        context: Context,
        source: Bitmap?,
        targetPx: Int,
        cornerRadiusPx: Float,
    ): Bitmap {
        val base = source ?: decodeFallbackCover(context)
        val out = Bitmap.createBitmap(targetPx, targetPx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val rect = RectF(0f, 0f, targetPx.toFloat(), targetPx.toFloat())

        if (base != null) {
            val scale = maxOf(targetPx.toFloat() / base.width, targetPx.toFloat() / base.height)
            val dx = (targetPx - base.width * scale) / 2f
            val dy = (targetPx - base.height * scale) / 2f
            val shader = BitmapShader(base, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                setLocalMatrix(Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(dx, dy)
                })
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                this.shader = shader
            }
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = COLOR_FALLBACK_ART }
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint)
        }
        return out
    }

    private fun buildMetaLine(title: String, artist: String): CharSequence {
        if (artist.isBlank()) {
            return SpannableString(title).apply {
                setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(COLOR_PRIMARY_TEXT), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val sep = " • "
        val full = "$title$sep$artist"
        return SpannableString(full).apply {
            setSpan(StyleSpan(Typeface.BOLD), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(COLOR_PRIMARY_TEXT), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(ForegroundColorSpan(COLOR_SECONDARY_TEXT), title.length, full.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun formatTime(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L).toInt()
        val mins = totalSec / 60
        val secs = totalSec % 60
        return String.format("%d:%02d", mins, secs)
    }

    private fun commandPendingIntent(context: Context, command: String, requestCode: Int): PendingIntent {
        val intent = Intent(context, AuraWidget::class.java).apply {
            action = ACTION_COMMAND
            putExtra(EXTRA_COMMAND, command)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun openPlayerPendingIntent(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_PLAYER, true)
        }
        return PendingIntent.getActivity(
            context,
            210,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    // ---- Source & format badge helpers -----------------------------------------------------------------------

    private fun sourceLabelFromOrigin(origin: String?): String = when (origin?.lowercase()?.trim()) {
        "amc", "auracore" -> "AuraCore"
        "local" -> "Local"
        "deezer" -> "Deezer"
        "plex" -> "Plex"
        "emby" -> "Emby"
        "jellyfin" -> "Jellyfin"
        "cast" -> "AuraPlay"
        else -> "AuraAmp"
    }

    private fun formatFromMimeOrUri(mimeType: String?, uriOrPath: String?): String {
        val mime = mimeType?.lowercase().orEmpty()
        when {
            "flac" in mime -> return "FLAC"
            "alac" in mime -> return "ALAC"
            "opus" in mime -> return "OPUS"
            "vorbis" in mime -> return "OGG"
            "mp4a" in mime || "aac" in mime -> return "AAC"
            "mpeg" in mime || "mp3" in mime -> return "MP3"
            "wav" in mime || "raw" in mime -> return "WAV"
        }
        val clean = uriOrPath?.lowercase()?.substringBefore('?').orEmpty()
        val query = uriOrPath?.lowercase()?.substringAfter('?', "").orEmpty()
        return when {
            clean.endsWith(".flac") || "format=flac" in query || "flac" in query -> "FLAC"
            clean.endsWith(".alac") -> "ALAC"
            clean.endsWith(".wav") -> "WAV"
            clean.endsWith(".opus") -> "OPUS"
            clean.endsWith(".ogg") -> "OGG"
            clean.endsWith(".m4a") || clean.endsWith(".aac") -> "AAC"
            clean.endsWith(".mp3") -> "MP3"
            clean.endsWith(".dsf") || clean.endsWith(".dff") -> "DSD"
            else -> ""
        }
    }

    private fun deriveBadge(track: Track, castDeviceName: String?, localFilePath: String?): String {
        if (track.origin == "cast" || !castDeviceName.isNullOrBlank()) {
            val dev = castDeviceName?.takeIf { it.isNotBlank() }
                ?: AuraConnectManager.connectedTo.value?.name?.takeIf { it.isNotBlank() }
            return if (dev != null) tr("AuraPlay • %s", dev) else "AuraPlay"
        }
        val source = sourceLabelFromOrigin(track.origin)
        val format = formatFromMimeOrUri(null, localFilePath ?: track.streamUrl)
        return if (format.isNotBlank()) "$source • $format" else source
    }

    // ---- Artwork cache & background loader -------------------------------------------------------------------

    private fun decodeFallbackCover(context: Context): Bitmap? =
        runCatching { BitmapFactory.decodeResource(context.resources, R.drawable.cover_headphones) }.getOrNull()

    private fun loadCachedArtworkBitmap(context: Context): Bitmap? {
        val file = File(context.filesDir, ART_FILE)
        if (!file.isFile || file.length() <= 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun clearArtworkFile(context: Context) {
        lastLoadedArtKey = ""
        runCatching { File(context.filesDir, ART_FILE).delete() }
    }

    private fun loadArtworkAsync(context: Context, source: String) {
        val app = context.applicationContext
        if (source.isBlank()) {
            if (lastLoadedArtKey.isNotEmpty() || File(app.filesDir, ART_FILE).exists()) {
                clearArtworkFile(app)
                if (hasAnyWidgets(app)) refreshAll(app)
            }
            return
        }
        if (source == lastLoadedArtKey && File(app.filesDir, ART_FILE).isFile) return
        lastLoadedArtKey = source

        artExecutor.execute {
            val decoded: Bitmap? = try {
                when {
                    source.startsWith("https://") || source.startsWith("http://") -> downloadBitmap(app, source)
                    source.startsWith("localfile://") -> extractLocalArt(source.removePrefix("localfile://"))
                    source.startsWith("file://") -> extractLocalArt(Uri.parse(source).path.orEmpty())
                    source.startsWith("/") -> extractLocalArt(source)
                    else -> null
                }
            } catch (_: Exception) {
                null
            }

            if (source != lastLoadedArtKey) return@execute

            if (decoded != null) {
                saveScaledArtwork(app, decoded)
            } else {
                runCatching { File(app.filesDir, ART_FILE).delete() }
            }
            if (hasAnyWidgets(app)) refreshAll(app)
        }
    }

    private fun downloadBitmap(context: Context, urlStr: String): Bitmap? {
        AuraCoreTls.load(context)
        var conn: HttpURLConnection? = null
        return try {
            conn = AuraCoreTls.openArtwork(URL(urlStr)).apply {
                connectTimeout = 6000
                readTimeout = 6000
            }
            if (conn.responseCode !in 200..299) return null
            if (conn.contentLengthLong > 6_000_000L) return null
            conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun extractLocalArt(path: String): Bitmap? {
        if (path.isBlank()) return null
        val file = File(path)
        if (!file.isFile || !file.canRead()) return null
        val lower = path.lowercase()
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp")) {
            return runCatching { BitmapFactory.decodeFile(path) }.getOrNull()
        }
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(path)
            val bytes = mmr.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    private fun saveScaledArtwork(context: Context, decoded: Bitmap) {
        val maxDim = 480
        val scale = min(1f, maxDim.toFloat() / maxOf(decoded.width, decoded.height).coerceAtLeast(1))
        val targetW = (decoded.width * scale).roundToInt().coerceAtLeast(1)
        val targetH = (decoded.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = if (scale < 0.99f) Bitmap.createScaledBitmap(decoded, targetW, targetH, true) else decoded
        val tmp = File(context.filesDir, "$ART_FILE.tmp")
        val dest = File(context.filesDir, ART_FILE)
        try {
            FileOutputStream(tmp).use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 92, out)
            }
            if (tmp.exists()) {
                tmp.renameTo(dest)
            }
        } catch (_: Exception) {
            runCatching { tmp.delete() }
        } finally {
            if (scaled !== decoded) scaled.recycle()
        }
    }
}
