package no.aura.box.jvm

import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal actual fun deriveProfilePin(pin: String, salt: ByteArray, iterations: Int): ByteArray {
    val password = pin.toCharArray()
    val spec = PBEKeySpec(password, salt, iterations, 256)
    password.fill('\u0000')
    return try { SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded }
    finally { spec.clearPassword() }
}
