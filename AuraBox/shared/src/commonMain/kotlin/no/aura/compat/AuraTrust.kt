package no.aura.compat

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import kotlin.concurrent.Volatile

/**
 * The AuraCore keys this device has paired with, as pins (base64 SHA-256 of the public key). AuraCore's HTTPS
 * certificate is its own, not from a certificate authority, so the platform's HTTPS code trusts a certificate when its
 * key is one of these: only that AuraCore holds the private key. Every other site is checked the normal way.
 */
object AuraTrust {
    @Volatile private var pins: Set<String> = emptySet()

    /** Whether this platform's HTTPS code can check a pin. If not, AuraCore is reached over plain HTTP at home. */
    val supported: Boolean get() = platformCanPin

    /** Whether film and music links can go over HTTPS too (the player uses the platform's HTTPS code). */
    val mediaOverTls: Boolean get() = platformMediaOverTls

    fun add(pin: String) {
        if (pin !in pins) pins = pins + pin
        installPlatformTrust()
    }

    fun trusts(pin: String): Boolean = pin in pins
}

internal expect val platformCanPin: Boolean
internal expect val platformMediaOverTls: Boolean

/** Makes the platform's own HTTPS code (HttpURLConnection, used by players and older code) accept AuraCore's key. */
internal expect fun installPlatformTrust()

/** A Ktor client whose HTTPS also trusts the paired AuraCore keys. */
expect fun auraHttpClient(block: HttpClientConfig<*>.() -> Unit = {}): HttpClient
