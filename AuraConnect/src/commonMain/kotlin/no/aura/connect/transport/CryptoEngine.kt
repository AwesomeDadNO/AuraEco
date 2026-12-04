package no.aura.connect.transport

import dev.whyoleg.cryptography.BinarySize.Companion.bytes
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.HKDF
import dev.whyoleg.cryptography.algorithms.HMAC
import dev.whyoleg.cryptography.algorithms.SHA256
import dev.whyoleg.cryptography.random.CryptographyRandom
import kotlin.io.encoding.Base64

/** P-256 ECDH key pair serialized as DER Base64 for portable cross-platform exchange (JVM/Android/iOS/Go). */
data class EcKeyPairMaterial(
    val publicKeyDerBase64: String,
    val privateKeyPkcs8Base64: String,
)

/**
 * Pure Kotlin Multiplatform cryptographic primitives for AuraConnect:
 *  - NIST P-256 ECDH key agreement
 *  - HKDF-SHA256 key derivation
 *  - HMAC-SHA256 PIN-bound pairing proofs
 *  - AES-256-GCM authenticated encryption (envelope transport & encrypted backups)
 *  - SHA-256 digests & CSPRNG random bytes / 6-digit PINs
 */
object AuraCrypto {
    private val provider: CryptographyProvider get() = CryptographyProvider.Default

    fun randomBytes(size: Int): ByteArray = CryptographyRandom.nextBytes(size)

    fun generateSixDigitPin(): String {
        val bytes = randomBytes(4)
        val raw = ((bytes[0].toInt() and 0x7F) shl 24) or
            ((bytes[1].toInt() and 0xFF) shl 16) or
            ((bytes[2].toInt() and 0xFF) shl 8) or
            (bytes[3].toInt() and 0xFF)
        val pin = 100_000 + (raw % 900_000)
        return pin.toString()
    }

    suspend fun generateP256KeyPair(): EcKeyPairMaterial {
        val ecdh = provider.get(ECDH)
        val keyPair = ecdh.keyPairGenerator(EC.Curve.P256).generateKey()
        val pubDer = keyPair.publicKey.encodeToByteArray(EC.PublicKey.Format.DER)
        val privPkcs8 = keyPair.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER)
        return EcKeyPairMaterial(
            publicKeyDerBase64 = Base64.encode(pubDer),
            privateKeyPkcs8Base64 = Base64.encode(privPkcs8),
        )
    }

    suspend fun computeEcdhSharedSecret(
        localPrivateKeyDerBase64: String,
        remotePublicKeyDerBase64: String,
    ): ByteArray {
        val ecdh = provider.get(ECDH)
        val privKey = ecdh.privateKeyDecoder(EC.Curve.P256)
            .decodeFromByteArray(EC.PrivateKey.Format.DER, Base64.decode(localPrivateKeyDerBase64))
        val pubKey = ecdh.publicKeyDecoder(EC.Curve.P256)
            .decodeFromByteArray(EC.PublicKey.Format.DER, Base64.decode(remotePublicKeyDerBase64))
        return privKey.sharedSecretGenerator().generateSharedSecretToByteArray(pubKey)
    }

    suspend fun hkdfSha256(
        ikm: ByteArray,
        salt: ByteArray,
        info: ByteArray,
        outputSizeBytes: Int = 32,
    ): ByteArray {
        val hkdf = provider.get(HKDF)
        val derivation = hkdf.secretDerivation(
            digest = SHA256,
            outputSize = outputSizeBytes.bytes,
            salt = salt,
            info = info,
        )
        return derivation.deriveSecretToByteArray(ikm)
    }

    suspend fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val hmac = provider.get(HMAC)
        val hmacKey = hmac.keyDecoder(SHA256).decodeFromByteArray(HMAC.Key.Format.RAW, key)
        return hmacKey.signatureGenerator().generateSignature(data)
    }

    suspend fun sha256(data: ByteArray): ByteArray {
        return provider.get(SHA256).hasher().hash(data)
    }

    suspend fun sha256Hex(data: ByteArray): String = sha256(data).toHexString()

    suspend fun aesGcmEncrypt(
        keyBytes: ByteArray,
        plaintext: ByteArray,
        associatedData: ByteArray? = null,
    ): ByteArray {
        val aesGcm = provider.get(AES.GCM)
        val key = aesGcm.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, keyBytes)
        return key.cipher().encrypt(plaintext = plaintext, associatedData = associatedData)
    }

    suspend fun aesGcmDecrypt(
        keyBytes: ByteArray,
        ciphertextWithIvAndTag: ByteArray,
        associatedData: ByteArray? = null,
    ): ByteArray {
        val aesGcm = provider.get(AES.GCM)
        val key = aesGcm.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, keyBytes)
        return key.cipher().decrypt(ciphertext = ciphertextWithIvAndTag, associatedData = associatedData)
    }

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) {
            diff = diff or (a[i].toInt() xor b[i].toInt())
        }
        return diff == 0
    }

    private fun ByteArray.toHexString(): String {
        val chars = "0123456789abcdef"
        val out = StringBuilder(size * 2)
        for (b in this) {
            val v = b.toInt() and 0xFF
            out.append(chars[v ushr 4])
            out.append(chars[v and 0x0F])
        }
        return out.toString()
    }
}
