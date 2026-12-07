package no.aura.box.jvm

import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readUTF8Line
import kotlinx.coroutines.CancellationException
import no.aura.compat.Http
import no.aura.compat.UUID
import no.aura.corelink.*
import no.aura.os.v2.mediaserver.UrlConnectionMediaHttp

internal fun createAuraCore(env: JvmEnv): AuraCoreClient {
    val vault = env.vault("aura_core_link")
    return AuraCoreClient(UrlConnectionMediaHttp(), object : CoreEventStream {
        override suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int {
            return try {
                Http.client.prepareGet(url) {
                    headers.forEach { (name, value) -> header(name, value) }
                    timeout { connectTimeoutMillis = 6_000; socketTimeoutMillis = 15_000; requestTimeoutMillis = Long.MAX_VALUE }
                }.execute { response ->
                    val status = response.status.value
                    if (status in 200..299) {
                        val channel = response.bodyAsChannel()
                        while (true) {
                            val line = channel.readUTF8Line(64 * 1024) ?: break
                            if (line.startsWith("data:")) parseCoreJson(line.substringAfter(':').trim())?.let { onEvent(it) }
                        }
                    }
                    status
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { 0 }
        }
    }, vault, { vault.get("device-id") ?: UUID.randomUUID().toString().also { vault.put("device-id", it) } },
        env.deviceName, env.deviceType.name, env::auraCoreRoute,
        // A new IP address for the AuraCore machine: find the same server again instead of losing the pairing.
        discover = { findAuraCore() },
        // HTTPS on the home network, checked against the key remembered when pairing.
        trust = if (no.aura.compat.AuraTrust.supported) no.aura.compat.AuraTrust::setPin else null,
        guardedHello = env.auraGuardHello,
        guardedTransport = createGuardTransport(env, vault), publishProfile = env::publishCoreProfile)
}

internal suspend fun findAuraCore(env: JvmEnv? = null): List<CoreDiscovery> {
    val localProfile = env?.readPeerCoreProfile()?.let { CoreDiscovery("AuraCore", it.address) }
    val discovered = lanBroadcastProbe("AURA-DISCOVER|1".encodeToByteArray(), 47132, 1500)
        .mapNotNull { (reply, ip) -> coreDiscovery(reply, ip) }
    return (listOfNotNull(localProfile) + discovered).distinctBy { it.address }
}

internal expect suspend fun lanBroadcastProbe(payload: ByteArray, port: Int, windowMs: Long): List<Pair<String, String>>

internal expect fun createGuardTransport(env: JvmEnv, vault: no.aura.connect.storage.SecureStorage): CoreGuardTransport?
