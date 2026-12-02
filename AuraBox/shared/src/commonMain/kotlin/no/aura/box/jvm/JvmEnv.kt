package no.aura.box.jvm

import androidx.compose.runtime.Composable
import no.aura.box.resources.Res
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraGuard
import no.aura.os.v2.ultramax.UltraCodeStore
import no.aura.compat.Executor

/**
 * What the TV app's integrations (AuraConnect, AMC, AuraAmp, SIMKL, Spotify, UltraMax) need from the device. The Android
 * tablet passes Keystore-backed storage, Media3 players and a main-thread executor; the desktop passes file storage and
 * hands playback to an external player.
 */
interface JvmEnv {
    val hasLocalNetworkAccess: Boolean get() = true
    /** Built-in Tailscale (desktop, Android); null where the platform has none. */
    val tailnet: TailnetLink? get() = null
    fun auraCoreRoute(base: String): String? = tailnet?.route(base)
    suspend fun startAuraTailnet() { tailnet?.start() }
    fun tailnetInvite(): String? = tailnet?.invite()
    suspend fun applyTailnetInvite(data: String): Boolean = tailnet?.acceptInvite(data) ?: false
    val deviceName: String
    val deviceType: AuraConnect.DeviceType
    /** Encrypted key/value storage for one area (Android Keystore on the tablet). */
    fun vault(namespace: String): AuraGuard.SecureStorage
    /** Plain small settings for one area (playlist lists and such). */
    fun prefs(namespace: String): JvmPrefs
    val ultraCodeStore: UltraCodeStore
    val simklTokens: SimklTokens
    /** Plex/Jellyfin/Emby sign-ins (encrypted on Android). */
    val mediaAccounts: no.aura.os.v2.mediaserver.MediaAccountStore
    /** Where AuraConnect callbacks run: the UI thread. */
    val callbackExecutor: Executor
    fun audio(): AudioBackend
    val localCastAudioCache: LocalCastAudioCache? get() = null
    /** Video inside the app (UltraMax, Plex/Jellyfin/Emby). [url] is never shown or logged. [expanded] = fullscreen. */
    @Composable fun VideoPlayer(session: VideoSession, expanded: Boolean, onExpand: (Boolean) -> Unit, onClose: () -> Unit)
    @Composable fun ScreensaverVideo(resourcePath: String, modifier: androidx.compose.ui.Modifier) {}
    fun setMusicFullscreen(enabled: Boolean) {}
    val spotify: SpotifyRedirect
    /** The TV's own keys, steered from a phone, tablet or computer over AuraConnect; null where this device is the remote. */
    val remoteKeys: RemoteKeys? get() = null
    /** Drawn once by the app shell, so [remoteKeys] knows the screen it presses keys on. */
    @Composable fun RemoteHost() {}
}

/** Presses keys and types text on this device for a paired remote (key names are AuraRemoteKey's). */
interface RemoteKeys {
    fun press(key: String, hold: Boolean): Boolean
    fun type(text: String): Boolean
    /** A short name for what is on screen, or null. */
    fun showing(): String? = null
}

/** Cache a verified phone-local AuraPlay source and return a local playback URL. */
interface LocalCastAudioCache {
    suspend fun load(senderId: String, ref: String, open: suspend () -> String?): String?
}

object ScreensaverResources {
    fun uri(path: String): String = Res.getUri(path)
    suspend fun bytes(path: String): ByteArray = Res.readBytes(path)
}

interface JvmPrefs {
    fun getString(key: String): String?
    fun putString(key: String, value: String?): Boolean
    fun getBoolean(key: String, default: Boolean): Boolean = getString(key)?.toBooleanStrictOrNull() ?: default
    fun putBoolean(key: String, value: Boolean) = putString(key, value.toString())
}

/** SIMKL user tokens per profile (same contract as the TV app's SimklProfileTokens). */
interface SimklTokens {
    fun has(profileId: String): Boolean
    fun get(profileId: String): String?
    fun save(profileId: String, token: String): Boolean
    fun clear(profileId: String)
}

/** SIMKL tokens in an [AuraGuard.SecureStorage] (desktop). */
class VaultSimklTokens(private val vault: AuraGuard.SecureStorage) : SimklTokens {
    override fun has(profileId: String) = profileId.isNotBlank() && vault.get("profile:$profileId") != null
    override fun get(profileId: String) = vault.get("profile:$profileId")?.takeIf { it.length in 20..1024 }
    override fun save(profileId: String, token: String) = runCatching { vault.put("profile:$profileId", token); true }.getOrDefault(false)
    override fun clear(profileId: String) = vault.remove("profile:$profileId")
}

/** The UltraMax code in an [AuraGuard.SecureStorage] (desktop). Same contract as the TV's KeystoreUltraCodeStore. */
class VaultUltraCodeStore(private val vault: AuraGuard.SecureStorage) : UltraCodeStore {
    override fun load() = no.aura.os.v2.ultramax.UltraCode.parse(vault.get("code"))
    override fun save(code: no.aura.os.v2.ultramax.UltraCode) = runCatching { vault.put("code", code.value); true }.getOrDefault(false)
    override fun clear() = vault.remove("code")
    override fun toString() = "VaultUltraCodeStore"
}

/** Audio for AuraAmp: Media3 on Android; on desktop an external player. */
interface AudioBackend {
    /** True when playback happens inside the app (position, seeking and "ended" are known). */
    val inApp: Boolean
    var listener: Listener?
    fun load(url: String)
    fun play()
    fun pause()
    fun stop()
    fun seekTo(ms: Long)
    fun setVolume(value: Float) {}
    val position: Long
    val duration: Long
    val seekable: Boolean
    val ended: Boolean
    val failed: Boolean
    fun release()
    interface Listener {
        fun playingChanged(playing: Boolean)
        fun ended()
        fun error()
    }
}

/** Spotify sends the user back to a redirect URI. Android: an `auraamp://` link into the activity; desktop: a loopback port. */
interface SpotifyRedirect {
    val redirectUri: String
    /** Opens [authorizeUrl] in the browser and waits (up to [timeoutMs]) for the redirect. Returns the full redirect URL. */
    suspend fun authorize(authorizeUrl: String, timeoutMs: Long): String?
}
