package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.darwin.Darwin
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readBytes
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSURLAuthenticationMethodServerTrust
import platform.Foundation.NSURLCredential
import platform.Foundation.NSURLSessionAuthChallengeCancelAuthenticationChallenge
import platform.Foundation.NSURLSessionAuthChallengePerformDefaultHandling
import platform.Foundation.NSURLSessionAuthChallengeUseCredential
import platform.Foundation.credentialForTrust
import platform.Foundation.serverTrust
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecTrustCopyKey
import platform.Security.SecTrustRef
import kotlin.io.encoding.Base64

internal actual val platformCanPin: Boolean = true
// AVPlayer uses the app's loopback media relay for an AuraCore server with its own certificate.
internal actual val platformMediaOverTls: Boolean = false
internal actual fun installPlatformTrust() {}

@OptIn(ExperimentalForeignApi::class)
actual fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit): HttpClient = HttpClient(Darwin) {
    engine {
        handleChallenge { _, _, challenge, complete ->
            val space = challenge.protectionSpace
            val expected = AuraTrust.pin(space.host, space.port.toInt())
            if (space.authenticationMethod != NSURLAuthenticationMethodServerTrust || expected == null) {
                complete(NSURLSessionAuthChallengePerformDefaultHandling, null)
            } else {
                val trust = space.serverTrust
                if (trust != null && runCatching { coreKeyPin(trust) }.getOrNull() == expected) {
                    complete(NSURLSessionAuthChallengeUseCredential, NSURLCredential.credentialForTrust(trust))
                } else {
                    complete(NSURLSessionAuthChallengeCancelAuthenticationChallenge, null)
                }
            }
        }
    }
    block()
}

// AuraCore uses a P-256 certificate. Security.framework returns the X9.63 point; add the DER
// SubjectPublicKeyInfo header so SHA-256 sees the same bytes as Go and the JVM.
private val p256Spki = byteArrayOf(
    0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x02, 0x01,
    0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00,
)

@OptIn(ExperimentalForeignApi::class)
private fun coreKeyPin(trust: SecTrustRef): String? {
    val key = SecTrustCopyKey(trust) ?: return null
    try {
        val data = SecKeyCopyExternalRepresentation(key, null) ?: return null
        try {
            if (CFDataGetLength(data) != 65L) return null
            val point = CFDataGetBytePtr(data)?.readBytes(65) ?: return null
            if (point.first() != 4.toByte()) return null
            return Base64.Default.encode(Sha256.hash(p256Spki + point))
        } finally {
            CFRelease(data)
        }
    } finally {
        CFRelease(key)
    }
}
