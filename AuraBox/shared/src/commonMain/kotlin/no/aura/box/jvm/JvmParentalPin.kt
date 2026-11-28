package no.aura.box.jvm

import java.security.MessageDigest
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import no.aura.box.isPortableParentalPin
import no.aura.compat.Sha256

fun verifyPortableParentalPin(verifier: String, pin: String): Boolean {
    if (!isPortableParentalPin(verifier) || !pin.matches(Regex("[0-9]{4,8}"))) return false
    val salt = verifier.substringBeforeLast(':').substringAfter(':')
    val expected = verifier.substringAfterLast(':').hexToByteArray()
    val digest = if (verifier.startsWith("pbkdf2:")) {
        val spec = PBEKeySpec(pin.toCharArray(), salt.hexToByteArray(), 100_000, 256)
        try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
        finally { spec.clearPassword() }
    } else Sha256.hash("$salt:$pin".encodeToByteArray())
    return MessageDigest.isEqual(expected, digest)
}
