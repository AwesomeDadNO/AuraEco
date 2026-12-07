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
import no.aura.box.storage.AndroidKeystoreStorage
import no.aura.connect.model.Platform
import no.aura.connect.storage.SecureStorage
import no.aura.os.v2.simkl.SimklProfileTokens
import no.aura.os.v2.ultramax.KeystoreUltraCodeStore
import no.aura.os.v2.ultramax.UltraCodeStore
import java.io.File
import java.util.concurrent.Executor

/** Android (tablet/phone): Keystore-encrypted storage and Media3 video's redirect. */
class AndroidEnv(
    context: Context,
    override val deviceName: String,
    override val deviceType: Platform,
    private val localNetworkAccess: () -> Boolean = { true },
    private val qrScanner: (suspend () -> String?)? = null,
) : JvmEnv {
    private val guardContext = context.applicationContext
    override val coreDeviceType: String get() = no.aura.connect.tailnet.tailnetDeviceType(guardContext).coreType
    override fun publishCoreProfile(profile: no.aura.connect.pairing.SharedCoreProfile?) =
        no.aura.connect.pairing.AndroidCoreProfiles.publish(guardContext, profile)

    override fun readPeerCoreProfile() =
        no.aura.connect.pairing.AndroidCoreProfiles.readPeer(guardContext, no.aura.connect.pairing.AuraApp.Box)
    override fun offerSiblingBroker(register: suspend (no.aura.connect.pairing.AuraApp, String) -> no.aura.connect.pairing.SiblingRegistration?) {
        no.aura.connect.pairing.AndroidCoreProfiles.offerBroker({ app, id ->
            val node = tailnet.takeIf { it.connectedAddress != null }
            val grant = if (node != null) register(app, id) else null
            if (grant != null && node != null) {
                val ports = listOf("port", "device_port").mapNotNull { name ->
                    grant.guardOffer[name]?.toString()?.trim('"')?.toIntOrNull()?.takeIf { it in 1..65535 }
                }.toSet()
                node.setGuardPorts(ports)
            }
            grant
        }, { base, port -> tailnet.guardRoute(base, port) })
    }

    override suspend fun registerFromSibling(id: String) =
        no.aura.connect.pairing.AndroidCoreProfiles.registerFromPeer(guardContext, no.aura.connect.pairing.AuraApp.Box, id)

    override fun auraGuardRoute(base: String, port: Int): String? =
        tailnet.guardRoute(base, port) ?: no.aura.connect.pairing.AndroidCoreProfiles.peerGuardRoute(
            guardContext, no.aura.connect.pairing.AuraApp.Box, base, port,
        )

    override val canScanPairingQr get() = qrScanner != null && guardContext.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_CAMERA_ANY)
    override suspend fun scanPairingQr(): String? = qrScanner?.invoke()
    override val auraGuardExecutable: String
        get() = java.io.File(guardContext.applicationInfo.nativeLibraryDir, "libauraguard_client.so").path
    override fun auraGuardPublicKey(pin: String): ByteArray =
        no.aura.connect.guard.AndroidAuraGuardKey.open(guardContext, pin).publicKeySpki()
    override fun signAuraGuardDigest(pin: String, digest: ByteArray): ByteArray =
        no.aura.connect.guard.AndroidAuraGuardKey.open(guardContext, pin).signSha256Digest(digest)

    override val hasLocalNetworkAccess get() = localNetworkAccess()
    private val app = context.applicationContext
    override val tailnet: TailnetLink get() = AndroidTailnet.get(app, deviceName)
    override fun vault(namespace: String): SecureStorage = AndroidKeystoreStorage(app, namespace)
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
    override val remoteKeys: RemoteKeys? by lazy {
        (app as? android.app.Application)?.takeIf { deviceType == Platform.ANDROID_TV }?.let(::AndroidRemoteKeys)
    }
    @Composable
    override fun RemoteHost() {
        val activity = LocalContext.current as? android.app.Activity
        LaunchedEffect(activity) { if (activity != null) (remoteKeys as? AndroidRemoteKeys)?.attach(activity) }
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
