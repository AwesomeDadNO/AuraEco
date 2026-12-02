package no.aura.box

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProfilePolicyTest {
    @Test
    fun rejectsUnratedAndKeepsAnimeBehindTheProfileSwitch() {
        val kids = ProfileOptions(age = ProfileAge.CHILD)
        assertFalse(kids.canWatch(null, japanese = false, animated = false))
        assertFalse(kids.canWatch("PG-13", japanese = false, animated = false))
        assertFalse(kids.canWatch("PG", japanese = true, animated = true))
        assertTrue(kids.copy(allowAnime = true).canWatch("PG", japanese = true, animated = true))
        assertFalse(kids.copy(allowAnime = true).canWatch("R", japanese = true, animated = true))
    }

    @Test
    fun youthDefaultsToPg15() {
        val teen = ProfileOptions(age = ProfileAge.TEEN)
        for (rating in listOf("TV-14", "15", "15+")) {
            assertTrue(teen.canWatch(rating, japanese = false, animated = false), rating)
            assertFalse(ProfileOptions(age = ProfileAge.CHILD).canWatch(rating, japanese = false, animated = false), rating)
        }
        for (rating in listOf("16", "16+", "17", "18", "TV-MA", "NC-17", null)) {
            assertFalse(teen.canWatch(rating, japanese = false, animated = false), rating)
        }
    }

    @Test
    fun youthPg12AllowsYoungerAnimeAndRejectsHigherRatedTitles() {
        val youth = decodeProfileOptions("TEEN", null, anime = null, settings = false, restricted = true, youthLimit = 12)
        assertTrue(youth.canWatch("PG", japanese = true, animated = true))
        assertTrue(youth.canWatch("PG-12", japanese = true, animated = true))
        assertFalse(youth.canWatch("TV-14", japanese = true, animated = true))
        assertTrue(youth.copy(youthLimit = 15).canWatch("TV-14", japanese = true, animated = true))
        assertFalse(youth.copy(allowAnime = false).canWatch("PG", japanese = true, animated = true))
    }

    @Test
    fun convertsLegacyRestrictedProfilesAndDropsSettingsGrantsForMinors() {
        val kids = decodeProfileOptions(null, null, anime = false, settings = true, restricted = true)
        assertEquals(ProfileAge.CHILD, kids.age)
        assertFalse(kids.allowSettings)
        assertTrue(ProfileOptions(age = ProfileAge.TEEN).canWatch("TV-14", japanese = false, animated = false))
    }

    @Test
    fun teenagersHaveMusicWhileKidsDoNot() {
        assertTrue(ProfileOptions(age = ProfileAge.TEEN).allowsMusic)
        assertFalse(ProfileOptions(age = ProfileAge.CHILD).allowsMusic)
    }

    @Test
    fun parentalPinProtectsAdminAndExitFromRestrictedProfiles() {
        assertFalse(requiresParentalProfilePin(true, false, false, false))
        assertTrue(requiresParentalProfilePin(true, false, false, true))
        assertTrue(requiresParentalProfilePin(true, true, false, false))
        assertFalse(requiresParentalProfilePin(true, true, true, false))
        assertFalse(requiresParentalProfilePin(false, false, false, true))
    }
}
