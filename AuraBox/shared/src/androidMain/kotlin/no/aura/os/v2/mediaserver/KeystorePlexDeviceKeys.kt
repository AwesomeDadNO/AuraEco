package no.aura.os.v2.mediaserver

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import no.aura.os.v2.tmdb.str
import no.aura.os.v2.tmdb.int
import no.aura.os.v2.tmdb.dbl
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.RSAPublicKey
import java.util.Base64

class KeystorePlexDeviceKeys(private val installDeviceId: String, private val isAdmin: () -> Boolean, private val activeProfile: () -> String?, private val profileExists: (String) -> Boolean = { true }) {
    private fun alias(profile: String) = PlexDeviceJwt.profileIdentifier(installDeviceId, profile)
    /** Call only after explicit admin-authorized modern sign-in choice. Unsupported crypto reports failure, never silently falls back. */
    fun open(profile: String, create: Boolean): PlexDeviceSigningKey? = runCatching {
        val alias = alias(profile)
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(alias)) {
            if (!create || !isAdmin() || activeProfile() != profile) return null
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                    .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256).setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1).build())
            }.generateKeyPair()
        }
        val publicKey = store.getCertificate(alias).publicKey as RSAPublicKey
        val privateKey = store.getKey(alias,null) as java.security.PrivateKey
        val encoder = Base64.getUrlEncoder().withoutPadding()
        fun unsigned(value: java.math.BigInteger) = value.toByteArray().let { if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1,it.size) else it }
        val kidValue = encoder.encodeToString(MessageDigest.getInstance("SHA-256").digest(publicKey.encoded))
        object : PlexDeviceSigningKey {
            override val clientIdentifier = alias
            override val kid = kidValue
            override val jwk = mapOf("kty" to "RSA", "n" to encoder.encodeToString(unsigned(publicKey.modulus)), "e" to encoder.encodeToString(unsigned(publicKey.publicExponent)), "kid" to kid, "alg" to "RS256", "use" to "sig")
            override fun sign(input: ByteArray) = Signature.getInstance("SHA256withRSA").run { initSign(privateKey); update(input); sign() }
        }
    }.getOrNull()
    /** Used only after ProfileService's successful Administrator-authorized deletion, including a nonactive profile. */
    fun purgeDeletedProfile(profile: String): Boolean = runCatching {
        if (!isAdmin() || profileExists(profile)) return false
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(profile)) }; true
    }.getOrDefault(false)
    /** Local forget only. Plex Authorized Devices must be used for remote revocation; no endpoint is invented. */
    fun forget(profile: String): Boolean = runCatching {
        if (!isAdmin() || activeProfile() != profile) return false
        KeyStore.getInstance("AndroidKeyStore").apply { load(null); deleteEntry(alias(profile)) }; true
    }.getOrDefault(false)
}

