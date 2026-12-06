package no.aura.connect.guard

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec

/** A non-exportable P-256 identity for a pinned AuraGuard server. */
class AndroidAuraGuardKey private constructor(
    private val entry: KeyStore.PrivateKeyEntry,
    val protection: Protection,
) {
    enum class Protection { STRONGBOX, TRUSTED_ENVIRONMENT, HARDWARE }

    fun publicKeySpki(): ByteArray = entry.certificate.publicKey.encoded.copyOf()

    /** Signs a pairing transcript using SHA-256 and returns its DER ECDSA signature. */
    fun sign(transcript: ByteArray): ByteArray =
        Signature.getInstance("SHA256withECDSA").run {
            initSign(entry.privateKey)
            update(transcript)
            sign()
        }

    /** Signs the SHA-256 digest supplied by the local AuraGuard TLS engine. */
    fun signSha256Digest(digest: ByteArray): ByteArray {
        require(digest.size == 32)
        return Signature.getInstance("NONEwithECDSA").run {
            initSign(entry.privateKey)
            update(digest)
            sign()
        }
    }

    companion object {
        private const val provider = "AndroidKeyStore"
        private val pinFormat = Regex("[a-f0-9]{64}")

        @Synchronized
        fun open(context: Context, serverPinHex: String): AndroidAuraGuardKey {
            require(pinFormat.matches(serverPinHex)) { "Invalid AuraGuard server fingerprint." }
            val alias = "no.aura.guard.identity.v2.$serverPinHex"
            val keyStore = KeyStore.getInstance(provider).apply { load(null) }
            if (!keyStore.containsAlias(alias)) {
                val strongBox = Build.VERSION.SDK_INT >= 28 &&
                    context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
                if (strongBox) {
                    try {
                        generate(alias, strongBox = true)
                    } catch (_: StrongBoxUnavailableException) {
                        generate(alias, strongBox = false)
                    }
                } else {
                    generate(alias, strongBox = false)
                }
            }
            val entry = keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry
                ?: error("AuraGuard identity is unavailable.")
            return AndroidAuraGuardKey(entry, protection(entry.privateKey))
        }

        private fun generate(alias: String, strongBox: Boolean) {
            val parameters = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            if (Build.VERSION.SDK_INT >= 28 && strongBox) parameters.setIsStrongBoxBacked(true)
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, provider).apply {
                initialize(parameters.build())
                generateKeyPair()
            }
        }

        @Suppress("DEPRECATION")
        private fun protection(key: PrivateKey): Protection {
            val info = KeyFactory.getInstance(key.algorithm, provider).getKeySpec(key, KeyInfo::class.java)
            if (Build.VERSION.SDK_INT >= 31) {
                return when (info.securityLevel) {
                    KeyProperties.SECURITY_LEVEL_STRONGBOX -> Protection.STRONGBOX
                    KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT -> Protection.TRUSTED_ENVIRONMENT
                    else -> error("This device did not provide a hardware-backed AuraGuard key.")
                }
            }
            check(info.isInsideSecureHardware) { "This device did not provide a hardware-backed AuraGuard key." }
            return Protection.HARDWARE
        }
    }
}
