package no.aura.box.jvm

import no.aura.box.isPortableParentalPin
import no.aura.compat.MessageDigest
import no.aura.compat.Sha256
import no.aura.compat.secureRandomBytes

private const val Iterations = 100_000

fun validProfilePin(pin: String): Boolean = pin.length in 4..8 && pin.all { it in '0'..'9' }

fun newPortableParentalPin(pin: String): String {
    require(validProfilePin(pin))
    val salt = secureRandomBytes(16)
    return "pbkdf2:${salt.toHexString()}:${deriveProfilePin(pin, salt, Iterations).toHexString()}"
}

fun verifyPortableParentalPin(verifier: String, pin: String): Boolean {
    if (!isPortableParentalPin(verifier) || !validProfilePin(pin)) return false
    val salt = verifier.substringBeforeLast(':').substringAfter(':')
    val expected = verifier.substringAfterLast(':').hexToByteArray()
    val digest = if (verifier.startsWith("pbkdf2:")) deriveProfilePin(pin, salt.hexToByteArray(), Iterations)
        else Sha256.hash("$salt:$pin".encodeToByteArray())
    return MessageDigest.isEqual(expected, digest)
}

internal expect fun deriveProfilePin(pin: String, salt: ByteArray, iterations: Int): ByteArray
