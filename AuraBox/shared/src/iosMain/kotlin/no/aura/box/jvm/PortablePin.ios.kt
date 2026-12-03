package no.aura.box.jvm

import dev.whyoleg.cryptography.BinarySize.Companion.bits
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.PBKDF2
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.providers.openssl3.Openssl3

internal actual fun deriveProfilePin(pin: String, salt: ByteArray, iterations: Int): ByteArray {
    val password = pin.encodeToByteArray()
    return try {
        CryptographyProvider.Openssl3.get(PBKDF2).secretDerivation(SHA256, iterations, 256.bits, salt)
            .deriveSecretToByteArrayBlocking(password)
    } finally {
        password.fill(0)
    }
}
