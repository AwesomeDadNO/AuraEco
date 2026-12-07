package no.aura.connect.pairing

import kotlin.io.encoding.Base64
import kotlinx.serialization.Serializable

enum class AuraApp(val application: String, val packageNames: Set<String>, private val certificate: String) {
    Amp("auraamp", setOf("com.aura.amp"), "4c753e5b838a80843fc875b508f50d0730c4a3f3fd30a51f0606322bfb29d3e9"),
    Box("aurabox", setOf("no.aura.box.tablet", "no.aura.box.tablet.preview", "no.aura.entertainment.preview"), "c96f9835ccb850a7d318adf24f644d5d11f01f0cb0373039410bf1461439b65b");

    val peer: AuraApp get() = if (this == Amp) Box else Amp

    fun trustsCaller(packageName: String, signerSha256: List<String>): Boolean =
        packageName in peer.packageNames && signerSha256.singleOrNull()?.equals(peer.certificate, ignoreCase = true) == true
}

/** Common discovery data. Device tokens, Tailscale auth keys and private keys remain app-local. */
@Serializable
data class SharedCoreProfile(
    val serverId: String,
    val address: String,
    val fingerprint: String,
    val tailnetAddress: String? = null,
    val tailnetTag: String? = null,
) {
    fun isValid(): Boolean =
        serverId.isNotBlank() && serverId.length <= 128 && isHttpsOrigin(address) &&
            fingerprint.length == 44 &&
            runCatching { Base64.decode(fingerprint).size == 32 }.getOrDefault(false) &&
            (tailnetAddress == null || isHttpsOrigin(tailnetAddress)) &&
            (tailnetTag == null || no.aura.connect.tailnet.TailnetDeviceType.acceptsTag(tailnetTag))

    private fun isHttpsOrigin(raw: String): Boolean {
        val match = originPattern.matchEntire(raw) ?: return false
        val port = match.groups[1]?.value ?: return true
        return port.toIntOrNull() in 1..65535
    }
}

private val originPattern = Regex("""https://(?:[A-Za-z0-9.-]+|\[[0-9A-Fa-f:]+\])(?::([0-9]{1,5}))?/?""")
