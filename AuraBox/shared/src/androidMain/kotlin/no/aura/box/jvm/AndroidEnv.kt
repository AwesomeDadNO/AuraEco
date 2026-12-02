package no.aura.box.jvm

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.box.resources.Res
import no.aura.cortex.AndroidKeystoreStorage
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraGuard
import no.aura.os.v2.simkl.SimklProfileTokens
import no.aura.os.v2.ultramax.KeystoreUltraCodeStore
import no.aura.os.v2.ultramax.UltraCodeStore
import java.io.File
import java.util.concurrent.Executor

/** Android (tablet/phone): Keystore-encrypted storage, Media3 for music and video, the activity for Spotify's redirect. */
class AndroidEnv(
    context: Context,
    override val deviceName: String,
    override val deviceType: AuraConnect.DeviceType,
    private val localNetworkAccess: () -> Boolean = { true },
) : JvmEnv {
    override val hasLocalNetworkAccess get() = localNetworkAccess()
    private val app = context.applicationContext
    override val tailnet: TailnetLink get() = AndroidTailnet.get(app, deviceName)
    override fun vault(namespace: String): AuraGuard.SecureStorage = AndroidKeystoreStorage(app, namespace)
    override fun prefs(namespace: String): JvmPrefs = object : JvmPrefs {
        private val p = app.getSharedPreferences(namespace, Context.MODE_PRIVATE)
        override fun getString(key: String) = p.getString(key, null)
        override fun putString(key: String, value: String?) = p.edit().apply { if (value == null) remove(key) else putString(key, value) }.commit()
    }
    override val ultraCodeStore: UltraCodeStore = KeystoreUltraCodeStore(app)
    override val simklTokens: SimklTokens = object : SimklTokens {
        private val tokens = SimklProfileTokens(app)
        override fun has(profileId: String) = tokens.has(profileId)
        override fun get(profileId: String) = tokens.get(profileId)
        override fun save(profileId: String, token: String) = tokens.save(profileId, token)
        override fun clear(profileId: String) { tokens.clear(profileId) }
    }
    override val mediaAccounts: no.aura.os.v2.mediaserver.MediaAccountStore = no.aura.os.v2.mediaserver.KeystoreMediaAccountStore(app)
    override val callbackExecutor: no.aura.compat.Executor = no.aura.compat.Executor { block -> app.mainExecutor.execute(block) }
    override val localCastAudioCache by lazy { JvmLocalCastAudioCache(File(app.cacheDir, "auraplay-audio")) }
    override fun audio(): AudioBackend = Media3Audio(app)
    override val spotify: SpotifyRedirect = AndroidSpotifyRedirect(app)
    override val remoteKeys: RemoteKeys? by lazy {
        (app as? android.app.Application)?.takeIf { deviceType == AuraConnect.DeviceType.TV }?.let(::AndroidRemoteKeys)
    }
    @Composable
    override fun RemoteHost() {
        val activity = LocalContext.current as? android.app.Activity
        LaunchedEffect(activity) { if (activity != null) (remoteKeys as? AndroidRemoteKeys)?.attach(activity) }
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    @Composable
    override fun ScreensaverVideo(resourcePath: String, modifier: Modifier) {
        val context = LocalContext.current
        val player = remember(context) {
            ExoPlayer.Builder(context).build().apply {
                volume = 0f
                repeatMode = Player.REPEAT_MODE_ONE
            }
        }
        DisposableEffect(player) { onDispose { player.release() } }
        LaunchedEffect(player, resourcePath) {
            player.setMediaItem(MediaItem.fromUri(Res.getUri(resourcePath)))
            player.prepare()
            player.play()
        }
        AndroidView({ PlayerView(it).apply {
            this.player = player
            useController = false
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            keepScreenOn = true
            isFocusable = false
        } }, modifier)
    }

    @Composable
    override fun VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit) =
        Media3VideoPlayer(session, expanded, onExpand, onClose)
}

/**
 * ExoPlayer with Jellyfin's FFmpeg audio decoders as a fallback (EXTENSION_RENDERER_MODE_ON): the device's own
 * decoders are used when they exist, FFmpeg takes DTS, TrueHD, E-AC3 and the like when they don't.
 * Video stays on the device's hardware decoders.
 */
internal fun newPlayer(context: Context): ExoPlayer =
    ExoPlayer.Builder(context, DefaultRenderersFactory(context).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        .setEnableDecoderFallback(true))
        .setAudioAttributes(AudioAttributes.DEFAULT, true).build()

/** The TV app's ExoPlayer setup for AuraAmp. */
private class Media3Audio(context: Context) : AudioBackend {
    private val player = newPlayer(context)
    override val inApp = true
    override var listener: AudioBackend.Listener? = null
    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { listener?.playingChanged(isPlaying) }
            override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) listener?.ended() }
            override fun onPlayerError(error: PlaybackException) { listener?.error() }
        })
    }
    override fun load(url: String) { player.setMediaItem(MediaItem.fromUri(url)); player.prepare() }
    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun stop() { player.stop(); player.clearMediaItems() }
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun setVolume(value: Float) { player.volume = value }
    override val position get() = player.currentPosition
    override val duration get() = player.duration.coerceAtLeast(0)
    override val seekable get() = player.isCurrentMediaItemSeekable
    override val ended get() = player.playbackState == Player.STATE_ENDED
    override val failed get() = player.playerError != null
    override fun release() = player.release()
}

/**
 * Spotify sends the browser back to auraamp://spotify/callback, the redirect already registered for AuraAmp's
 * client id. AuraBox's activity receives it (see android-tablet's manifest) and hands it to [deliver].
 */
class AndroidSpotifyRedirect(private val app: Context) : SpotifyRedirect {
    override val redirectUri = "auraamp://spotify/callback"
    override suspend fun authorize(authorizeUrl: String, timeoutMs: Long): String? {
        val wait = CompletableDeferred<String>()
        pending = wait
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(authorizeUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        return try { withTimeoutOrNull(timeoutMs) { wait.await() } } finally { if (pending === wait) pending = null }
    }
    companion object {
        @Volatile private var pending: CompletableDeferred<String>? = null
        /** Called by the activity with the redirect it received. Returns true when it was for Spotify. */
        fun deliver(uri: Uri?): Boolean {
            if (uri == null || "${uri.scheme}://${uri.host}${uri.path}" != "auraamp://spotify/callback") return false
            pending?.complete(uri.toString())
            return true
        }
    }
}
