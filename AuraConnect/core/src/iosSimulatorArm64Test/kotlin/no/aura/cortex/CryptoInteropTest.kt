package no.aura.cortex

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPad's OpenSSL crypto must match the JVM's JCA byte for byte, or an iPad cannot pair with Aura devices. Vectors from JCA (JDK 21). */
class CryptoInteropTest {
    private fun h(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val c = OpensslGuardCrypto()
    private val aPriv = h("3041020100301306072a8648ce3d020106082a8648ce3d030107042730250201010420d7d0bab43c273fe4fdf848995226c10b557e34b58753482e71447395a5b95276")
    private val aPub = h("3059301306072a8648ce3d020106082a8648ce3d03010703420004dad318f289b0731445c8d07806283739a19c07c971bb77e548056e974fa16fb315995de4a41205fd57c52ad9df87ff425c57dc27b5e0a7957bcb75b88812a571")
    private val bPriv = h("3041020100301306072a8648ce3d020106082a8648ce3d03010704273025020101042043871141803f3c48c672d8fe05fa8ba2f4603874a040cce6b59e08ab0f43c0ef")
    private val bPub = h("3059301306072a8648ce3d020106082a8648ce3d030107034200049fc37cb6b123e368efc26f9c1016d398fe5f7b851f4767c28d3b7304047b2f1377dd15e4dd4aee385fb869fffdbbdafdac0b93d78d6a390fab3fa54101a0f25c")
    private val secret = h("960a6e7ec894d26ab9bda1adbfb1c795bfa75add563612536b5cbeaffb0cc539")
    private val key = ByteArray(32) { it.toByte() }
    private val iv = ByteArray(12) { (100 + it).toByte() }

    @Test fun ecdhMatchesJca() {
        assertContentEquals(secret, c.agree(aPriv, bPub))
        assertContentEquals(secret, c.agree(bPriv, aPub))
    }

    @Test fun ownKeysWorkBothWays() {
        val (priv, pub) = c.generateKeyPair()
        assertTrue(pub.size == aPub.size && pub.copyOf(26).contentEquals(aPub.copyOf(26)), "SubjectPublicKeyInfo like Java's")
        assertContentEquals(c.agree(priv, aPub), c.agree(aPriv, pub))
    }

    @Test fun aesGcmMatchesJca() {
        val sealed = c.seal(key, iv, "hello aura".encodeToByteArray(), "aad".encodeToByteArray())
        assertContentEquals(h("207eb20a16c937eb4c0329ada5a773921cc65449d3bb0932245a"), sealed)
        assertContentEquals("hello aura".encodeToByteArray(), c.open(key, iv, sealed, "aad".encodeToByteArray()))
        val tampered = sealed.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertNull(c.open(key, iv, tampered, "aad".encodeToByteArray()))
    }

    @Test fun hashesMatchJca() {
        assertContentEquals(h("8955cf19dabf1333d75ee2b8c4b4e392533fee341d069a54b8241b19827ebd52"), c.hmacSha256(key, "hello aura".encodeToByteArray()))
        assertContentEquals(h("f9d10c4507e4f8b26049504b0ceed4c43b1dfcb4ce4e6a6a298fb47736dc25a3"), c.sha256("hello aura".encodeToByteArray()))
        assertContentEquals(h("f9d10c4507e4f8b26049504b0ceed4c43b1dfcb4ce4e6a6a298fb47736dc25a3"), no.aura.compat.Sha256.hash("hello aura".encodeToByteArray()))
        assertContentEquals(h("8955cf19dabf1333d75ee2b8c4b4e392533fee341d069a54b8241b19827ebd52"), no.aura.compat.Sha256.hmac(key, "hello aura".encodeToByteArray()))
    }

    @Test fun lanAddressesRuns() { lanAddresses() }
}
