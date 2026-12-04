package no.aura.amp.tv

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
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
import no.aura.amp.desktop.core.MusicVideoItem
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.AuraAmpApp
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
import java.io.File

/**
 * Android TV / Google TV entry point for AuraAmp.
 * Shares 100% of the 10-foot TV UI, AuraCore/AuraSync, AuraMediaEngine Music Videos (fullscreen ExoPlayer),
 * Deezer/Eclipse HiFi, Media Servers, Spotify Import, Notifications, Browse, Equalizer, and AuraPlay v2 stack.
 */
class MainActivity : ComponentActivity() {
    private lateinit var audioEngine: AndroidTvAudioEngine
    private lateinit var auraPlay: DesktopAuraPlayGateway
    private var multicastLock: WifiManager.MulticastLock? = null
    private var activeVideo by mutableStateOf<MusicVideoItem?>(null)

    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Acquire multicast lock so UDP 47132 LAN discovery for AuraCore & AuraPlay works reliably on Android TV
        runCatching {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            multicastLock = wm?.createMulticastLock("auraamp_tv_lan")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }

        // Request Android 17+ local network permission if needed
        if (Build.VERSION.SDK_INT >= 37 &&
            checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) != PackageManager.PERMISSION_GRANTED
        ) {
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }

        val tvModel = Build.MODEL.orEmpty().trim().ifBlank { "Android TV" }
        DesktopStorage.configure(
            dataDir = File(filesDir, "auraamp"),
            deviceName = "AuraAmp $tvModel",
            openBrowser = { url -> openExternalUrl(url) },
        )

        audioEngine = AndroidTvAudioEngine(applicationContext)
        val auraCore = DesktopAuraCoreRepository()
        auraPlay = DesktopAuraPlayGateway(isTvDevice = true)
        val catalog = DesktopCatalogGateway()
        val mediaServers = DesktopMediaServersGateway()
        val playlistStore = DesktopPlaylistStore()
        val userProfileStore = DesktopUserProfileStore()
        val topWidgetStore = DesktopTopWidgetStore()
        val equalizerStore = DesktopEqualizerStore()
        val spotifyImport = DesktopSpotifyImportGateway()
        val lyricsFetcher = DesktopLyricsFetcher()

        val initialTvState = AuraDesktopState(
            isTvMode = true,
            outputDevices = listOf(
                OutputDevice(
                    id = "local_tv_audio",
                    name = "Denne TV-en ($tvModel)",
                    transport = "HDMI / eARC • Media3",
                    spec = "PCM / FLAC • Android TV",
                    active = true,
                    isLocalAudio = true,
                ),
            ),
        )

        setContent {
            // Zoom out 25% on Android TV (960x540dp -> 1280x720dp) for crisp icons & true Desktop-class real estate
            val baseDensity = LocalDensity.current
            val tvDensity = remember(baseDensity) {
                Density(
                    density = (baseDensity.density * 0.75f).coerceAtLeast(1.0f),
                    fontScale = (baseDensity.fontScale * 0.96f).coerceIn(0.85f, 1.05f),
                )
            }
            CompositionLocalProvider(LocalDensity provides tvDensity) {
                Box(modifier = Modifier.fillMaxSize()) {
                    AuraAmpApp(
                        initialState = initialTvState,
                        audioEngine = audioEngine,
                        auraCore = auraCore,
                        auraPlay = auraPlay,
                        catalog = catalog,
                        mediaServers = mediaServers,
                        playlistStore = playlistStore,
                        userProfileStore = userProfileStore,
                        topWidgetStore = topWidgetStore,
                        equalizerStore = equalizerStore,
                        spotifyImport = spotifyImport,
                        lyricsFetcher = lyricsFetcher,
                        onOpenExternalUrl = { url -> openExternalUrl(url) },
                        onPlayMusicVideo = { video -> activeVideo = video },
                        screensaverWallpaperContent = { wp -> TvLiveWallpaper(wp) },
                    )

                    activeVideo?.let { video ->
                        TvMusicVideoPlayerOverlay(
                            video = video,
                            onDismiss = { activeVideo = null },
                        )
                    }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (activeVideo == null && event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    audioEngine.togglePlayPause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    audioEngine.play()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    audioEngine.pause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    audioEngine.next()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    audioEngine.previous()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun openExternalUrl(url: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            startActivity(intent)
        }
    }

    override fun onDestroy() {
        runCatching { multicastLock?.takeIf { it.isHeld }?.release() }
        runCatching { auraPlay.stop() }
        runCatching { audioEngine.release() }
        super.onDestroy()
    }
}

@Composable
private fun TvMusicVideoPlayerOverlay(
    video: MusicVideoItem,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val videoPlayer = remember(video.streamUrl) {
        ExoPlayer.Builder(context)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                true,
            )
            .build()
            .apply {
                setMediaItem(MediaItem.fromUri(video.streamUrl))
                prepare()
                playWhenReady = true
            }
    }

    BackHandler(onBack = onDismiss)

    DisposableEffect(videoPlayer) {
        onDispose { runCatching { videoPlayer.release() } }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = videoPlayer
                    useController = true
                    keepScreenOn = true
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(horizontal = 28.dp, vertical = 22.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.62f))
                .padding(horizontal = 14.dp, vertical = 8.dp),
        ) {
            Text(
                text = "AURAMEDIAENGINE • MUSIKKVIDEO",
                color = AuraColors.Accent,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
            )
            Text(
                text = "${video.title} — ${video.artist}",
                color = Color.White,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

/**
 * Hardware-accelerated muted looping MP4 live wallpaper for Android TV Screensaver.
 * Uses [TextureView] so Compose UI overlays composite seamlessly on top, and disables audio focus
 * so it never pauses or ducks the currently playing music.
 */
@Composable
private fun TvLiveWallpaper(wallpaper: ScreensaverWallpaper) {
    val assetPath = wallpaper.assetPath ?: return
    val context = LocalContext.current
    val wallpaperPlayer = remember(assetPath) {
        ExoPlayer.Builder(context)
            .build()
            .apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
                setMediaItem(MediaItem.fromUri(Uri.parse("asset:///$assetPath")))
                prepare()
                playWhenReady = true
            }
    }

    DisposableEffect(wallpaperPlayer) {
        onDispose {
            runCatching { wallpaperPlayer.clearVideoSurface() }
            runCatching { wallpaperPlayer.release() }
        }
    }

    AndroidView(
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                wallpaperPlayer.setVideoTextureView(tv)
            }
        },
        update = { tv ->
            wallpaperPlayer.setVideoTextureView(tv)
        },
        modifier = Modifier.fillMaxSize(),
    )
}
