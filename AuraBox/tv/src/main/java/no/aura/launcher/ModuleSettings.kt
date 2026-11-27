package no.aura.launcher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class ModuleFlags(val amp: Boolean = true, val sports: Boolean = true, val live: Boolean = true)

internal fun visibleDestinations(flags: ModuleFlags, hasVideoServer: Boolean): List<Destination> =
    Destination.entries.filter { destination ->
        when (destination) {
            Destination.Music -> flags.amp
            Destination.Sports -> flags.sports
            Destination.Live -> flags.live
            Destination.MediaServer -> hasVideoServer
            else -> true
        }
    }

internal fun safeDestination(active: Destination, visible: List<Destination>): Destination =
    active.takeIf { it in visible } ?: Destination.Home

internal class ModuleSettings(context: Context) {
    private val prefs = context.getSharedPreferences("aura_modules", 0)
    var flags by mutableStateOf(load())
        private set

    private fun load() = ModuleFlags(
        amp = prefs.getBoolean("amp", true),
        sports = prefs.getBoolean("sports", true),
        live = prefs.getBoolean("live", true),
    )

    fun setAmp(enabled: Boolean) = update(flags.copy(amp = enabled))
    fun setSports(enabled: Boolean) = update(flags.copy(sports = enabled))
    fun setLive(enabled: Boolean) = update(flags.copy(live = enabled))

    private fun update(next: ModuleFlags) {
        flags = next
        prefs.edit().putBoolean("amp", next.amp).putBoolean("sports", next.sports).putBoolean("live", next.live).apply()
    }
}
