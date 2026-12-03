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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import no.aura.corelink.*
import no.aura.cortex.AndroidKeystoreStorage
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
        trust = no.aura.compat.AuraTrust::setPin)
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
