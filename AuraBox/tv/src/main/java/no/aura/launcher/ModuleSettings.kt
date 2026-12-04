package no.aura.launcher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal data class ModuleFlags(
    val live: Boolean = true,
    val anime: Boolean = true,
    /** The old AuraHome module switch: only read to move it over to the AuraHome plugin, and kept in backups. */
    val auraHome: Boolean = true,
    val auraLibrary: Boolean = true,
)

internal fun visibleDestinations(flags: ModuleFlags, hasVideoServer: Boolean, ampInstalled: Boolean = false): List<Destination> =
    Destination.entries.filter { destination ->
        when (destination) {
            Destination.Music -> ampInstalled
            Destination.Live -> flags.live
            Destination.Anime -> flags.anime
            Destination.CoreMedia -> flags.auraLibrary
            Destination.MediaServer -> hasVideoServer
            else -> true
        }
    }

internal fun safeDestination(active: Destination, visible: List<Destination>): Destination =
    active.takeIf { it in visible } ?: Destination.Home

internal class ModuleSettings(context: Context, namespace: String = "aura_modules", private val defaults: ModuleFlags = ModuleFlags()) {
    private val prefs = context.getSharedPreferences(namespace, 0)
    var flags by mutableStateOf(load())
        private set

    private fun load() = ModuleFlags(
        live = prefs.getBoolean("live", defaults.live),
        anime = prefs.getBoolean("anime", defaults.anime),
        auraHome = prefs.getBoolean("auraHome", defaults.auraHome),
        auraLibrary = prefs.getBoolean("auraLibrary", defaults.auraLibrary),
    )

    fun setAnime(enabled: Boolean) = update(flags.copy(anime = enabled))
    fun setLive(enabled: Boolean) = update(flags.copy(live = enabled))
    fun setAuraLibrary(enabled: Boolean) = update(flags.copy(auraLibrary = enabled))
    fun setAuraHome(enabled: Boolean) = update(flags.copy(auraHome = enabled))

    private fun update(next: ModuleFlags) {
        flags = next
        prefs.edit().putBoolean("live", next.live).putBoolean("anime", next.anime)
            .putBoolean("auraHome", next.auraHome).putBoolean("auraLibrary", next.auraLibrary).apply()
    }
}
