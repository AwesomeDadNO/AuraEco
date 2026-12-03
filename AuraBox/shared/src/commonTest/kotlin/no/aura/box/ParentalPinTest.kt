package no.aura.box

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import no.aura.compat.Sha256

class ParentalPinTest {
    @Test
    fun newParentalPinsUsePortablePbkdf2() {
        val store = MemoryStore()
        val profiles = LocalProfiles(store)
        assertTrue(profiles.setPin("0427"))
        assertTrue(profiles.parentalPinVerifier()?.startsWith("pbkdf2:") == true)
        assertTrue(LocalProfiles(store).verifyPin("0427"))
        assertFalse(LocalProfiles(store).verifyPin("0428"))
    }

    @Test
    fun newPersonalPinsUseTheSamePortableFormat() {
        val store = MemoryStore()
        val profiles = LocalProfiles(store)
        assertTrue(profiles.saveProfile(null, "Adult", child = false, avatar = 0))
        val adult = profiles.entries.last().id
        assertTrue(profiles.savePersonalPin(adult, "", "0881"))
        assertTrue(store.getSecret("profiles.pin.$adult")?.startsWith("pbkdf2:") == true)
        assertFalse(profiles.savePersonalPin(adult, "0882", "1337"))
        assertTrue(LocalProfiles(store).verifyPersonalPin(adult, "0881"))
    }

    @Test
    fun legacyVerifierUpgradesOnlyAfterCorrectPin() {
        val store = MemoryStore()
        val salt = "00112233445566778899aabb"
        val hash = Sha256.hash("$salt:0427".encodeToByteArray()).toHexString()
        store.putSecret("profiles.parentPin", "$salt:$hash")
        val profiles = LocalProfiles(store)
        assertFalse(profiles.verifyPin("0428"))
        assertTrue(profiles.parentalPinVerifier() == "$salt:$hash")
        assertTrue(profiles.verifyPin("0427"))
        assertTrue(profiles.parentalPinVerifier()?.startsWith("pbkdf2:") == true)
        assertFalse(profiles.setPin("7654"))
        assertTrue(profiles.verifyPin("0427"))
    }

    @Test
    fun failedAttemptsPauseOnlyTheirScopeEvenAfterRestart() {
        val store = MemoryStore()
        var now = 10_000L
        val gate = PinAttempts(store::get, store::put) { now }
        repeat(5) { assertFalse(gate.verify("parental") { false }) }
        val restarted = PinAttempts(store::get, store::put) { now }
        assertFalse(restarted.verify("parental") { error("cooldown must skip the verifier") })
        assertTrue(restarted.verify("adult") { true })
        now += 30_000L
        assertTrue(restarted.verify("parental") { true })
    }

    private class MemoryStore : KeyValueStore {
        private val values = mutableMapOf<String, String>()
        override fun get(key: String): String? = values[key]
        override fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
