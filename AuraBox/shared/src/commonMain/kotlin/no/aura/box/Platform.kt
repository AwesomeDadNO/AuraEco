package no.aura.box

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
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
data class AppEntry(val id: String, val label: String, val icon: ImageBitmap?, val category: String = "Other")

interface AppCatalog {
    fun requestDefaultHome(): Boolean = false
    val supportsDefaultHome: Boolean get() = false
    suspend fun list(): List<AppEntry>
    fun launch(id: String): Boolean
}

/** Everything AuraBox needs from the device it runs on. */
interface AuraPlatform {
    @Composable fun ProfilePhotoPicker(onPhoto: (ByteArray) -> Unit) {}
    val supportsEmbeddedTrailers: Boolean get() = false
    @Composable fun EmbeddedTrailer(videoId: String, close: () -> Unit) {}
    val device: Device
    val store: KeyValueStore
    /** A mouse or trackpad is the main pointer. */
    val hasMouse: Boolean
    /** Installed apps; null where a launcher makes no sense (desktop, iPad). */
    val apps: AppCatalog? get() = null
    val hasLocalNetworkAccess: Boolean get() = true
    fun requestLocalNetworkAccess() {}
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

@Composable
expect fun KeepPinDialogPosition()

/**
 * The integrations carried over from AuraOS TV. They are JVM code (sockets, JCA crypto, org.json, Media3), so Android
 * and desktop provide them; the UI calls them through this interface.
 */
data class HomeMusicPlaylist(val id: String, val title: String, val cover: String?)

enum class AuraIntegrationSection { Core, Connect, Connections, Playback }

data class ProfileSyncDevice(val id: String, val name: String)
data class IncomingProfileBackup(val serverId: String, val profileId: String, val sender: String)

data class AuraPlaybackPreferences(val height: Int = Int.MAX_VALUE, val audio: String = "", val subtitles: String = "")

data class AuraStoreModule(
    val name: String, val description: String, val enabled: Boolean, val requirement: String? = null,
    val toggle: (Boolean) -> Unit,
)

data class AuraStoreBuiltInPlugin(
    val enabled: Boolean, val setEnabled: (Boolean) -> Boolean, val content: @Composable () -> Unit,
)

class AuraStoreSource(val label: String, val provider: String, val height: Int, val url: String)

/** A title another device asked this TV to play: only what it is and where to start, never a link. */
data class RemoteVideo(val titleKey: String, val title: String, val season: Int?, val episode: Int?, val positionMs: Long)

interface AuraExtensions {
    val pluginPages: List<AuraPluginPage> get() = emptyList()
    @Composable fun PluginPage(page: AuraPluginPage, entry: Modifier = Modifier, onSettings: (() -> Unit)? = null, onPlay: ((String, String) -> Unit)? = null, onOpenTitle: ((no.aura.os.v2.tmdb.TmdbTitle) -> Unit)? = null, policy: ProfileOptions? = null) {}
    val hasAuraStore: Boolean get() = false
    val pluginCapacityCount: Int get() = 0
    @Composable fun ProfilePluginSwitches() {}
    val installedAuraStorePlugins: Int get() = 0
    fun hasAuraStoreSourceFor(titleKey: String): Boolean = false
    fun selectAuraStoreProfile(id: String, restricted: Boolean, policy: ProfileOptions? = null) {}
    val profileIptvSettings: no.aura.box.jvm.JvmPrefs? get() = null
    val profileUltraMax: UltraMaxPluginState? get() = null
    fun profileUltraMaxCode(): String? = null
    suspend fun connectProfileUltraMax(code: String): String = t("Could not save the connection.")
    suspend fun forgetProfileUltraMax() {}
    fun importLegacyUltraMax(enabled: Boolean?, code: String?): Boolean = false
    @Composable fun PluginsPage(ultraMax: AuraStoreBuiltInPlugin? = null) {}
    suspend fun auraStoreSources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> = emptyList()
    @Composable fun AuraStorePage(modules: List<AuraStoreModule>,
        ultraMax: AuraStoreBuiltInPlugin? = null,
        urlField: (@Composable (String, (String) -> Unit) -> Unit)? = null) {}
    /** AuraCore's smart home while AuraBox is paired with AuraCore; null otherwise. */
    val smartHome: SmartHomeLink? get() = null
    /** The active profile has the official AuraHome plugin installed and switched on (Smart home page, doorbell). */
    val smartHomePlugin: Boolean get() = false
    /** AuraHome's "Doorbell alerts" setting for the active profile. */
    val smartHomeDoorbell: Boolean get() = false
    /** Moves the old AuraHome module switch over to the plugin: installs AuraHome for the main profile. */
    fun adoptLegacySmartHome(): Boolean = false
    val hasAuraCoreMedia: Boolean get() = false
    @Composable fun CoreMediaPage(entry: Modifier = Modifier) {}
    /** Photos and videos the profile's phones backed up to AuraCore. */
    val hasAuraCorePhotos: Boolean get() = false
    @Composable fun PhotosPage(profileId: String) {}
    suspend fun coreMediaSources(title: String, titleKey: String, season: Int?, episode: Int?): List<AuraStoreSource> = emptyList()
    val sharedVideoActive: Boolean get() = false
    fun closeSharedVideo() {}
    fun selectMusicProfile(id: String) {}
    /** AuraPlay for video: [play] is called on the UI thread when a phone, pad or desktop asks this TV to play a title. */
    fun receiveRemoteVideo(play: ((RemoteVideo) -> Unit)?) {}
    fun portablePlayback(): AuraPlaybackPreferences = AuraPlaybackPreferences()
    @Composable fun LocalProfileSyncSettings() {}
    @Composable fun BindLocalProfiles(canManage: Boolean, rows: () -> List<AuraBackupProfile>, read: (String) -> String?,
        apply: (String, String) -> Boolean, changed: () -> Unit, connectSimkl: (suspend (String) -> Boolean)? = null, portableStore: KeyValueStore? = null,
        connectionsChanged: (suspend () -> Unit)? = null, parentalPin: ParentalPinAccess? = null,
        updateAge: (String, ProfileAge) -> Boolean = { _, _ -> false }) {}
    fun verifyPortableParentalPin(verifier: String, pin: String): Boolean = false
    fun localSharedWatchlist(profileId: String): Set<String> = emptySet()
    fun localSharedResume(profileId: String): List<AuraSyncResume> = emptyList()
    val profileSyncDevices: List<ProfileSyncDevice> get() = emptyList()
    val incomingProfileBackup: IncomingProfileBackup? get() = null
    fun dismissProfileBackupOffer() {}
    suspend fun sendProfileBackupOffer(deviceId: String, profileId: String): Boolean = false
    suspend fun backupAuraProfile(profile: AuraBackupProfile, archive: String): String? = t("AuraCore is unavailable.")
    suspend fun readProfileArchive(profileId: String): String? = null

