package no.aura.box

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.delay
import no.aura.box.ui.MatchCard
import no.aura.box.ui.FootballDetails
import no.aura.box.ui.SportApiPreferences
import no.aura.box.ui.SportsPage

/** Shared football state for clients that embed the sports UI in their own navigation shell. */
class EmbeddedSports(private val platform: AuraPlatform) {
    private val sports = Sports(platform)
    fun reloadProfilePreferences() = sports.reloadProfilePreferences()

    @Composable
    fun LiveBanner() {
        SportsLiveBanner(sports, visible = true)
    }

    @Composable
    fun Page(modifier: Modifier = Modifier, openSettings: () -> Unit) {
        CompositionLocalProvider(LocalPlatform provides platform) {
            Box(modifier) { SportsPage(sports, openSettings) }
        }
    }

    @Composable
    fun Preferences() {
        CompositionLocalProvider(LocalPlatform provides platform) {
            SportApiPreferences(sports)
        }
    }

    @Composable
    fun HomeMatch(modifier: Modifier = Modifier) {
        var selected by remember { mutableStateOf<FootballMatch?>(null) }
        LaunchedEffect(sports.configured) {
            while (sports.configured) {
                sports.refresh()
                delay(120_000)
            }
        }
        CompositionLocalProvider(LocalPlatform provides platform) {
            sports.favouriteMatch?.let { match -> MatchCard(match, modifier, sports) { selected = match } }
            selected?.let { match ->
                FootballDetails(sports, sports.matches.orEmpty().firstOrNull { it.id == match.id } ?: match) { selected = null }
            }
        }
    }
}
