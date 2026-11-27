package no.aura.box

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontFamily

/** Which build of AuraBox is running. Decides layout defaults and which features exist. */
enum class Device(val label: String) { DESKTOP("PC and Mac"), TABLET("Android tablet"), IPAD("iPad"), TV("Android TV") }

/** Small persistent key/value store (SharedPreferences, java.util.prefs or NSUserDefaults). */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    /** Secrets (API keys typed by the user). Encrypted where the platform offers it. */
    fun getSecret(key: String): String? = get("secret.$key")
    fun putSecret(key: String, value: String?) = put("secret.$key", value)
}

/** An installed app that can be started from AuraBox ("Alle apper"). Android only. */
data class AppEntry(val id: String, val label: String, val icon: ImageBitmap?)

interface AppCatalog {
    suspend fun list(): List<AppEntry>
    fun launch(id: String): Boolean
}

/** Everything AuraBox needs from the device it runs on. */
interface AuraPlatform {
    val device: Device
    val store: KeyValueStore
    /** A mouse or trackpad is the main pointer. */
    val hasMouse: Boolean
    /** Installed apps; null where a launcher makes no sense (desktop, iPad). */
    val apps: AppCatalog? get() = null
    /** Whether the device's own location can be used for the weather. */
    val locationSupported: Boolean get() = false
    /** Ask the operating system for location access; returns true when already granted. */
    fun requestLocationPermission(): Boolean = false
    /** Non-null after a platform permission prompt completes. */
    val locationPermissionResult: Boolean? get() = null
    /** Coarse device location, if allowed. Null falls back to a typed city or the time zone's city. */
    suspend fun deviceLocation(): Pair<Double, Double>? = null
    /** Things the TV app has that this build leaves out, for Settings → Om denne versjonen. */
    val notAvailable: List<String>
    /** The TV app's own integrations (AuraAmp/AMC, AuraConnect, SIMKL, Spotify, UltraMax). Null where not ported (iPad). */
    val extensions: AuraExtensions? get() = null
    /** A typeface for a genre card ("serif", "casual" …: the Android names the TV app uses). */
    fun genreFont(typeface: String, bold: Boolean, italic: Boolean): FontFamily
}

/** System back (Android's back gesture). A no-op where the platform has none; the UI always shows a back button too. */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)

/**
 * The integrations carried over from AuraOS TV. They are JVM code (sockets, JCA crypto, org.json, Media3), so Android
 * and desktop provide them; the UI calls them through this interface.
 */
data class HomeMusicPlaylist(val id: String, val title: String, val cover: String?)

interface AuraExtensions {
    /** Starts background work (AMC events, SIMKL sync, AuraConnect receiver). Called once from the app root. */
    @Composable fun Startup(ampEnabled: Boolean = true)
    /** The AuraAmp page (AMC library, Deezer, playlists, player). */
    @Composable fun MusicSidebar() {}
    @Composable fun MusicPage(openSettings: () -> Unit, query: String)
    /** Settings sections: UltraMax, SIMKL, AMC, AuraConnect, Deezer ARL, Spotify. */
    @Composable fun SettingsSections(ampEnabled: Boolean = true)
    /** Send a user-initiated local watchlist addition to connected services. */
    fun watchlistAdded(ref: no.aura.os.v2.tmdb.TitleRef)
    /** "Se nå" on a title page: UltraMax streams (with season/episode for series). */
    @Composable fun WatchActions(
        ref: no.aura.os.v2.tmdb.TitleRef, title: String, year: String?, seasons: Int?,
        season: Int? = null, episode: Int? = null, episodeTitle: String? = null, artwork: String? = null,
    )
    /** Starts the selected episode directly from its card or keyboard focus. */
    fun playEpisode(ref: no.aura.os.v2.tmdb.TitleRef, title: String, year: String?, season: Int, episode: Int, episodeTitle: String?, artwork: String?)
    /** Plex, Jellyfin and Emby: libraries and playback. */
    @Composable fun ServersPage(open: (no.aura.os.v2.tmdb.TmdbTitle) -> Unit, openSettings: () -> Unit)
    /** The video player, drawn by the app shell over the content area (or the whole window when [videoExpanded]). */
    @Composable fun Overlay()
    val videoExpanded: Boolean
    val musicExpanded: Boolean get() = false
    fun closeExpandedMusic() {}
    fun noteMusicInteraction() {}
    val seriesInProgress: Set<String> get() = emptySet()
    val followedMusicArtists: Set<String> get() = emptySet()
    suspend fun musicReleaseAlerts(from: String, through: String): List<ReleaseAlert> = emptyList()
    fun openMusicAlert(artistKey: String) {}
    fun openMusicPlaylist(id: String) {}
    val homeMusicPlaylists: List<HomeMusicPlaylist> get() = emptyList()
    @Composable fun MusicSettings() {}
    /** AuraConnect prompts (pairing approval, check numbers, "Play on") drawn above everything. */
    @Composable fun ConnectPrompts() {}
    /** Ambient mode settings (when it starts, after how long, background). */
    @Composable fun AmbientSettings() {}
    /** SIMKL's "plan to watch" keys, shown in Min liste. */
    val importedWatchlist: Set<String>
    /** SIMKL's "Fortsett å se" row on Home. */
    @Composable fun ContinueRow(vertical: Boolean = false, open: (no.aura.os.v2.tmdb.TmdbTitle) -> Unit)
}
