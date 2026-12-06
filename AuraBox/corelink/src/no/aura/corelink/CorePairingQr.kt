package no.aura.corelink

import kotlin.io.encoding.Base64

class QrCameraPermissionRequired : Exception()

internal data class CorePairingQr(val address: String, val serverId: String, val pin: String, val code: String)

internal fun parsePairingQr(raw: String, nowMs: Long): CorePairingQr? {
    if (raw.length !in 1..4096) return null
    val data = parseCoreJson(raw) ?: return null
    if (data["type"] != "auracore-pairing" || (data["version"] as? Number)?.toInt() != 1) return null
    val address = data["address"] as? String ?: return null
    if (!Regex("""https://(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\]):[0-9]{1,5}""").matches(address)) return null
    if (address.substringAfterLast(':').toIntOrNull() !in 1..65535) return null
    val server = (data["server_id"] as? String)?.takeIf { it.length in 1..128 } ?: return null
    val pin = data["pin"] as? String ?: return null
    if (runCatching { Base64.decode(pin).size }.getOrNull() != 32) return null
    val code = (data["code"] as? String)?.takeIf { Regex("[0-9]{6}").matches(it) } ?: return null
    val expiry = (data["expires_at_ms"] as? Number)?.toLong() ?: return null
    if (expiry <= nowMs || expiry - nowMs > 5 * 60 * 1000) return null
    return CorePairingQr(address, server, pin, code)
}
