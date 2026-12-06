package no.aura.amp.tv

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import no.aura.amp.desktop.core.CompanionTrack
import no.aura.amp.desktop.core.nextCompanionTracks
import no.aura.amp.desktop.model.RepeatMode
import kotlinx.coroutines.launch
import no.aura.amp.desktop.audio.PlaybackStatus
import no.aura.amp.desktop.core.DesktopAuraCoreRepository
import no.aura.amp.desktop.core.DesktopAuraPlayGateway
import no.aura.amp.desktop.core.DesktopCatalogGateway
import no.aura.amp.desktop.core.DesktopEqualizerStore
import no.aura.amp.desktop.core.DesktopLyricsFetcher
import no.aura.amp.desktop.core.DesktopMediaServersGateway
import no.aura.amp.desktop.core.DesktopPlaylistStore
import no.aura.amp.desktop.core.DesktopSpotifyImportGateway
import no.aura.amp.desktop.core.DesktopStorage
import no.aura.amp.desktop.core.DesktopTopWidgetStore
import no.aura.amp.desktop.core.DesktopUserProfileStore
import java.io.File

/**
 * Process-scoped singleton holding AuraAmp TV's audio engine, AuraConnect/AuraPlay node, and stores
 * so music playback continues system-wide even when the user closes [MainActivity] or switches apps.
 */
