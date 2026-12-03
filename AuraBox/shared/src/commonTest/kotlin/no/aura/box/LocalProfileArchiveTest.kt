package no.aura.box

import no.aura.box.ui.AuraAppearance
import no.aura.compat.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalProfileArchiveTest {
    @Test
    fun appearanceBelongsToTheProfileAndOlderArchivesKeepTheChoice() {
        val sender = LocalProfiles(MemoryStore())
        assertTrue(sender.saveProfile(null, "Test profile", child = false, avatar = 0))
        val profile = sender.entries[1]
        val legacy = sender.archive(profile)
        assertEquals(AuraAppearance.Classic, sender.appearance(profile.id))
        sender.setAppearance(profile.id, AuraAppearance.Slate)

        val store = MemoryStore()
        val receiver = LocalProfiles(store)
        assertTrue(receiver.applyArchive(profile.id, sender.archive(profile)))
        assertTrue(receiver.applyArchive(profile.id, legacy))

        val restarted = LocalProfiles(store)
        val received = restarted.entries.single { restarted.remoteId(it.id) == profile.id }
        assertEquals(AuraAppearance.Slate, restarted.appearance(received.id))
        assertEquals(AuraAppearance.Classic, restarted.appearance("main"))
    }

    @Test
    fun importsSeparateKidsAndTeenProfilesAfterParentalPinIsSet() {
        val sender = LocalProfiles(MemoryStore())
        assertTrue(sender.setPin("1234"))
        sender.saveProfile(null, "Kids", child = true, avatar = 0)
        sender.saveProfile(null, "Teen", child = true, avatar = 1)
        val kids = sender.entries[1]
        val teen = sender.entries[2]
        sender.saveOptions(teen.id, ProfileOptions(age = ProfileAge.TEEN))

        val store = MemoryStore()
        val receiver = LocalProfiles(store)
        assertFalse(receiver.applyArchive(kids.id, sender.archive(kids)))
        assertFalse(receiver.applyArchive(teen.id, sender.archive(teen)))
        assertEquals(1, receiver.entries.size)

        assertTrue(receiver.setPin("5678"))
        assertTrue(receiver.applyArchive(kids.id, sender.archive(kids)))
        assertTrue(receiver.applyArchive(teen.id, sender.archive(teen)))
        val restarted = LocalProfiles(store)
        assertEquals(listOf(ProfileAge.CHILD, ProfileAge.TEEN), restarted.entries.drop(1).map { restarted.options(it).age })
        assertTrue(restarted.verifyPin("5678"))
    }

    @Test
    fun reimportCorrectsTheAgeOfAnExistingRestrictedProfile() {
        val sender = LocalProfiles(MemoryStore())
        assertTrue(sender.setPin("1234"))
        assertTrue(sender.saveProfile(null, "Test profile", child = true, avatar = 0))
        val profile = sender.entries[1]
        sender.saveOptions(profile.id, ProfileOptions(age = ProfileAge.TEEN))
        val archive = sender.archive(profile)

        val store = MemoryStore()
        val receiver = LocalProfiles(store)
        assertTrue(receiver.setPin("1234"))
        val legacy = JSONObject(archive)
        legacy.remove("age")
        assertTrue(receiver.applyArchive(profile.id, legacy.toString()))
        assertEquals(ProfileAge.CHILD, receiver.options(receiver.entries[1]).age)
        assertTrue(receiver.applyArchive(profile.id, archive))
        assertTrue(receiver.applyArchive(profile.id, legacy.toString()))

        val restarted = LocalProfiles(store)
        val received = restarted.entries[1]
        assertEquals(2, restarted.entries.size)
        assertEquals(ProfileAge.TEEN, restarted.options(received).age)
        assertTrue(restarted.options(received).canWatch("15", japanese = false, animated = false))
        assertFalse(restarted.options(received).canWatch("16", japanese = false, animated = false))
    }

    @Test
    fun confirmedAgeUpdatePreservesExistingProfileData() {
        val store = MemoryStore()
        val profiles = LocalProfiles(store)
        assertTrue(profiles.setPin("1234"))
        assertTrue(profiles.saveProfile(null, "Test profile", child = true, avatar = 0))
        val profile = profiles.entries[1]
        val scope = profiles.storeFor(profile.id)
        scope.put("watchlist", "tmdb:movie:1")

        assertFalse(profiles.updateImportedAge(profile.id, ProfileAge.ADULT))
        assertTrue(profiles.updateImportedAge(profile.id, ProfileAge.TEEN))
        assertEquals(ProfileAge.TEEN, LocalProfiles(store).options(profile).age)
        assertEquals("tmdb:movie:1", scope.get("watchlist"))
    }

    @Test
    fun importedParentalPinSurvivesRestartAndDoesNotReplaceAnExistingPin() {
        val sender = LocalProfiles(MemoryStore())
        assertTrue(sender.setPin("1234"))
        val store = MemoryStore()
        val receiver = LocalProfiles(store)
        assertFalse(receiver.importParentalPin("1234"))
        assertTrue(receiver.importParentalPin(assertNotNull(sender.parentalPinVerifier())))
        val restarted = LocalProfiles(store)
        assertTrue(restarted.verifyPin("1234"))
        assertFalse(restarted.verifyPin("1111"))
        assertTrue(sender.setPin("5678", replace = true))
        assertFalse(restarted.importParentalPin(assertNotNull(sender.parentalPinVerifier())))
        assertTrue(restarted.verifyPin("1234"))
    }

    private class MemoryStore : KeyValueStore {
        private val values = mutableMapOf<String, String>()

        override fun get(key: String) = values[key]

        override fun put(key: String, value: String?) {
            if (value == null) values.remove(key) else values[key] = value
        }
    }
}
