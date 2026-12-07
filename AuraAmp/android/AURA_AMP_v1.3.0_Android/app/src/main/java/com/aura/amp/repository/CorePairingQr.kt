package com.aura.amp.repository

import org.json.JSONObject
import java.util.Base64

class QrCameraPermissionRequired : Exception()

data class CorePairingQr(
    val address: String,
    val serverId: String,
    val pin: String,
    val code: String
)

fun parsePairingQr(raw: String, nowMs: Long = System.currentTimeMillis()): CorePairingQr? {
    if (raw.length !in 1..4096) return null
    val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
    if (json.optString("type") != "auracore-pairing" || json.optInt("version") != 1) return null
    val address = json.optString("address").takeIf { it.isNotBlank() } ?: return null
    if (!Regex("""https://(?:[A-Za-z0-9.-]+|\[[0-9a-fA-F:]+\]):[0-9]{1,5}""").matches(address)) return null
    if (address.substringAfterLast(':').toIntOrNull() !in 1..65535) return null
    val serverId = json.optString("server_id").takeIf { it.length in 1..128 } ?: return null
    val pin = json.optString("pin").takeIf { it.isNotBlank() } ?: return null
    val decodedPin = runCatching { Base64.getDecoder().decode(pin) }.getOrNull()
    if (decodedPin == null || decodedPin.size != 32) return null
    val code = json.optString("code").takeIf { Regex("[0-9]{6}").matches(it) } ?: return null
    val expiry = json.optLong("expires_at_ms", -1L)
    if (expiry <= nowMs || expiry - nowMs > 5 * 60 * 1000) return null
    return CorePairingQr(address, serverId, pin, code)
}