class AuraAmpTvRuntime private constructor(private val appContext: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var multicastLock: WifiManager.MulticastLock? = null

    val audioEngine: AndroidTvAudioEngine
    val auraCore: DesktopAuraCoreRepository
    val auraPlay: DesktopAuraPlayGateway
    val catalog: DesktopCatalogGateway
    val mediaServers: DesktopMediaServersGateway
    val playlistStore: DesktopPlaylistStore
    val userProfileStore: DesktopUserProfileStore
    val topWidgetStore: DesktopTopWidgetStore
    val equalizerStore: DesktopEqualizerStore
    val spotifyImport: DesktopSpotifyImportGateway
    val lyricsFetcher: DesktopLyricsFetcher

    @Volatile
    var isVideoPlaying: Boolean = false

    init {
        val tvModel = Build.MODEL.orEmpty().trim().ifBlank { "Android TV" }
        DesktopStorage.configure(
            dataDir = File(appContext.filesDir, "auraamp"),
            deviceName = "AuraAmp $tvModel",
            openBrowser = { url -> openExternalUrl(appContext, url) },
        )

        runCatching {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("auraamp_tv_lan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        audioEngine = AndroidTvAudioEngine(appContext)
        auraCore = DesktopAuraCoreRepository(
            guardEndpoint = no.aura.connect.guard.AuraGuardEndpoint(
                no.aura.connect.guard.AuraGuardProcess(java.io.File(appContext.applicationInfo.nativeLibraryDir, "libauraguard_client.so")),
                { pin -> no.aura.connect.guard.AndroidAuraGuardKey.open(appContext, pin).publicKeySpki() },
                { pin, digest -> no.aura.connect.guard.AndroidAuraGuardKey.open(appContext, pin).signSha256Digest(digest) },
            ),
        )
        auraPlay = DesktopAuraPlayGateway(isTvDevice = true)
        catalog = DesktopCatalogGateway()
        mediaServers = DesktopMediaServersGateway()
        playlistStore = DesktopPlaylistStore()
        userProfileStore = DesktopUserProfileStore()
        topWidgetStore = DesktopTopWidgetStore()
        equalizerStore = DesktopEqualizerStore()
        spotifyImport = DesktopSpotifyImportGateway()
        lyricsFetcher = DesktopLyricsFetcher()

        wireCompanionAndBackgroundService()
    }

    private fun wireCompanionAndBackgroundService() {
        AuraAmpCompanionProvider.handleAction = { action ->
            if (!isVideoPlaying) {
                val remote = auraPlay.connectedDevice.value != null
                when (action) {
                    "play" -> if (remote) auraPlay.play() else audioEngine.play()
                    "pause" -> if (remote) auraPlay.pause() else audioEngine.pause()
                    "next" -> if (remote) auraPlay.next() else audioEngine.next()
                    "previous" -> if (remote) auraPlay.previous() else audioEngine.previous()
                    else -> Unit
                }
            }
        }

        scope.launch {
            val localUpcoming = combine(audioEngine.queue, audioEngine.currentTrack, audioEngine.repeatMode, audioEngine.shuffle) { queue, track, repeat, shuffle ->
                if (shuffle || repeat == RepeatMode.ONE) emptyList()
                else nextCompanionTracks(queue, queue.indexOfFirst { it.id == track?.id }, repeat == RepeatMode.ALL)
                    .map { CompanionTrack(it.title, it.artist, it.coverUrl, it.durationSec * 1000L) }
            }
            combine(localUpcoming, auraPlay.connectedDevice, auraPlay.remoteState) { local, device, remote ->
                AuraAmpCompanionProvider.upcoming = if (device == null) local
                    else if (remote == null || remote.shuffle || remote.repeatMode == RepeatMode.ONE) emptyList()
                    else nextCompanionTracks(remote.queueItems, remote.index, remote.repeatMode == RepeatMode.ALL)
                        .map { CompanionTrack(it.title, it.artist, it.coverUrl) }
            }.collect {}
        }

        scope.launch {
            combine(
                audioEngine.currentTrack,
                audioEngine.status,
                audioEngine.positionMs,
                audioEngine.durationMs,
                auraPlay.connectedDevice,
            ) { track, status, posMs, durMs, device ->
                val remote = auraPlay.remoteState.value
                val activePlaying = status == PlaybackStatus.PLAYING || status == PlaybackStatus.BUFFERING
                if (device != null) {
                    AuraAmpCompanionProvider.publish(
                        title = remote?.title,
                        artist = remote?.artist,
                        playing = remote?.playing == true,
                        artwork = remote?.coverUrl,
                        positionMs = remote?.positionMs ?: 0L,
                        durationMs = remote?.durationMs ?: 0L,
                    )
                } else {
                    val resolvedDur = durMs.takeIf { it > 0L } ?: ((track?.durationSec ?: 0) * 1000L)
                    AuraAmpCompanionProvider.publish(
                        title = track?.title,
                        artist = track?.artist,
                        playing = activePlaying,
                        artwork = track?.coverUrl,
                        positionMs = posMs,
                        durationMs = resolvedDur,
                    )
                }
                if (activePlaying && track != null) {
                    AuraTvPlaybackService.syncNotification(appContext, track.title, track.artist, playing = true)
                } else if (track != null && status == PlaybackStatus.PAUSED) {
                    AuraTvPlaybackService.syncNotification(appContext, track.title, track.artist, playing = false)
                }
            }.collect {}
        }
    }

    companion object {
        @Volatile
        private var instance: AuraAmpTvRuntime? = null

        fun get(context: Context): AuraAmpTvRuntime =
            instance ?: synchronized(this) {
                instance ?: AuraAmpTvRuntime(context.applicationContext).also { instance = it }
            }

        fun openExternalUrl(context: Context, url: String) {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }
}

/**
 * Foreground MediaPlayback Service keeping AuraAmp TV's audio engine alive system-wide
 * even when the user returns to the Android TV Home screen, opens AuraBox, or closes AuraAmp TV.
 */
class AuraTvPlaybackService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val runtime = AuraAmpTvRuntime.get(applicationContext)
        when (intent?.action) {
            ACTION_TOGGLE -> runtime.audioEngine.togglePlayPause()
            ACTION_NEXT -> runtime.audioEngine.next()
            ACTION_PREV -> runtime.audioEngine.previous()
            ACTION_STOP -> {
                runtime.audioEngine.pause()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val title = intent?.getStringExtra(EXTRA_TITLE)
            ?: runtime.audioEngine.currentTrack.value?.title
            ?: "AuraAmp"
        val artist = intent?.getStringExtra(EXTRA_ARTIST)
            ?: runtime.audioEngine.currentTrack.value?.artist
            ?: "Playing in background"
        val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true)
            ?: (runtime.audioEngine.status.value == PlaybackStatus.PLAYING)

        val notification = buildNotification(title, artist, playing)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_STICKY
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java) ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "AuraAmp Playback", NotificationManager.IMPORTANCE_LOW).apply {
                        description = "System-wide background music playback"
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun buildNotification(title: String, artist: String, playing: Boolean): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        fun actionIntent(action: String, reqCode: Int) = PendingIntent.getService(
            this,
            reqCode,
            Intent(this, AuraTvPlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }

        return builder
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openIntent)
            .setOngoing(playing)
            .addAction(Notification.Action.Builder(null, "Prev", actionIntent(ACTION_PREV, 1)).build())
            .addAction(Notification.Action.Builder(null, if (playing) "Pause" else "Play", actionIntent(ACTION_TOGGLE, 2)).build())
            .addAction(Notification.Action.Builder(null, "Next", actionIntent(ACTION_NEXT, 3)).build())
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "auraamp_tv_playback"
        private const val NOTIFICATION_ID = 47133
        private const val ACTION_TOGGLE = "no.aura.amp.tv.action.TOGGLE"
        private const val ACTION_NEXT = "no.aura.amp.tv.action.NEXT"
        private const val ACTION_PREV = "no.aura.amp.tv.action.PREV"
        private const val ACTION_STOP = "no.aura.amp.tv.action.STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_ARTIST = "artist"
        private const val EXTRA_PLAYING = "playing"

        fun syncNotification(context: Context, title: String, artist: String, playing: Boolean) {
            runCatching {
                val intent = Intent(context, AuraTvPlaybackService::class.java)
                    .putExtra(EXTRA_TITLE, title)
                    .putExtra(EXTRA_ARTIST, artist)
                    .putExtra(EXTRA_PLAYING, playing)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }
    }
}
