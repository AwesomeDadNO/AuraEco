package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import no.aura.box.ui.FilterButton

enum class ProfileAge(val label: String) { ADULT("Adult"), TEEN("Teen"), CHILD("Kids") }
enum class ProfileIdentity(val label: String) { UNSPECIFIED("Unspecified"), MAN("Man"), WOMAN("Woman"), BOY("Boy"), GIRL("Girl") }

data class ProfileOptions(
    val age: ProfileAge = ProfileAge.ADULT,
    val identity: ProfileIdentity = ProfileIdentity.UNSPECIFIED,
    val allowAnime: Boolean = false,
    val allowSettings: Boolean = false,
) {
    val restricted get() = age != ProfileAge.ADULT
    val allowsMusic get() = age != ProfileAge.CHILD
    fun canWatch(certification: String?, japanese: Boolean, animated: Boolean): Boolean {
        if (!restricted) return true
        if (japanese && animated && !allowAnime) return false
        val rating = certification?.trim()?.uppercase() ?: return false
        return rating in childRatings || (age == ProfileAge.TEEN && rating in teenRatings)
    }

    private companion object {
        val childRatings = setOf("A", "AL", "U", "G", "PG", "TV-Y", "TV-Y7", "TV-Y7-FV", "TV-G", "TV-PG", "0", "6", "7", "9", "9+")
        val teenRatings = setOf("PG-13", "TV-14", "12", "12+", "13", "13+", "14", "14+", "15", "15+", "16", "16+")
    }
}

fun explicitProfileAge(age: String?, restricted: Boolean): ProfileAge? =
    ProfileAge.entries.firstOrNull { it.name == age && (it != ProfileAge.ADULT) == restricted }

fun decodeProfileOptions(age: String?, identity: String?, anime: Boolean, settings: Boolean, restricted: Boolean): ProfileOptions {
    val group = explicitProfileAge(age, restricted)
        ?: if (restricted) ProfileAge.CHILD else ProfileAge.ADULT
    return ProfileOptions(group, ProfileIdentity.entries.firstOrNull { it.name == identity } ?: ProfileIdentity.UNSPECIFIED,
        allowAnime = restricted && anime, allowSettings = !restricted && settings)
}

fun requiresParentalProfilePin(hasParentalPin: Boolean, fromRestricted: Boolean, toRestricted: Boolean, toAdmin: Boolean): Boolean =
    hasParentalPin && (toAdmin || fromRestricted && !toRestricted)

val LocalProfileSettingsAccess = staticCompositionLocalOf { true }

@Composable
fun ProfileOptionsFields(options: ProfileOptions, canChooseAge: Boolean, canGrantSettings: Boolean, canSetAnime: Boolean = true,
    change: (ProfileOptions) -> Unit) {
    if (canChooseAge) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileAge.entries.forEach { age ->
            FilterButton(t(age.label), options.age == age) {
                change(options.copy(age = age, allowSettings = options.allowSettings && age == ProfileAge.ADULT))
            }
        }
    }
    Text(t("Profile identity"))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ProfileIdentity.entries.forEach { identity ->
            FilterButton(t(identity.label), options.identity == identity) { change(options.copy(identity = identity)) }
        }
    }
    if (options.restricted && canSetAnime) FilterButton(t("Allow anime"), options.allowAnime) {
        change(options.copy(allowAnime = !options.allowAnime))
    }
    if (canGrantSettings && !options.restricted) FilterButton(t("Allow access to Settings"), options.allowSettings) {
        change(options.copy(allowSettings = !options.allowSettings))
    }
}