    suspend fun saveAuraProfileBackup(profiles: List<AuraBackupProfile>): AuraProfileBackupResult =
        AuraProfileBackupResult.Failed(t("AuraCore is unavailable."))
    suspend fun fetchAuraProfileBackup(): AuraProfileBackupResult = AuraProfileBackupResult.Failed(t("AuraCore is unavailable."))
    val auraSyncServer: String? get() = null
    val auraAutoSync: Boolean get() = true
    fun updateAuraAutoSync(enabled: Boolean) {}
    suspend fun managedAuraProfiles(): AuraManagedProfiles? = null
    suspend fun restoreDeletedAuraProfile(profile: AuraBackupProfile): String? =
        t("Profile recovery requires an updated AuraCore server.")
    suspend fun removeAuraProfile(id: String, backupOnly: Boolean): Boolean = false
    suspend fun mergeAuraProfiles(keep: String, remove: String): String? = null
    suspend fun writeAuraSettings(data: String): Boolean = false
    suspend fun readAuraSettings(): String? = null
    suspend fun fetchAuraVideoSync(profileId: String = "p_admin"): AuraVideoSync? = null
    suspend fun pushAuraVideoChange(key: String, watchlist: Boolean, enabled: Boolean, profileId: String = "p_admin"): Boolean = false

    val syncSimklPlayback: Boolean get() = false
    val ambientActive: Boolean get() = false
    fun reloadAuraCoreConnection() {}
    /** Starts background work (AMC events, SIMKL sync, AuraConnect receiver). Called once from the app root. */
    @Composable fun Startup(ampEnabled: Boolean = true, receiveAuraPlay: Boolean = false)
    /** The AuraAmp page (AMC library, Deezer, playlists, player). */
    @Composable fun MusicSidebar() {}
    @Composable fun MusicPlaybackAccounting() {}
    @Composable fun MusicPage(openSettings: () -> Unit, query: String)
    /** Settings sections: UltraMax, SIMKL, AMC, AuraConnect, Deezer ARL, Spotify. */
    @Composable fun SettingsSections(ampEnabled: Boolean = true, section: AuraIntegrationSection = AuraIntegrationSection.Connections)
    /** Send a user-initiated local watchlist addition to connected services. */
    fun watchlistAdded(ref: no.aura.os.v2.tmdb.TitleRef)
    /** "Se nå" on a title page: UltraMax streams (with season/episode for series). */
    @Composable fun resumeEpisode(ref: no.aura.os.v2.tmdb.TitleRef): Pair<Int, Int>? = null
    @Composable fun WatchActions(
        ref: no.aura.os.v2.tmdb.TitleRef, title: String, year: String?, seasons: Int?,
        season: Int? = null, episode: Int? = null, episodeTitle: String? = null, artwork: String? = null,
    )
    /** Starts the selected episode directly from its card or keyboard focus. */
    fun playEpisode(ref: no.aura.os.v2.tmdb.TitleRef, title: String, year: String?, season: Int, episode: Int, episodeTitle: String?, artwork: String?, history: KeyValueStore? = null, syncSimkl: Boolean = false, auraProfile: String = "p_admin")
    /** Plex, Jellyfin and Emby: libraries and playback. */
    @Composable fun ServersPage(open: (no.aura.os.v2.tmdb.TmdbTitle) -> Unit, openSettings: () -> Unit)
    /** The video player, drawn by the app shell over the content area (or the whole window when [videoExpanded]). */
    @Composable fun Overlay()
    val videoExpanded: Boolean
    val musicExpanded: Boolean get() = false
    fun closeExpandedMusic() {}
    fun closeProfilePlayback() {}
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
    /** A remote-control button in the corner that steers a paired TV; [bottomInset] keeps it above a bottom menu. */
    @Composable fun RemoteButton(bottomInset: androidx.compose.ui.unit.Dp) {}
    /** Ambient mode settings (when it starts, after how long, background). */
    @Composable fun AmbientSettings() {}
    /** SIMKL's "plan to watch" keys, shown in Min liste. */
    val importedWatchlist: Set<String>
    /** SIMKL's "Fortsett å se" row on Home. */
    @Composable fun ContinueRow(vertical: Boolean = false, portrait: Boolean = false, open: (no.aura.os.v2.tmdb.TmdbTitle) -> Unit)
}
