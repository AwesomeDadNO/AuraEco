package no.aura.launcher

import android.content.Context
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import no.aura.corelink.*
import no.aura.box.jvm.AuraGuardLauncherBridge
import no.aura.connect.guard.AndroidAuraGuardKey
import no.aura.os.v2.mediaserver.MediaResponse
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp

internal val LocalAuraCore = staticCompositionLocalOf<AuraCoreClient?> { null }

internal fun createAuraCore(context: Context): AuraCoreClient {
    val vault = AndroidKeystoreStorage(context, "aura_core_link")
    return AuraCoreClient(UrlConnectionMediaHttp(), object : CoreEventStream {
        override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int =
            withContext(Dispatchers.IO) {
                val conn = URL(url).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 6_000
                conn.readTimeout = 15_000
                headers.forEach(conn::setRequestProperty)
                try {
                    val status = conn.responseCode
                    if (status in 200..299) conn.inputStream.bufferedReader().use { reader ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val line = reader.readLine() ?: break
                            if (line.startsWith("data:") && line.length <= 64 * 1024) {
                                parseCoreJson(line.substringAfter(':').trim())?.let { onEvent(it) }
                            }
                        }
                    }
                    status
                } catch (e: java.io.IOException) { 0 } finally { conn.disconnect() }
            }
    }, vault, { vault.get("device-id") ?: UUID.randomUUID().toString().also { vault.put("device-id", it) } }, "AuraBox TV", "TV",
        // Built-in Tailscale (shared with the music runtime): AuraCore calls go through it while it is connected.
        { base -> no.aura.box.jvm.AndroidTailnet.existing?.route(base) },
        // A new IP address for the AuraCore machine: find the same server again instead of losing the pairing.
        discover = { findAuraCore() },
        // HTTPS on the home network, checked against the key remembered when pairing (also trusted by Media3).
        trust = no.aura.compat.AuraTrust::setPin,
        guardedTransport = launcherGuard(context.applicationContext, vault),
        publishProfile = { no.aura.connect.pairing.AndroidCoreProfiles.publish(context, it) })
}

private fun launcherGuard(context: Context, vault: AndroidKeystoreStorage): CoreGuardTransport {
    val executable = java.io.File(context.applicationInfo.nativeLibraryDir, "libauraguard_client.so")
    val bridge = AuraGuardLauncherBridge(
        vault, executable.path,
        { pin -> AndroidAuraGuardKey.open(context, pin).publicKeySpki() },
        { pin, digest -> AndroidAuraGuardKey.open(context, pin).signSha256Digest(digest) },
        { base, port -> no.aura.box.jvm.AndroidTailnet.existing?.guardRoute(base,port) },
        prepareRoute = { no.aura.box.jvm.AndroidTailnet.existing?.let { if (it.configured && !it.requiresEnrollment) it.start() } },
    )
    fun CoreGuardTransport.Peer.shared() = AuraGuardLauncherBridge.Peer(serverId, address, fingerprint)
    return object : CoreGuardTransport {
        override suspend fun confirmCode(address: String, code: String) = bridge.confirmCode(address, code)
        override fun activeRoute(peer: CoreGuardTransport.Peer?) = bridge.activeRoute(peer?.shared())
        override fun enabled(peer: CoreGuardTransport.Peer?) = bridge.enabled(peer?.shared())
        override fun forget(peer: CoreGuardTransport.Peer) = bridge.forget(peer.shared())
        override suspend fun enroll(peer: CoreGuardTransport.Peer, token: String, offer: CoreJson) =
            bridge.enroll(peer.shared(), token, offer)
        override suspend fun request(
            peer: CoreGuardTransport.Peer,
            token: String,
            method: String,
            path: String,
            headers: Map<String, String>,
            body: String?,
        ): MediaResponse {
            val response = bridge.request(peer.shared(), token, method, path, headers, body)
            return MediaResponse(response.code, response.body)
        }
        override suspend fun events(peer: CoreGuardTransport.Peer, token: String, path: String, onEvent: suspend (CoreJson) -> Unit) =
            bridge.events(peer.shared(), token, path, onEvent)
        override fun signedMediaUrl(peer: CoreGuardTransport.Peer, token: String, path: String) =
            bridge.signedMediaUrl(peer.shared(), token, path)
    }
}

internal suspend fun findAuraCore(): List<CoreDiscovery> = withContext(Dispatchers.IO) {
    val bytes = "AURA-DISCOVER|1".encodeToByteArray()
    val found = linkedMapOf<String, CoreDiscovery>()
    runCatching {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = 300
            socket.send(DatagramPacket(bytes, bytes.size, InetAddress.getByName("255.255.255.255"), 47132))
            val end = android.os.SystemClock.elapsedRealtime() + 1500
            while (android.os.SystemClock.elapsedRealtime() < end) {
                val buffer = ByteArray(1024)
                val packet = DatagramPacket(buffer, buffer.size)
                try { socket.receive(packet) } catch (_: SocketTimeoutException) { continue }
                val host = packet.address.hostAddress ?: continue
                val item = coreDiscovery(buffer.decodeToString(endIndex = packet.length), host) ?: continue
                found[item.address] = item
            }
        }
    }
    found.values.toList()
}

@Composable
internal fun AuraCoreConnectionLifecycle(client: AuraCoreClient,context: Context) {
    LaunchedEffect(client.musicSession) {
        val connection=client.musicSession ?: return@LaunchedEffect
        val tailnet=no.aura.box.jvm.AndroidTailnet.get(context,"AuraBox TV")
        if (tailnet.configured) tailnet.start()
        var attempted:kotlin.time.TimeMark?=null
        while(client.musicSession===connection) {
            if(tailnet.configured && !tailnet.requiresEnrollment) tailnet.start()
            run {
                val status=client.connectionSecurity() as? CoreResult.Ok
                if(status!=null) {
                    if (status.data["tailscale_blocked"] == true) tailnet.pause()
                    else if(tailnet.available) {
                        (status.data["tailscale_url"] as? String)?.let { tailnet.updateAddress(it) }
                        val port=(status.data["guard_device_port"] as? Number)?.toInt()?.takeIf {it in 1..65535}
                        tailnet.setGuardPorts(setOfNotNull(port))
                        if(tailnet.configured) tailnet.start()
                        if(status.data["tailscale_available"] == true && tailnet.requiresEnrollment && (attempted==null || attempted!!.elapsedNow()>=120.seconds)) {
                            attempted=kotlin.time.TimeSource.Monotonic.markNow()
                            val offer=client.tailnetJoin() as? CoreResult.Ok
                            val address=offer?.data?.get("address") as? String
                            val key=offer?.data?.get("auth_key") as? String
                            if(address!=null && key!=null && offer.data["tag"] == client.expectedTailnetTag) tailnet.join(address,key,connection.address.base,offer.data["hostname"] as? String)
                        }
                    }
                }
            }
            if (client.canEnrollAuraGuard && client.auraGuardEnabled) client.ensureAuraGuard()
            kotlinx.coroutines.delay(30_000)
        }
    }
}
