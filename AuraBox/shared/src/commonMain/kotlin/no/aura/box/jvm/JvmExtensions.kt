package no.aura.box.jvm

import no.aura.box.t
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import no.aura.box.AuraExtensions
import no.aura.box.AuraStoreSource
import no.aura.box.Catalog
import no.aura.box.ProfileAge
import no.aura.box.ProfileOptions
import no.aura.box.KeyValueStore
import no.aura.box.LocalPlatform
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.box.resources.*
import no.aura.box.ui.*
import no.aura.corelink.coreMediaId
import no.aura.cortex.AuraConnect
import no.aura.cortex.AuraPlaySource
import no.aura.os.v2.simkl.SimklPin
import no.aura.os.v2.simkl.SimklPinStatus
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TitleRef
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.ultramax.UltraStream
import org.jetbrains.compose.resources.painterResource
import no.aura.compat.URI

/** The TV app's integrations for Android and desktop, with touch/mouse UI. */
class JvmExtensions(internal val env: JvmEnv) : AuraExtensions {
    override val syncSimklPlayback = true
    internal val auraCore = createAuraCore(env)
    private val coreMedia = no.aura.corelink.CoreMedia(auraCore)
    private val coreVideoRelay by lazy { StreamProxy() }
    private fun coreVideoUrl(url: String): String =
        if (no.aura.compat.AuraTrust.mediaOverTls) url else coreVideoRelay.serve(url, emptyMap())

    override val hasAuraCoreMedia get() = auraCore.server != null && !auraStoreRestricted
    override val hasAuraCorePhotos get() = auraCore.server != null

    @Composable
    override fun PhotosPage(profileId: String) = AuraPhotosPage(auraCore, profileId) { photo ->
        photo.url?.let { url -> video = VideoSession(photo.name.ifBlank { t("Video") }, listOf(VideoSource("AuraCore", "", "") { coreVideoUrl(url) })) }
    }
    override val sharedVideoActive get() = video != null
    override fun closeSharedVideo() { video = null; videoExpanded = false }

    @Composable
    override fun CoreMediaPage(entry: Modifier) {
        if (!hasAuraCoreMedia) return
        key(auraCore.server?.id) {
            AuraCoreMediaPage(coreMedia, entry) { item, file ->
                val medium = when (item.kind) {
                    no.aura.corelink.CoreMediaKind.Movies -> no.aura.box.PlaybackMedium.Movie
                    no.aura.corelink.CoreMediaKind.Shows -> no.aura.box.PlaybackMedium.Series
                    else -> null
                }
                playVideo(VideoSession(file.title.ifBlank { item.title },
                    listOf(VideoSource("AuraCore", item.title, file.quality) { coreVideoUrl(file.url) }),
                    artwork = item.artwork, audioLanguage = audioLanguage.ifBlank { null },
                    subtitleLanguage = subtitleLanguage.ifBlank { null }, playbackMedium = medium))
            }
        }
    }

    override suspend fun coreMediaSources(title: String, titleKey: String, season: Int?, episode: Int?): List<no.aura.box.AuraStoreSource> {
        if (!hasAuraCoreMedia) return emptyList()
        val ref = TitleRef.parse(titleKey) ?: return emptyList()
        val series = ref.type == MediaType.TV
        if (series && (season == null || episode == null)) return emptyList()
        val item = coreMedia.match(title, ref.id, series) ?: return emptyList()
        return coreMedia.files(item).orEmpty().filter {
            !series || it.season == season && episode != null && it.episode?.let { first -> episode in first..(it.episodeEnd ?: first) } == true
        }.map { file ->
            no.aura.box.AuraStoreSource(file.quality.ifBlank { "AuraCore" }, "AuraCore", file.height, coreVideoUrl(file.url))
        }
    }
    private val coreSmartHome = object : no.aura.box.SmartHomeLink {
        override suspend fun snapshot() = (auraCore.home() as? no.aura.corelink.CoreResult.Ok)?.data
        override suspend fun action(id: String, action: String, value: Double?) =
            auraCore.homeAction(id, action, value) is no.aura.corelink.CoreResult.Ok
        override suspend fun actionOption(id: String, action: String, option: String) =
            auraCore.homeAction(id, action, option = option) is no.aura.corelink.CoreResult.Ok
        override suspend fun events(onEvent: suspend (Map<String, Any?>) -> Unit) = auraCore.homeEvents(onEvent)
    }
    /** Reads AuraCore's pairing state, so the menu entry appears and disappears with the pairing. */
    override val smartHome: no.aura.box.SmartHomeLink? get() = if (auraCore.server != null) coreSmartHome else null
    override suspend fun saveAuraProfileBackup(profiles: List<no.aura.box.AuraBackupProfile>): no.aura.box.AuraProfileBackupResult {
        val active = auraCore.musicSession ?: return no.aura.box.AuraProfileBackupResult.Failed(t("Connect AuraCore in Settings first."))
        for (profile in profiles) {
            if (auraCore.musicSession !== active) return no.aura.box.AuraProfileBackupResult.Failed(t("AuraCore connection changed."))
            val result = auraCore.saveProfile(profile.id, profileMetadata(profile))
            if (result is no.aura.corelink.CoreResult.Error) return no.aura.box.AuraProfileBackupResult.Failed(result.description)
        }
        return no.aura.box.AuraProfileBackupResult.Loaded(profiles, "")
    }

    private fun profileMetadata(profile: no.aura.box.AuraBackupProfile) = mapOf(
        "name" to profile.name, "is_kids" to profile.child, "avatar" to profile.avatar.toString(),
        "age_group" to profile.age.name.lowercase(),
    )

    override suspend fun restoreDeletedAuraProfile(profile: no.aura.box.AuraBackupProfile): String? {
        val result = auraCore.restoreDeletedProfile(profile.id, profileMetadata(profile))
        return when (result) {
            is no.aura.corelink.CoreResult.Ok -> null
            is no.aura.corelink.CoreResult.Error -> if (result.status == 404 || result.status == 405)
                t("Profile recovery requires an updated AuraCore server.") else result.description
        }
    }

    override suspend fun fetchAuraProfileBackup(): no.aura.box.AuraProfileBackupResult {
        val connection = auraCore.musicSession ?: return no.aura.box.AuraProfileBackupResult.Failed(t("Connect AuraCore in Settings first."))
        val profiles = auraCore.profiles()
        if (profiles is no.aura.corelink.CoreResult.Error) return no.aura.box.AuraProfileBackupResult.Failed(profiles.description)
        val state = auraCore.syncState()
        if (auraCore.musicSession !== connection) return no.aura.box.AuraProfileBackupResult.Failed(t("AuraCore connection changed."))
        val rows = (profiles as? no.aura.corelink.CoreResult.Ok)?.data?.get("profiles")
        return no.aura.box.AuraProfileBackupResult.Loaded(no.aura.box.decodeAuraProfiles(rows),
            when (state) {
                is no.aura.corelink.CoreResult.Ok -> t("AuraSync profile: %s", state.data["profile_id"] ?: "—")
                is no.aura.corelink.CoreResult.Error -> state.description
            })
    }
    override suspend fun backupAuraProfile(profile: no.aura.box.AuraBackupProfile, archive: String): String? {
        val connection = auraCore.musicSession ?: return t("Connect AuraCore in Settings first.")
        val registration = saveAuraProfileBackup(listOf(profile))
        if (registration is no.aura.box.AuraProfileBackupResult.Failed) return registration.message
        if (auraCore.musicSession !== connection) return t("AuraCore connection changed.")
        val body = readPluginArchive(profile.id, archive) ?: return t("Could not back up settings.")
        val result = auraCore.writeProfileArchive(profile.id, JSONObject(body).put("backup_device", env.deviceName).toString())
        return (result as? no.aura.corelink.CoreResult.Error)?.description
    }
    override suspend fun managedAuraProfiles(): no.aura.box.AuraManagedProfiles? {
        val result = auraCore.managedProfiles() as? no.aura.corelink.CoreResult.Ok ?: return null
        val aliases = (result.data["aliases"] as? Map<*, *>).orEmpty().entries.mapNotNull { (id, canonical) ->
            if (id is String && canonical is String) id to canonical else null
        }.toMap()
        return no.aura.box.AuraManagedProfiles(no.aura.box.decodeAuraProfiles(result.data["profiles"]), aliases)
    }
    override suspend fun removeAuraProfile(id: String, backupOnly: Boolean) =
        auraCore.removeManagedProfile(id, backupOnly) is no.aura.corelink.CoreResult.Ok
    override suspend fun mergeAuraProfiles(keep: String, remove: String): String? =
        (auraCore.mergeManagedProfiles(keep, remove) as? no.aura.corelink.CoreResult.Ok)?.data?.get("profile_id") as? String
    override suspend fun readProfileArchive(profileId: String) =
        auraCore.readProfileArchive(profileId)?.also { restorePluginArchive(profileId, it) }
    override val profileSyncDevices get() = amp.profileSyncDevices
    override val incomingProfileBackup get() = amp.incomingProfileBackup
    override fun dismissProfileBackupOffer() { amp.incomingProfileBackup = null }
    override suspend fun sendProfileBackupOffer(deviceId: String, profileId: String): Boolean {
        return amp.sendProfileBackupOffer(deviceId, auraCore.server?.id ?: return false, profileId)
    }

    private val syncOptions = env.prefs("aura_sync_options")
    override var auraAutoSync by mutableStateOf(syncOptions.getBoolean("automatic", true))
        private set
    override fun updateAuraAutoSync(enabled: Boolean) {
        syncOptions.putBoolean("automatic", enabled)
        auraAutoSync = enabled
    }
    override suspend fun writeAuraSettings(data: String): Boolean {
        val pluginData = pluginProfiles.snapshot("p_admin")
        val portable = if (pluginData == null) data else JSONObject(data).put(PluginProfileKey, pluginData).toString()
        return auraCore.writeProfileArchive("p_admin", portable, "aurabox.shared-settings.v1") is no.aura.corelink.CoreResult.Ok
    }

    override suspend fun readAuraSettings(): String? = auraCore.readProfileArchive("p_admin", "aurabox.shared-settings.v1")?.also {
        val snapshot = runCatching { JSONObject(it).opt(PluginProfileKey) as? String }.getOrNull()
        if (snapshot != null && pluginProfiles.merge("p_admin", snapshot) && pluginProfile == "p_admin") reloadPluginProfile()
    }

    override val auraSyncServer get() = auraCore.server?.id
    private val auraResume = mutableStateMapOf<String, List<ResumeItem>>()
    override suspend fun fetchAuraVideoSync(profileId: String): no.aura.box.AuraVideoSync? {
        val connection = auraCore.musicSession ?: return null
        val state = (auraCore.syncState(profileId) as? no.aura.corelink.CoreResult.Ok)?.data ?: return null
        if (auraCore.musicSession !== connection) return null
        return no.aura.box.parseAuraVideoSync(state).also { video ->
            auraResume[profileId] = video.resume.mapNotNull { entry ->
                val ref = TitleRef.parse(entry.refKey) ?: return@mapNotNull null
                ResumeItem("aurasync:${entry.refKey}:${entry.season}:${entry.episode}", entry.title, null, "AuraSync",
                    entry.updatedAtMs, ref, entry.season, entry.episode, entry.positionMs, entry.fraction)
            }
        }
    }
    override suspend fun pushAuraVideoChange(key: String, watchlist: Boolean, enabled: Boolean, profileId: String): Boolean {
        if (auraCore.server == null) return false
        val ref = TitleRef.parse(key) ?: return false
        val result = if (watchlist) auraCore.syncWatchlist(key, if (ref.type == MediaType.MOVIE) "movie" else "tv", enabled, profileId)
        else auraCore.syncLike("media", key, enabled, profileId = profileId)
        return result is no.aura.corelink.CoreResult.Ok
    }
    internal val amp = AmpConnections(env).also { amp ->
        amp.tailnetAddresses = { name, type ->
            val devices = (auraCore.linkDevices() as? no.aura.corelink.CoreResult.Ok)?.data?.get("devices") as? List<*>
            devices.orEmpty().mapNotNull { it as? Map<*, *> }
                .filter { (it["name"] as? String).equals(name, ignoreCase = true) && it["type"] == type }
                .flatMap { (it["addresses"] as? List<*>).orEmpty().filterIsInstance<String>() }
        }
    }
    internal val amc = AmcConnection(auraCore)
    override fun reloadAuraCoreConnection() = auraCore.reloadPairing()
    internal val simkl = Simkl(env)
    private val musicSyncWrites = Channel<suspend () -> Unit>(64)
    private var musicSyncBusy = false

    suspend fun refreshAuraMusicSync() {
        if (musicProfile != "main") return
        val server = auraCore.server ?: return
        if (musicSyncBusy) return
        musicSyncBusy = true
        try {
            val data = (auraCore.syncState() as? no.aura.corelink.CoreResult.Ok)?.data ?: return
            if (auraCore.server != server || musicProfile != "main") return
            fun rows(value: Any?) = (value as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }
            fun Map<*, *>.str(key: String) = (this[key] as? String).orEmpty()
            val likes = data["likes"] as? Map<*, *>
            val tracks = rows(likes?.get("tracks")).mapNotNull { row ->
                val id = row.str("entity_id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                AmpTrack(id, row.str("title"), row.str("subtitle"), publicHttps(row.str("image_url")))
            }
            val artists = rows(likes?.get("artists")).mapNotNull { row ->
                val id = row.str("entity_id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                id to AmpFollowedArtist(row.str("title").ifBlank { id }, publicHttps(row.str("image_url")))
            }.toMap()
            ownerAmpLibrary.applySyncedLikes(tracks, artists, server.id)
            rows(data["playlists"]).filter { it.str("kind") == "music" }.take(50).reversed().forEach { row ->
                val id = row.str("playlist_id").takeIf(String::isNotBlank) ?: return@forEach
                val items = rows(row["items"]).sortedBy { (it["sort_order"] as? Number)?.toInt() ?: 0 }.mapNotNull { item ->
                    val track = item.str("media_id").takeIf(String::isNotBlank) ?: return@mapNotNull null
                    no.aura.cortex.AuraTrackReference(track, item.str("title"), item.str("subtitle"),
                        (item["duration_ms"] as? Number)?.toLong() ?: 0L, cover = publicHttps(item.str("image_url")),
                        album = item.str("album").ifBlank { null })
                }
                runCatching { amp.importPlaylist(no.aura.cortex.AuraPlaylistReference(id, row.str("name"), row.str("description"), items), publish = false) }
            }
        } finally { musicSyncBusy = false }
    }
    internal val spotify = SpotifyImport(env.spotify, amp, env.vault("aura_spotify"))
    private val pluginDevicePrefs = env.prefs("aura_store")
    private val pluginProfiles = PluginProfiles(env.vault("aura_plugins_profiles"), pluginDevicePrefs, env.vault("aura_store"))
    private var pluginProfile by mutableStateOf("p_admin")
    private var auraStoreRestricted by mutableStateOf(false)
    private var auraStorePolicy by mutableStateOf<ProfileOptions?>(null)
    private var pluginRevision by mutableIntStateOf(0)
    private fun profileCodeStore(id: String): no.aura.os.v2.ultramax.UltraCodeStore {
        val prefs = pluginProfiles.prefs(id)
        return object : no.aura.os.v2.ultramax.UltraCodeStore {
            override fun load() = no.aura.os.v2.ultramax.UltraCode.parse(prefs.getString("ultramax-code"))
            override fun save(code: no.aura.os.v2.ultramax.UltraCode) = prefs.putString("ultramax-code", code.value)
            override fun clear() { prefs.putString("ultramax-code", null) }
        }
    }
    internal val playback = PlaybackSettings({ profileCodeStore(pluginProfile) }, pluginProfiles.prefs(pluginProfile))
    private var activePluginPrefs by mutableStateOf(pluginProfiles.prefs(pluginProfile))
    private val auraStore = AuraStoreApi(activePluginPrefs)
    private var pluginShareTargets by mutableStateOf(emptyList<no.aura.box.AuraBackupProfile>())
    override val pluginPages get() = auraStore.pages.filter { !auraStoreRestricted || it.layout != "channels_epg" && it.key != no.aura.box.AuraIptvId }

    @Composable
    override fun PluginPage(page: no.aura.box.AuraPluginPage, entry: Modifier, onSettings: (() -> Unit)?, onPlay: ((String, String) -> Unit)?, onOpenTitle: ((no.aura.os.v2.tmdb.TmdbTitle) -> Unit)?, policy: no.aura.box.ProfileOptions?) {
        if (page !in pluginPages || auraStoreRestricted && policy == null) return
        val iptv = profileIptvSettings
        if (page.key == no.aura.box.AuraHomeId) {
            no.aura.box.ui.SmartHomePage(smartHome)
        } else if (page.key == no.aura.box.AuraIptvId && iptv != null) {
            SharedIptvPage(page.title, iptv, entry, onSettings) { url, title ->
                playVideo(VideoSession(title, listOf(VideoSource("Live TV", "", "") { url })))
            }
        } else {
            no.aura.box.PluginDocumentPage(page, entry, auraStore::pageDocument, onSettings, onPlay ?: { url, title -> playVideo(url, title) }, onOpenTitle, policy)
        }
    }

    override val profileIptvSettings get() = activePluginPrefs.takeIf {
        !auraStoreRestricted && auraStore.installed("no.aura.iptv")
    }
    override val smartHomePlugin get() = auraStore.installed(no.aura.box.AuraHomeId)
    override val smartHomeDoorbell get() = smartHomePlugin && AuraHomeProfileSettings(activePluginPrefs).doorbell
    override fun adoptLegacySmartHome(): Boolean {
        val main = pluginProfiles.prefs("p_admin")
        val rows = pluginRows(main)
        if (rows.any { no.aura.box.pluginJson(it["manifest"] as? String)?.get("id") == no.aura.box.AuraHomeId }) return true
        if (rows.size >= MaxInstalledPlugins) return false
        val next = rows + mapOf("url" to no.aura.box.AuraHomeUrl, "manifest" to no.aura.box.AuraHomeManifest)
        if (!main.putString("plugins", no.aura.os.v2.mediaserver.JsonOut.write(next))) return false
        if (pluginProfile == "p_admin") reloadPluginProfile()
        return true
    }
    override val profileUltraMax get() = playback.ultraMax
    override fun profileUltraMaxCode() = if (playback.ultraMax.connected) profileCodeStore(pluginProfile).load()?.value else null
    override suspend fun connectProfileUltraMax(code: String) = playback.connect(code)
    override suspend fun forgetProfileUltraMax() = playback.disconnect()
    override fun importLegacyUltraMax(enabled: Boolean?, code: String?): Boolean {
        val main = pluginProfiles.prefs("p_admin")
        if (enabled != null && !pluginProfiles.hasField("p_admin", "ultramax") && !main.putBoolean("ultramax", enabled)) return false
        val parsed = no.aura.os.v2.ultramax.UltraCode.parse(code)
        if (parsed != null && !pluginProfiles.hasField("p_admin", "ultramax-code") && !main.putString("ultramax-code", parsed.value)) return false
        if (pluginProfile == "p_admin") reloadPluginProfile()
        return true
    }
    override val hasAuraStore = true
    override val pluginCapacityCount get() = auraStore.installedCount
    override val installedAuraStorePlugins get() = auraStore.installedCount + if (playback.ultraMax.enabled) 1 else 0
    override fun hasAuraStoreSourceFor(titleKey: String) =
        (!auraStoreRestricted || auraStorePolicy?.age == ProfileAge.TEEN) && auraStore.supports(titleKey)

    override fun selectAuraStoreProfile(id: String, restricted: Boolean, policy: ProfileOptions?) {
        auraStoreRestricted = restricted
        auraStorePolicy = policy
        if (pluginProfile == id) return
        pluginProfile = id
        reloadPluginProfile()
    }

    private fun reloadPluginProfile() {
        val prefs = pluginProfiles.prefs(pluginProfile)
        activePluginPrefs = prefs
        auraStore.select(prefs)
        playback.ultraMax.restore(prefs.getString("ultramax")?.toBooleanStrictOrNull(), profileCodeStore(pluginProfile).load() != null) {
            prefs.putBoolean("ultramax", it)
        }
        pluginRevision++
    }

    private fun readPluginArchive(id: String, archive: String): String? {
        val payload = pluginProfiles.snapshot(id) ?: return archive
        val document = runCatching { JSONObject(archive) }.getOrNull() ?: return null
        val data = document.optJSONObject("data") ?: return null
        return document.put("data", data.put(PluginProfileKey, payload)).toString()
    }

    private fun restorePluginArchive(id: String, archive: String) {
        val raw = runCatching { JSONObject(archive).optJSONObject("data")?.opt(PluginProfileKey) as? String }.getOrNull() ?: return
        if (pluginProfiles.merge(id, raw) && id == pluginProfile) reloadPluginProfile()
    }

    override suspend fun auraStoreSources(titleKey: String, imdb: String?, season: Int?, episode: Int?): List<AuraStoreSource> {
        val profileId = pluginProfile
        val policy = auraStorePolicy
        val restricted = auraStoreRestricted
        var verifiedImdb = imdb
        if (restricted) {
            if (policy?.age != ProfileAge.TEEN) return emptyList()
            val ref = TitleRef.parse(titleKey) ?: return emptyList()
            val details = (Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return emptyList()
            val rating = details.norwegianCertification ?: details.certification
            if (!policy.canWatch(rating, details.originalLanguage == "ja", animated = true)) return emptyList()
            verifiedImdb = details.imdbId
        }
        fun sameProfile() = pluginProfile == profileId && auraStoreRestricted == restricted && auraStorePolicy == policy
        if (!sameProfile()) return emptyList()
        val sources = auraStore.sources(titleKey, verifiedImdb, season, episode)
        return sources.takeIf { sameProfile() }.orEmpty()
    }

    @Composable
    override fun AuraStorePage(modules: List<no.aura.box.AuraStoreModule>,
        ultraMax: no.aura.box.AuraStoreBuiltInPlugin?, urlField: (@Composable (String, (String) -> Unit) -> Unit)?) {
        val plugin = ultraMax ?: ultraMaxEntry()
        CompositionLocalProvider(LocalPluginSharing provides pluginSharing()) {
            if (auraStore.supported) auraStore.Content(modules, plugin, urlField)
            else UltraMaxStoreListing(plugin)
        }
    }

    private fun ultraMaxEntry() = no.aura.box.AuraStoreBuiltInPlugin(playback.ultraMax.enabled, playback.ultraMax::setEnabled) { UltraMaxSettings() }

    private fun pluginSharing(): PluginSharing? {
        if (pluginProfile != "p_admin" || auraStoreRestricted) return null
        return PluginSharing(pluginShareTargets.filter { it.id != pluginProfile }, pluginProfiles::share,
            if (playback.ultraMax.configured) pluginProfiles::shareUltraMax else null)
    }

    @Composable override fun ProfilePluginSwitches() = auraStore.ProfileSwitches(
        playback.ultraMax.takeIf { it.configured },
    )

    @Composable override fun PluginsPage(ultraMax: no.aura.box.AuraStoreBuiltInPlugin?) {
        CompositionLocalProvider(LocalPluginSharing provides pluginSharing()) {
            key(pluginProfile) { auraStore.Configure(ultraMax ?: ultraMaxEntry()) }
        }
    }
    internal val servers = MediaServers(env)
    private val ownerAmpLibrary = AmpLibrary(env.prefs("aura_amp_library"))
    private val profileMusicLibraries = mutableMapOf("main" to ownerAmpLibrary)
    private var musicProfile = "main"
    internal var ampLibrary by mutableStateOf(ownerAmpLibrary)
        private set

    override fun selectMusicProfile(id: String) {
        if (musicProfile == id) return
        val next = profileMusicLibraries.getOrPut(id) { AmpLibrary(env.prefs("aura_amp_library_$id")) }
        player.selectLibrary(next)
        amp.selectContentProfile(id)
        ampLibrary = next
        musicProfile = id
        quality = storedPlaybackQuality()
        audioLanguage = playbackPrefs.getString("audioLanguage").orEmpty()
        subtitleLanguage = playbackPrefs.getString("subtitleLanguage").orEmpty()
    }
    internal val player = AmpPlayer(env.audio(), amp, ampLibrary) { track ->
        track.cast?.let { castUrl(track, it) }
            ?: track.server?.let { (account, entry) -> servers.open(account, entry) }
            ?: track.id.takeIf { it.startsWith("amc:") }?.let { amc.streamUrl(it.removePrefix("amc:")) }
    }.also { amp.player = it }

    init {
        ampLibrary.onFavoriteChanged = { track, liked ->
            val session = auraCore.musicSession
            if (session != null) musicSyncWrites.trySend {
                if (auraCore.musicSession === session) auraCore.syncLike("track", track.id, liked, track.title, track.artist)
            }
        }
        ampLibrary.onArtistChanged = { key, followed ->
            val session = auraCore.musicSession
            if (session != null) musicSyncWrites.trySend {
                if (auraCore.musicSession === session) auraCore.syncLike("artist", key, followed,
                    ampLibrary.followedArtists[key]?.name ?: key)
            }
        }
        amp.onPlaylistImported = { list ->
            val session = auraCore.musicSession
            if (session != null) musicSyncWrites.trySend {
                if (auraCore.musicSession === session &&
                    auraCore.syncMusicPlaylist(list.id, list.title, list.description) is no.aura.corelink.CoreResult.Ok) {
                    for ((index, track) in list.tracks.withIndex()) {
                        if (auraCore.musicSession !== session) break
                        auraCore.syncMusicPlaylistItem(list.id, mapOf("item_id" to "track-$index",
                            "media_id" to track.id, "title" to track.title, "subtitle" to track.artist,
                            "duration_ms" to track.durationMs, "album" to track.album, "sort_order" to index))
                    }
                }
            }
        }
    }

    /**
     * AuraPlay v2: open a cast track from its own source with this device's access. Null = not reachable here, and the
     * player falls back to a Deezer match. Plex/Jellyfin/Emby need the same server signed in here; without a server id
     * from the sender, only an unambiguous single account of that kind is used.
     */
    private suspend fun localCastUrl(senderId: String, ref: String): String? {
        val cache = env.localCastAudioCache ?: return amp.openCastMedia(senderId, ref)
        var stream: String? = null
        return cache.load(senderId, ref) { amp.openCastMedia(senderId, ref).also { stream = it } } ?: stream
    }

    private suspend fun castUrl(track: AmpTrack, cast: CastRef): String? = runCatching {
        val ref = cast.ref ?: return@runCatching null
        when (cast.source) {
            AuraPlaySource.LOCAL -> cast.senderId?.let { localCastUrl(it, ref) }
            AuraPlaySource.PLEX, AuraPlaySource.JELLYFIN, AuraPlaySource.EMBY -> {
                val kind = when (cast.source) {
                    AuraPlaySource.PLEX -> no.aura.os.v2.mediaserver.ServerKind.PLEX
                    AuraPlaySource.JELLYFIN -> no.aura.os.v2.mediaserver.ServerKind.JELLYFIN
                    else -> no.aura.os.v2.mediaserver.ServerKind.EMBY
                }
                val candidates = servers.accounts.filter { it.kind == kind }
                val account = if (cast.server != null) candidates.firstOrNull { it.serverId == cast.server } else candidates.singleOrNull()
                account?.let {
                    servers.open(it, no.aura.os.v2.mediaserver.MediaEntry(ref, track.title,
                        no.aura.os.v2.mediaserver.EntryType.TRACK, artist = track.artist, album = track.album))
                }
            }
            AuraPlaySource.AMC -> if (amc.connected) {
                amc.streamUrl(ref.removePrefix("amc:"))
            } else null
            else -> null
        }
    }.getOrElse {
        if (it is kotlinx.coroutines.CancellationException) throw it
        null
    }
    private data class AuraProgress(val request: WatchRequest, val position: Long, val duration: Long, val status: String)
    private val auraProgress = Channel<AuraProgress>(24, kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST)
    private val watchlistAdds = Channel<TitleRef>(Channel.UNLIMITED)

    override val importedWatchlist: Set<String> get() = simkl.watchlist
    override fun watchlistAdded(ref: TitleRef) { watchlistAdds.trySend(ref) }

    // Video plays inside the app's window: the shell draws [Overlay] over the content (or over everything in fullscreen).
    private var video by mutableStateOf<VideoSession?>(null)
    private var preparingVideo by mutableStateOf<WatchRequest?>(null)
    data class SystemMusicState(val title: String, val artist: String, val playing: Boolean, val positionMs: Long, val durationMs: Long)

    val systemMusicState: SystemMusicState?
        get() {
            if (video != null || no.aura.box.VideoActivity.active) return null
            val track = player.queue.getOrNull(player.index) ?: return null
            return SystemMusicState(track.title, track.artist, player.playing, player.position(), player.duration())
        }

    fun systemMusicCommand(command: Int) {
        if (systemMusicState == null) return
        when (command) {
            1 -> player.toggle()
            2 -> player.next()
            3 -> player.previous()
            4 -> player.resume()
            5 -> player.pause()
        }
    }

    private data class WatchRequest(
        val ref: TitleRef, val title: String, val year: String?, val season: Int?, val episode: Int?,
        val episodeTitle: String?, val artwork: String?,
        val history: KeyValueStore? = null, val position: Long = 0, val syncSimkl: Boolean = false, val fraction: Float = 0f,
        val auraProfile: String = "p_admin",
    )
    private var pendingEpisode by mutableStateOf<WatchRequest?>(null)
    private var playbackNotice by mutableStateOf<String?>(null)
    override var videoExpanded by mutableStateOf(false)
    internal var ampPlayerMode by mutableStateOf<AmpPlayerMode?>(null)
    private val screensaverSettings = AmpScreensaverSettings(env.prefs("aura_amp_screensaver"))
    private var lastInteraction by mutableLongStateOf(0L)
    override fun noteMusicInteraction() {
        val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
        if (now - lastInteraction >= 250L) lastInteraction = now
    }
    override val ambientActive get() = ampPlayerMode == AmpPlayerMode.Screensaver
    override val musicExpanded: Boolean get() = ampPlayerMode != null && video == null
    override fun closeExpandedMusic() { ampPlayerMode = null }

    override val seriesInProgress: Set<String> get() =
        simkl.progress.mapNotNull { it.ref?.takeIf { ref -> ref.type == MediaType.TV }?.key }.toSet()
    override val followedMusicArtists: Set<String> get() = ampLibrary.followed
    internal var ampArtistRequest by mutableStateOf<String?>(null)
    override fun openMusicAlert(artistKey: String) { ampArtistRequest = artistKey }
    override fun receiveRemoteVideo(play: ((no.aura.box.RemoteVideo) -> Unit)?) { amp.onVideoPlay = play }
    internal var ampPlaylistRequest by mutableStateOf<String?>(null)
    override fun openMusicPlaylist(id: String) { ampPlaylistRequest = id }
    override val homeMusicPlaylists: List<no.aura.box.HomeMusicPlaylist> get() =
        amp.playlists.map { playlist ->
            no.aura.box.HomeMusicPlaylist(playlist.id, playlist.title, playlist.tracks.firstNotNullOfOrNull { it.cover })
        }
    override suspend fun musicReleaseAlerts(from: String, through: String): List<no.aura.box.ReleaseAlert> =
        followedMusicArtists.chunked(4).flatMap { keys -> kotlinx.coroutines.coroutineScope {
            keys.map { key -> async {
                val artist = if (key.startsWith("deezer:")) {
                    deezerArtist(key.removePrefix("deezer:"))
                } else {
                    val name = ampLibrary.followedArtists[key]?.name
                        ?: key.takeIf { it.startsWith("name:") }?.removePrefix("name:")
                    name?.let { deezerSearchArtists(it).firstOrNull { result -> result.name.equals(it, ignoreCase = true) } }
                } ?: return@async emptyList()
                deezerArtistAlbums(artist.id, artist.name).mapNotNull { album ->
                    val date = album.date?.takeIf { it in from..through } ?: return@mapNotNull null
                    val kind = when (album.type.lowercase()) {
                        "single" -> t("New single")
                        "ep" -> t("New EP")
                        else -> t("New album")
                    }
                    no.aura.box.ReleaseAlert("deezer-release:${album.id}", album.title, "${artist.name} · $kind", date, artistKey = artist.id)
                }
            } }.awaitAll()
        }.flatten() }

    /**
     * Built-in Tailscale through AuraCore: AuraCore returns its tailnet address and a one-time device key.
     * Returns null when connected, or a short reason. With [onlyIfNew] nothing happens once a tailnet is saved.
     */
    private suspend fun joinTailnetViaCore(onlyIfNew: Boolean): String? {
        val tailnet = env.tailnet?.takeIf { it.available } ?: return null
        if (tailnet.connectedAddress != null || (onlyIfNew && tailnet.configured)) return null
        val home = auraCore.musicSession?.address?.base
        val answer = auraCore.tailnetJoin()
        if (answer !is no.aura.corelink.CoreResult.Ok) {
            return (answer as? no.aura.corelink.CoreResult.Error)?.description ?: t("Could not reach AuraCore.")
        }
        val address = answer.data["address"] as? String
        val key = answer.data["auth_key"] as? String
        if (address == null || key == null) return t("AuraCore did not send a Tailscale key.")
        return if (tailnet.join(address, key, home, answer.data["hostname"] as? String)) null else t("Tailscale could not connect.")
    }

    internal fun playVideo(session: VideoSession) { player.pause(); videoExpanded = true; video = session }
    internal fun playVideo(url: String, title: String, label: String = title) = playVideo(
        VideoSession(title, listOf(VideoSource(label, "", "") { url }),
            audioLanguage = audioLanguage.ifBlank { null }, subtitleLanguage = subtitleLanguage.ifBlank { null })
    )

    private val playbackPrefs get() = env.prefs(if (musicProfile == "main") "aura_playback" else "aura_playback_$musicProfile")

    private fun storedPlaybackQuality() =
        PlaybackQuality.entries.firstOrNull { it.name == playbackPrefs.getString("quality") } ?: PlaybackQuality.HIGHEST
    private var audioLanguage by mutableStateOf(playbackPrefs.getString("audioLanguage").orEmpty())
    private var subtitleLanguage by mutableStateOf(playbackPrefs.getString("subtitleLanguage").orEmpty())
    var quality by mutableStateOf(storedPlaybackQuality())
        private set
    fun chooseQuality(q: PlaybackQuality) { quality = q; playbackPrefs.putString("quality", q.name) }

    @Composable
    override fun Overlay() {
        Box(Modifier.fillMaxSize()) {
            val session = video
            if (session != null) key(session) {
                env.VideoPlayer(session, videoExpanded, { videoExpanded = it }) { video = null; videoExpanded = false }
            }
            if (session == null) ampPlayerMode?.let { mode ->
                DisposableEffect(env) {
                    env.setMusicFullscreen(true)
                    onDispose { env.setMusicFullscreen(false) }
                }
                AmpFullscreenPlayer(player, mode, env, screensaverSettings, onModeChange = { ampPlayerMode = it })
            }
            preparingVideo?.let { request ->
                VideoLoadingSplash("AuraBox", request.artwork)
            }
            playbackNotice?.let { notice ->
                AlertDialog(
                    onDismissRequest = { playbackNotice = null },
                    text = { Text(notice) },
                    confirmButton = { TextButton(onClick = { playbackNotice = null }) { Text(t("Close")) } },
                )
            }
        }
    }

    override fun closeProfilePlayback() {
        video = null
        videoExpanded = false
        ampPlayerMode = null
        playbackNotice = null
        pendingEpisode = null
        player.pause()
    }

    override fun playEpisode(ref: TitleRef, title: String, year: String?, season: Int, episode: Int, episodeTitle: String?, artwork: String?, history: KeyValueStore?, syncSimkl: Boolean, auraProfile: String) {
        pendingEpisode = WatchRequest(ref, title, year, season, episode, episodeTitle, artwork, history, syncSimkl = syncSimkl, auraProfile = auraProfile)
        playbackNotice = null
    }

    @Composable
    override fun ConnectPrompts() = AuraConnectPrompts(amp)

    @Composable
    override fun RemoteButton(bottomInset: androidx.compose.ui.unit.Dp) = AuraRemoteButton(amp, bottomInset)

    override fun localSharedWatchlist(profileId: String) = amp.localProfileSync.sharedWatchlist(profileId)
    override fun localSharedResume(profileId: String) = amp.localProfileSync.sharedResume(profileId)

    @Composable
    override fun LocalProfileSyncSettings() = LocalProfileSyncSettings(amp)

    @Composable
    override fun BindLocalProfiles(canManage: Boolean, rows: () -> List<no.aura.box.AuraBackupProfile>, read: (String) -> String?,
        apply: (String, String) -> Boolean, changed: () -> Unit, connectSimkl: (suspend (String) -> Boolean)?, portableStore: KeyValueStore?,
        connectionsChanged: (suspend () -> Unit)?, parentalPin: no.aura.box.ParentalPinAccess?,
        updateAge: (String, no.aura.box.ProfileAge) -> Boolean) {
        val reader by rememberUpdatedState(read)
        val list by rememberUpdatedState(rows)
        val writer by rememberUpdatedState(apply)
        val notify by rememberUpdatedState(changed)
        val authorizeSimkl by rememberUpdatedState(connectSimkl)
        val extraStore by rememberUpdatedState(portableStore)
        val refreshConnections by rememberUpdatedState(connectionsChanged)
        val pinAccess by rememberUpdatedState(parentalPin)
        val setAge by rememberUpdatedState(updateAge)
        val recipients = if (canManage) rows() else emptyList()
        SideEffect { pluginShareTargets = recipients }
        val sync = amp.localProfileSync
        DisposableEffect(sync) {
            sync.profiles = LocalProfileSync.Profiles({ list() }, { id ->
                val raw = reader(id)?.let { readPluginArchive(id, it) }
                if (raw == null || id != "p_admin") raw else {
                    val archive = JSONObject(raw)
                    val data = archive.optJSONObject("data") ?: JSONObject()
                    data.put("music-playlists", amp.localPlaylistsSnapshot())
                    data.put("music-favorites", ownerAmpLibrary.localFavoritesSnapshot())
                    data.put("music-artists", ownerAmpLibrary.localArtistsSnapshot())
                    data.put("playback-quality", quality.name)
                    data.put("audio-language", audioLanguage)
                    data.put("subtitle-language", subtitleLanguage)
                    no.aura.box.portableSportsKeys.forEach { key ->
                        extraStore?.get(key)?.let { data.put(key, it) }
                    }
                    archive.put("data", data)
                    val imported = simkl.progress + if (auraAutoSync && auraCore.server != null) auraResume[id].orEmpty() else emptyList()
                    val rows = JSONArray(imported.sortedByDescending { it.updatedAt }.distinctBy { Triple(it.ref, it.season, it.episode) }
                        .take(50).map { item ->
                            JSONObject().put("ref", item.ref?.key).put("title", item.title).put("time", item.updatedAt)
                                .put("season", item.season ?: 0).put("episode", item.episode ?: 0)
                                .put("position", item.position).put("progress", item.progress.toDouble())
                        })
                    sync.webProjection(archive, simkl.watchlist, rows.toString())
                }
            }, { id, archive ->
                val applied = writer(id, archive)
                if (applied) restorePluginArchive(id, archive)
                if (applied && id == "p_admin") {
                    val data = JSONObject(archive).optJSONObject("data")
                    (data?.opt("music-playlists") as? String)?.let(amp::restoreLocalPlaylists)
                    ownerAmpLibrary.restoreLocalMusic(data?.opt("music-favorites") as? String, data?.opt("music-artists") as? String)
                    PlaybackQuality.entries.firstOrNull { it.name == data?.optString("playback-quality") }?.let(::chooseQuality)
                    (data?.opt("audio-language") as? String)?.takeIf(::validPlaybackLanguage)?.let {
                        audioLanguage = it
                        playbackPrefs.putString("audioLanguage", it)
                    }
                    (data?.opt("subtitle-language") as? String)?.takeIf(::validPlaybackLanguage)?.let {
                        subtitleLanguage = it
                        playbackPrefs.putString("subtitleLanguage", it)
                    }
                    no.aura.box.portableSportsKeys.forEach { key ->
                        (data?.opt(key) as? String)?.let { extraStore?.put(key, it) }
                    }
                }
                applied
            }, { notify() }, { token -> authorizeSimkl?.invoke(token) ?: simkl.connect(token) },
                { readPortableConnections() },
                { data -> applyPortableConnections(data, authorizeSimkl, refreshConnections) },
                { pinAccess?.read?.invoke() }, { pinAccess?.restore?.invoke(it) == true },
                { id, age -> setAge(id, age) })
            onDispose { sync.profiles = null }
        }
        SideEffect { sync.canManage = canManage }
        LaunchedEffect(sync.enabled, env.hasLocalNetworkAccess) {
            if (sync.enabled && env.hasLocalNetworkAccess) {
                amp.start(showCode = false)
                while (true) {
                    amp.refreshDevices()
                    amp.pollLocalProfiles()
                    delay(4_000)
                }
            }
        }
        if (canManage) {
            LocalProfileSyncConsent(amp, pinAccess)
            LocalSimklConsent(amp)
        } else SideEffect { sync.decline(); sync.declineSimkl() }
    }

    override fun verifyPortableParentalPin(verifier: String, pin: String): Boolean =
        runCatching { no.aura.box.jvm.verifyPortableParentalPin(verifier, pin) }.getOrDefault(false)

    override fun portablePlayback() = no.aura.box.AuraPlaybackPreferences(quality.height, audioLanguage, subtitleLanguage)

    private fun validPlaybackLanguage(value: String) = value.isEmpty() || value.matches(Regex("[a-z]{2,3}"))

    private suspend fun readPortableConnections(): String {
        val source = auraCore.server
        val invite = if (source != null) auraCore.createDeviceInvite() as? no.aura.corelink.CoreResult.Ok else null
        val address = invite?.data?.get("code") as? String
        return withContext(Dispatchers.IO) {
        JSONObject().put("version", 1)
            .put("ultra", pluginProfiles.prefs("p_admin").getString("ultramax-code"))
            .put("tailnet", env.tailnetInvite())
            .put("core", if (source != null && address != null) JSONObject()
                .put("id", source.id).put("address", source.address).put("code", address)
                .put("tls_pin", auraCore.serverFingerprint).toString() else null)
            .put("simkl", env.simklTokens.get(ServerProfile))
            .put("deezer", amp.arl())
            .put("spotify", spotify.sessionSnapshot())
            .put("servers", env.mediaAccounts.load(ServerProfile).takeIf { it.isNotEmpty() }
                ?.let(no.aura.os.v2.mediaserver.AccountCodec::encode))
            .toString()
        }
    }

    private suspend fun applyPortableConnections(raw: String, connect: (suspend (String) -> Boolean)?,
        refresh: (suspend () -> Unit)?): Boolean {
        val data = runCatching { JSONObject(raw) }.getOrNull() ?: return false
        if (data.optInt("version") != 1) return false
        var completed = 0
        var failed = false
        suspend fun apply(key: String, action: suspend (String) -> Boolean) {
            val value = data.opt(key) as? String ?: return
            if (action(value)) completed++ else failed = true
        }
        apply("tailnet") { env.applyTailnetInvite(it) }
        apply("core") { raw ->
            val invitation = runCatching { JSONObject(raw) }.getOrNull()
            val id = invitation?.optString("id").orEmpty()
            val address = invitation?.optString("address").orEmpty()
            val code = invitation?.optString("code").orEmpty()
            if (id.isBlank() || address.isBlank() || !code.matches(Regex("[0-9]{6}"))) false
            else if (auraCore.server?.id == id) true
            else {
                val tail = (data.opt("tailnet") as? String)?.let { runCatching { JSONObject(it) }.getOrNull()?.optString("address") }
                val addresses = listOfNotNull(tail?.takeIf { env.auraCoreRoute(it) != null }, address).distinct()
                val fingerprint = invitation?.optString("tls_pin")?.takeIf(String::isNotBlank)
                addresses.any {
                    auraCore.pair(it, code, expectedServer = id, expectedFingerprint = fingerprint) is no.aura.corelink.CoreResult.Ok
                }
            }
        }
        apply("ultra") { value ->
            val code = no.aura.os.v2.ultramax.UltraCode.parse(value)
            val saved = code != null && pluginProfiles.prefs("p_admin").putString("ultramax-code", code.value)
            if (saved && pluginProfile == "p_admin") reloadPluginProfile()
            saved
        }
        apply("simkl") { token ->
            val keys = runCatching { JSONObject(token) }.getOrNull()
            if (keys == null || !keys.optString("access_token").startsWith("simkl_at_") ||
                !keys.optString("refresh_token").startsWith("simkl_rt_") || keys.optLong("expires_at") <= 0) false
            else connect?.invoke(token) ?: simkl.connect(token)
        }
        apply("deezer") { amp.saveArl(it) }
        apply("spotify") { spotify.restoreSession(it) }
        apply("servers") { accounts ->
            val incoming = runCatching { no.aura.os.v2.mediaserver.AccountCodec.decode(accounts) }.getOrDefault(emptyList())
            if (incoming.isEmpty()) false else {
                val saved = withContext(Dispatchers.IO) {
                    val merged = (incoming + env.mediaAccounts.load(ServerProfile)).distinctBy { it.key }
                    env.mediaAccounts.save(ServerProfile, merged)
                }
                if (saved) {
                    servers.service.invalidateAccounts(ServerProfile)
                    servers.refresh()
                }
                saved
            }
        }
        if (completed > 0) refresh?.invoke()
        return completed > 0 && !failed
    }

    @Composable
    override fun AmbientSettings() = AmbientSettingsPanel(screensaverSettings)

    @Composable
    override fun Startup(ampEnabled: Boolean, receiveAuraPlay: Boolean) {
        env.RemoteHost()
        // Ambient mode: starts after [autoMinutes] without interaction — while AuraAmp plays, or anywhere in AuraBox —
        // but never while a video is on screen (AuraBox's own player or the TV's film/series player).
        val videoOnScreen = video != null || no.aura.box.VideoActivity.active
        LaunchedEffect(ampEnabled, player.playing, screensaverSettings.autoMinutes, screensaverSettings.scope,
            lastInteraction, ampPlayerMode, videoOnScreen) {
            val minutes = screensaverSettings.autoMinutes
            val wanted = when (screensaverSettings.scope) {
                AmbientScope.OFF -> false
                AmbientScope.AMP -> ampEnabled && player.playing
                AmbientScope.SYSTEM -> true
            }
            if (wanted && minutes > 0 && ampPlayerMode != AmpPlayerMode.Screensaver && !videoOnScreen) {
                delay(minutes * 60_000L)
                ampPlayerMode = AmpPlayerMode.Screensaver
            }
        }
        LaunchedEffect(videoOnScreen) {
            if (videoOnScreen && ampPlayerMode == AmpPlayerMode.Screensaver) ampPlayerMode = null
        }
        LaunchedEffect(Unit) { env.startAuraTailnet() }
        // Built-in Tailscale: once paired, ask AuraCore for a way in (it hands out a one-time device key).
        LaunchedEffect(auraCore.server?.id) { if (auraCore.server != null) joinTailnetViaCore(onlyIfNew = true) }
        LaunchedEffect(Unit) {
            val old = withContext(Dispatchers.IO) { env.ultraCodeStore.load() }
            if (old != null && importLegacyUltraMax(null, old.value)) withContext(Dispatchers.IO) { env.ultraCodeStore.clear() }
            playback.refresh()
        }
        LaunchedEffect(auraCore.musicSession, auraAutoSync, pluginProfile, auraStoreRestricted, pluginRevision) {
            val connection = auraCore.musicSession ?: return@LaunchedEffect
            if (!auraAutoSync || auraStoreRestricted) return@LaunchedEffect
            val id = pluginProfile
            while (true) {
                val state = auraCore.syncState(id) as? no.aura.corelink.CoreResult.Ok
                if (auraCore.musicSession !== connection) return@LaunchedEffect
                if (state != null) {
                    val remote = (state.data["preferences"] as? Map<*, *>)?.get(PluginProfileKey) as? String
                    if (remote != null && pluginProfiles.merge(id, remote)) reloadPluginProfile()
                    val local = pluginProfiles.snapshot(id)
                    if (local != null && local != remote) auraCore.writeProfileArchive(id, local, PluginProfileKey)
                }
                delay(15_000)
            }
        }
        LaunchedEffect(Unit) { servers.refresh() }
        LaunchedEffect(Unit) { for (write in musicSyncWrites) write() }
        LaunchedEffect(ampEnabled, auraCore.server) {
            while (ampEnabled && auraCore.server != null) { refreshAuraMusicSync(); delay(120_000) }
        }
        LaunchedEffect(Unit) { simkl.sendPlaybackUpdates() }
        LaunchedEffect(simkl.connected) {
            while (simkl.connected) { simkl.sync(); delay(120_000) }
        }
        // AuraConnect: listen for paired phones (AuraAmp / AuraMusicEngine) once it has been switched on.
        LaunchedEffect(ampEnabled, receiveAuraPlay, env.hasLocalNetworkAccess) {
            if (!env.hasLocalNetworkAccess) return@LaunchedEffect
            if (ampEnabled || receiveAuraPlay) amp.start(showCode = false)
            else { if (!amp.localProfileSync.enabled) amp.stop(); player.pause() }
        }
        LaunchedEffect(Unit) {
            for ((request, position, duration, status) in auraProgress) {
                val key = coreMediaId(request.ref.key, request.season, request.episode) ?: continue
                if (auraAutoSync && auraCore.server != null) auraCore.syncProgress(key, if (request.ref.type == MediaType.MOVIE) "movie" else "tv",
                    request.title, request.season, request.episode, position, duration, status, request.auraProfile)
            }
        }
        LaunchedEffect(auraCore.server) { auraResume.clear() }
        LaunchedEffect(Unit) { for (ref in watchlistAdds) simkl.addToWatchlist(ref) }
        LaunchedEffect(pendingEpisode) {
            val request = pendingEpisode ?: return@LaunchedEffect
            playbackNotice = startVideo(request)
            if (pendingEpisode == request) pendingEpisode = null
        }
        DisposableEffect(Unit) { onDispose { amp.stop(); player.release() } }
        LaunchedEffect(amc.connection, ampEnabled) {
            amc.reset()
            if (ampEnabled && amc.connected) { amc.refresh(); amc.refreshMusicState(); amc.events() }
        }
        LaunchedEffect(player.request) { if (player.request > 0) player.load(player.request) }
        val cache = env.localCastAudioCache
        val upcoming = player.queue.drop((player.index + 1).coerceAtLeast(0)).take(2)
        LaunchedEffect(player.request, player.remote, player.playing, upcoming) {
            if (cache == null || player.remote != null || !player.playing) return@LaunchedEffect
            for (track in upcoming) {
                val cast = track.cast?.takeIf { it.source == AuraPlaySource.LOCAL } ?: continue
                castUrl(track, cast)
            }
        }
        LaunchedEffect(player.advance) { if (player.advance > 0) player.next(automatic = true) }
    }

    // ---- AuraAmp -----------------------------------------------------------------

    @Composable override fun MusicSidebar() = AmpSidebar(this)

    @Composable override fun MusicPlaybackAccounting() =
        no.aura.box.RecordPlayback(player.playing, no.aura.box.PlaybackMedium.Music)

    @Composable
    override fun MusicPage(openSettings: () -> Unit, query: String) = AmpPage(this, openSettings, query)

    @Composable
    override fun ServersPage(open: (TmdbTitle) -> Unit, openSettings: () -> Unit) = ServersPage(this, open, openSettings)

    // ---- Se nå (UltraMax) --------------------------------------------------------

    /**
     * A match on a personal media server keeps its playback shortcut. AuraCore is the primary provider.
     * UltraMax is resolved when the preceding sources cannot be played.
     */
    @Composable
    private fun resumeForTitle(ref: TitleRef): List<ResumeItem> {
        val history = LocalPlatform.current.store
        val profile = no.aura.box.LocalAuraRemoteProfile.current
        val revision = resumeRevision
        val profileRevision = no.aura.box.LocalAuraProfileRevision.current
        val local = remember(history, revision, profileRevision) { localResume(history) }
        val watched = history.get("watched-episodes").orEmpty().split(',').toSet()
        return (local + peerResume(profile) + auraResume[profile].orEmpty()).filter {
            it.ref == ref && (it.position > 0 || it.progress > 0f) && it.progress < .95f &&
                "${ref.key}:s${it.season}:e${it.episode}" !in watched
        }
    }

    @Composable
    override fun resumeEpisode(ref: TitleRef): Pair<Int, Int>? {
        if (ref.type != MediaType.TV) return null
        val latest = resumeForTitle(ref).filter { it.season != null && it.episode != null }.maxByOrNull { it.updatedAt }
        return latest?.let { (it.season ?: return null) to (it.episode ?: return null) }
    }

    @Composable
    override fun WatchActions(
        ref: TitleRef, title: String, year: String?, seasons: Int?,
        season: Int?, episode: Int?, episodeTitle: String?, artwork: String?,
    ) {
        val history = LocalPlatform.current.store
        val syncSimkl = LocalPlatform.current.extensions === this
        val auraProfile = no.aura.box.LocalAuraRemoteProfile.current
        val scope = rememberCoroutineScope()
        var loading by remember(ref) { mutableStateOf(false) }
        var note by remember(ref) { mutableStateOf<String?>(null) }
        val series = ref.type == MediaType.TV
        val preferredServer by produceState<String?>(null, ref, title, year, season, episode, servers.accounts, auraCore.server) {
            value = null
            value = if (coreMediaSources(title, ref.key, season, episode).isNotEmpty()) "AuraCore"
                else servers.matches(ref, title, year).firstOrNull { servers.playableMatch(it, season, episode) }?.account?.kind?.title
        }
        val latestResume = resumeForTitle(ref).filter { it.season == season && it.episode == episode }
            .maxByOrNull { it.updatedAt }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val label = when {
                    loading -> no.aura.box.t("Finding the best source …")
                    latestResume != null -> no.aura.box.t("Continue watching")
                    preferredServer != null -> no.aura.box.t("Play from %s", preferredServer.orEmpty())
                    series && season != null && episode != null -> "${no.aura.box.t("Watch")} S${season}E${episode}"
                    else -> no.aura.box.t("Watch")
                }
                Pill(label, Icons.Outlined.PlayArrow, primary = true, logo = no.aura.box.mediaServerLogo(preferredServer)) {
                    if (!loading) scope.launch {
                        loading = true
                        note = null
                        note = startVideo(WatchRequest(ref, title, year, if (series) season else null,
                            if (series) episode else null, episodeTitle, artwork, history, position = latestResume?.position ?: 0L,
                            fraction = latestResume?.progress ?: 0f, syncSimkl = syncSimkl, auraProfile = auraProfile))
                        loading = false
                    }
                }
                Text(no.aura.box.t("Quality: %s", quality.label), color = Color.LightGray, fontSize = 13.sp)
            }
            // AuraPlay for video: send the title to a paired TV, which finds its own source (never on the TV itself).
            val tvs = amp.remoteTargets
            val playable = !series || (season != null && episode != null)
            if (tvs.isNotEmpty() && playable) {
                var choose by remember(ref) { mutableStateOf(false) }
                fun sendTo(tv: no.aura.cortex.AuraConnect.PairedDevice) = scope.launch {
                    note = no.aura.box.t("Sending to %s …", tv.name)
                    if (!amp.reach(tv.deviceId)) { note = no.aura.box.t("%s does not answer. Is it on and on the same network?", tv.name); return@launch }
                    val s = if (series) season else null
                    val e = if (series) episode else null
                    val startAt = latestResume?.position ?: 0L
                    val answer = kotlinx.coroutines.CompletableDeferred<no.aura.cortex.CommandResult>()
                    amp.videoControl.play(tv.deviceId, no.aura.cortex.AuraVideoRequest(ref.key, title, s, e, startAt)) { answer.complete(it) }
                    val result = answer.await()
                    note = when {
                        result.ok -> no.aura.box.t("Playing on %s.", tv.name)
                        result.error == no.aura.cortex.CallError.NOT_ALLOWED ->
                            no.aura.box.t("This device may not control %s. Allow it on the TV under AuraConnect.", tv.name)
                        result.error == no.aura.cortex.CallError.UNKNOWN_OPERATION -> no.aura.box.t("Update AuraBox on %s to play films there.", tv.name)
                        else -> no.aura.box.t("%s could not play it.", tv.name)
                    }
                }
                Box {
                    Pill(no.aura.box.t(if (latestResume != null) "Continue on TV" else "Play on TV"), Icons.Outlined.Tv) { if (tvs.size == 1) sendTo(tvs.first()) else choose = true }
                    DropdownMenu(choose, { choose = false }) {
                        tvs.forEach { tv -> DropdownMenuItem({ Text(tv.name) }, { choose = false; sendTo(tv) }) }
                    }
                }
            }
            note?.let { Text(it, color = Color.LightGray, fontSize = 13.sp) }
        }
    }

    private suspend fun startVideo(request: WatchRequest): String? {
        preparingVideo = request
        return try { resolveVideo(request) }
        finally { if (preparingVideo === request) preparingVideo = null }
    }

    private suspend fun resolveVideo(request: WatchRequest): String? {
        val detail = (no.aura.box.Catalog.details(request.ref) as? TmdbResult.Ok)?.value
        val fromCore = coreMediaSources(request.title, request.ref.key, request.season, request.episode).map { source ->
            VideoSource(source.label, source.provider, source.height.takeIf { it > 0 }?.let { "${it}p" }.orEmpty()) { source.url }
        }
        val fromServers = fromCore + servers.matches(request.ref, request.title, request.year).map { match ->
            VideoSource(match.account.kind.title, match.account.serverName, "") {
                servers.openMatch(listOf(match), request.season, request.episode)
            }
        }
        val loadUltra: (suspend () -> List<VideoSource>)? = if (playback.connected) ({
            preferenceOrder(playback.sources(request.ref, request.season, request.episode), quality.height).map { stream ->
                VideoSource(stream.label, "UltraMax", stream.quality.label) { stream.playUrl() }
            }
        }) else null
        val loadStore: (suspend () -> List<VideoSource>)? = if (hasAuraStoreSourceFor(request.ref.key)) ({
            auraStoreSources(request.ref.key, detail?.imdbId, request.season, request.episode).map { source ->
                VideoSource(source.label, source.provider, source.height.takeIf { it > 0 }?.let { "${it}p" }.orEmpty()) { source.url }
            }
        }) else null
        if (fromServers.isEmpty() && loadUltra == null && loadStore == null) {
            return if (servers.accounts.isNotEmpty()) t("No playable source was found.")
            else t("Connect a media server or add a source in AuraStore to watch.")
        }
        val next = if (request.season != null && request.episode != null) nextEpisode(request) else null
        val previous = request.history?.let(::localResume)?.firstOrNull { it.id == request.resumeId }
        var savedAt = Long.MIN_VALUE
        var completed = false
        var lastAuraPosition = 0L
        playVideo(VideoSession(request.title, fromServers, fallback = loadUltra, additionalFallback = loadStore,
            playbackEnded = { position, duration ->
                if (request.syncSimkl) simkl.playbackEnded(request.ref, request.season, request.episode, position, duration)
                if (position >= 5_000 && duration > 0 && auraCore.server != null) {
                    auraProgress.trySend(AuraProgress(request, position, duration,
                        if (position.toDouble() / duration >= .9) "COMPLETED" else "PAUSED"))
                }
            },
            startPositionMs = request.position.takeIf { it > 0 } ?: previous?.position ?: 0,
            startFraction = request.fraction,
            savePosition = request.history?.let { history ->
                { position, duration ->
                    if (position >= 5_000 && duration > 0 && !completed) {
                        val fraction = (position.toDouble() / duration).toFloat().coerceIn(0f, 1f)
                        val time = kotlin.time.Clock.System.now().toEpochMilliseconds()
                        if (savedAt == Long.MIN_VALUE || time - savedAt >= 5_000 || fraction >= .95f) {
                            savedAt = time
                            completed = fraction >= .95f
                            saveLocalResume(history, request, position, fraction, time)
                            if (auraAutoSync && auraCore.server != null && (lastAuraPosition == 0L ||
                                    kotlin.math.abs(position - lastAuraPosition) >= 15_000 || completed)) {
                                lastAuraPosition = position
                                auraProgress.trySend(AuraProgress(request, position, duration, if (completed) "COMPLETED" else "WATCHING"))
                            }
                        }
                    }
                }
            },
            playbackMedium = if (request.ref.type == MediaType.MOVIE) no.aura.box.PlaybackMedium.Movie else no.aura.box.PlaybackMedium.Series,
            subtitle = request.episodeTitle ?: if (request.season != null) "S${request.season} · E${request.episode}" else request.year,
            artwork = request.artwork ?: TmdbImages.url(TmdbImages.HERO, detail?.backdropPath ?: detail?.posterPath),
            audioLanguage = audioLanguage.ifBlank { null },
            subtitleLanguage = subtitleLanguage.ifBlank { null },
            certification = detail?.certification,
            certificationDescriptors = detail?.certificationDescriptors.orEmpty(),
            nextEpisode = next?.let { episode -> { playbackNotice = startVideo(episode) } }))
        return null
    }

    private suspend fun nextEpisode(request: WatchRequest): WatchRequest? {
        val season = request.season ?: return null
        val current = request.episode ?: return null
        val catalog = no.aura.box.Catalog
        val episodes = (catalog.episodes(request.ref, season) as? TmdbResult.Ok)?.value ?: return null
        episodes.filter { it.number > current }.minByOrNull { it.number }?.let {
            return request.copy(episode = it.number, episodeTitle = it.name, position = 0, fraction = 0f)
        }
        val details = (catalog.details(request.ref) as? TmdbResult.Ok)?.value
        if (season >= (details?.seasons ?: season)) return null
        val following = (catalog.episodes(request.ref, season + 1) as? TmdbResult.Ok)?.value
            ?.minByOrNull { it.number } ?: return null
        return request.copy(season = season + 1, episode = following.number, episodeTitle = following.name, position = 0, fraction = 0f)
    }

    private val WatchRequest.resumeId get() = "${ref.key}:${season ?: 0}:${episode ?: 0}"
    private var resumeRevision by mutableIntStateOf(0)
    private fun localResume(store: KeyValueStore): List<ResumeItem> = runCatching {
        val rows = JSONArray(store.get("video-resume").orEmpty())
        (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val ref = TitleRef.parse(row.optString("ref")) ?: return@mapNotNull null
            ResumeItem(row.optString("id"), row.optString("title"), row.optString("artwork").ifBlank { null },
                "AuraBox", row.optLong("time"), ref, row.optInt("season").takeIf { it > 0 },
                row.optInt("episode").takeIf { it > 0 }, row.optLong("position"), row.optDouble("progress").toFloat())
        }
    }.getOrDefault(emptyList())

    private fun saveLocalResume(store: KeyValueStore, request: WatchRequest, position: Long, fraction: Float, time: Long) {
        val entries = localResume(store).filterNot { it.id == request.resumeId }
        val current = ResumeItem(request.resumeId, request.title, request.artwork, "AuraBox", time, request.ref,
            request.season, request.episode, position, fraction)
        val rows = JSONArray()
        (if (fraction >= .95f) entries else listOf(current) + entries).take(50).forEach { item ->
            rows.put(JSONObject().put("id", item.id).put("ref", item.ref?.key).put("title", item.title)
                .put("artwork", item.artwork).put("time", item.updatedAt).put("season", item.season ?: 0)
                .put("episode", item.episode ?: 0).put("position", item.position).put("progress", item.progress.toDouble()))
        }
        store.put("video-resume", rows.toString())
        resumeRevision++
    }

    // ---- Fortsett å se (SIMKL) ---------------------------------------------------

    private fun peerResume(profile: String) = localSharedResume(profile).mapNotNull { entry ->
        val ref = TitleRef.parse(entry.refKey) ?: return@mapNotNull null
        ResumeItem("lan:${entry.refKey}:${entry.season}:${entry.episode}", entry.title, null, "AuraSync",
            entry.updatedAtMs, ref, entry.season, entry.episode, entry.positionMs, entry.fraction)
    }

    @Composable
    override fun ContinueRow(vertical: Boolean, portrait: Boolean, open: (TmdbTitle) -> Unit) {
        val store = LocalPlatform.current.store
        val scope = rememberCoroutineScope()
        val local = remember(store, resumeRevision, no.aura.box.LocalAuraProfileRevision.current) { localResume(store) }
        val ownerPlayback = LocalPlatform.current.extensions === this
        val auraProfile = no.aura.box.LocalAuraRemoteProfile.current
        val imported = if (ownerPlayback) simkl.progress else emptyList()
        val shared = peerResume(auraProfile)
        val watched = store.get("watched-episodes").orEmpty().split(',').toSet()
        val items = (local + shared + imported + if (auraAutoSync && auraCore.server != null) auraResume[auraProfile].orEmpty() else emptyList()).filterNot {
            it.season != null && it.episode != null && "${it.ref?.key}:s${it.season}:e${it.episode}" in watched
        }.sortedByDescending { it.updatedAt }
            .distinctBy { Triple(it.ref, it.season, it.episode) }.take(if (vertical) 15 else 50)
        val posterWidth = no.aura.box.ui.LocalMetrics.current.posterWidth
        if (items.isEmpty()) return
        val card: @Composable (ResumeItem) -> Unit = { item ->
            var artwork by remember(item.id, item.artwork) { mutableStateOf(item.artwork) }
            var target by remember(item.id) { mutableStateOf<TmdbTitle?>(null) }
            var runtime by remember(item.id) { mutableStateOf<Int?>(null) }
            LaunchedEffect(item.id, item.ref, item.season, item.episode) {
                val ref = item.ref ?: return@LaunchedEffect
                val detail = (no.aura.box.Catalog.details(ref) as? TmdbResult.Ok)?.value ?: return@LaunchedEffect
                target = TmdbTitle(detail.ref, detail.title, detail.overview, detail.posterPath, detail.backdropPath,
                    detail.date, detail.voteAverage, detail.voteCount, emptyList())
                runtime = detail.runtimeMinutes
                val season = item.season
                val still = if (!portrait && season != null && item.episode != null) {
                    (no.aura.box.Catalog.episodes(ref, season) as? TmdbResult.Ok)?.value
                        ?.firstOrNull { it.number == item.episode }?.stillPath
                } else null
                artwork = TmdbImages.url(TmdbImages.STILL, still)
                    ?: TmdbImages.url(TmdbImages.CARD_BACKDROP, (if (portrait) detail.posterPath else detail.backdropPath)) ?: item.artwork
            }
            val meta = if (item.season != null && item.episode != null) "S${item.season}.E${item.episode}"
                else runtime?.takeIf { it > 0 }?.let { if (it >= 60) "${it / 60}h ${it % 60}min" else "${it}min" }
            val (source, lit) = rememberHighlight()
            val shape = RoundedCornerShape(21.dp)
            Box((if (vertical) Modifier.fillMaxWidth() else Modifier.width(if (portrait) posterWidth else 220.dp)).aspectRatio(if (portrait) 2f / 3f else 16f / 9f).clip(RoundedCornerShape(21.dp)).background(SurfaceColor)
                .border(2.dp, if (lit) Brand else Color.Transparent, shape)
                .clickable(interactionSource = source, indication = null, enabled = target != null,
                    onClickLabel = t("Watch")) {
                    target?.let { title ->
                        if (item.position > 0 || item.progress > 0f || item.episode != null) scope.launch {
                            playbackNotice = startVideo(WatchRequest(title.ref, title.title, title.year,
                                item.season, item.episode, null, artwork, store, item.position, ownerPlayback, item.progress, auraProfile))
                        } else open(title)
                    }
                }) {
                AsyncImage(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = .5f), .42f to Color.Transparent, 1f to Color.Black.copy(alpha = .42f))))
                Text(item.title, Modifier.align(Alignment.TopStart).padding(horizontal = 11.dp, vertical = 9.dp),
                    color = Color(0xFFF9F8FF), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Box(Modifier.align(Alignment.BottomStart).padding(8.dp).size(28.dp)
                    .clip(CircleShape).background(Color.Black.copy(alpha = .35f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(15.dp), tint = Color(0xFFF9F8FF))
                }
                val percentage = item.progress.takeIf { it.isFinite() && it > 0f }
                    ?.let { "${kotlin.math.round(it.coerceIn(0f, 1f) * 100).toInt()}%" }
                if (meta != null || percentage != null) {
                    Row(Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(CircleShape).background(Color.Black.copy(alpha = .40f)),
                        verticalAlignment = Alignment.CenterVertically) {
                        meta?.let { Text(it, Modifier.background(Color.White.copy(alpha = .24f)).padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
                        percentage?.let { Text(it, Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            color = Color(0xFFF9F8FF), fontSize = 10.sp, maxLines = 1) }
                    }
                }
            }
        }
        if (vertical) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(Res.drawable.aura_resume), null, Modifier.size(19.dp), tint = Muted)
                    Text(t("Continue watching"), color = Muted, fontWeight = FontWeight.Medium)
                }
                items.forEach { item -> key(item.id) { card(item) } }
            }
        } else {
            Shelf(t("Continue watching")) {
                items(items, key = { it.id }) { item -> card(item) }
            }
        }
    }

    // ---- Innstillinger -----------------------------------------------------------

    @Composable
    override fun SettingsSections(ampEnabled: Boolean, section: no.aura.box.AuraIntegrationSection) {
        if (section == no.aura.box.AuraIntegrationSection.Core) {
            Card("AuraCore") {
                no.aura.corelink.AuraCoreSettings(auraCore, ::findAuraCore)
                env.tailnet?.Settings(auraCore.server != null) { joinTailnetViaCore(onlyIfNew = false) }
            }
            return
        }
        if (section == no.aura.box.AuraIntegrationSection.Connect) {
            Card("AuraConnect") { AuraConnectSettings() }
            Card("AuraMusic Engine · AuraMusic Companion") { AmcSettings() }
            if (ampEnabled) Card(t("Ambient mode")) { AmbientSettingsPanel(screensaverSettings) }
            return
        }
        if (section == no.aura.box.AuraIntegrationSection.Connections) {
            Card(t("Media servers (Plex, Jellyfin, Emby)")) { ServerSettings(this@JvmExtensions) }
            Card("SIMKL") { SimklSettings() }
            if (ampEnabled) {
                Card(t("Deezer ARL (Eclipse)")) { DeezerArlSettings() }
                Card(t("Spotify import")) { SpotifySettings() }
            }
            return
        }
        Card(no.aura.box.t("Playback")) {
            Text(no.aura.box.t("Watch starts the best source within this quality automatically. You can change source, audio and subtitles in the player."), color = Color.LightGray, fontSize = 13.sp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlaybackQuality.entries.forEach { q -> FilterButton(q.label, quality == q) { chooseQuality(q) } }
            }
            val languages = listOf("nb" to "Norsk", "en" to "English", "sv" to "Svenska", "da" to "Dansk")
            Text(t("Audio and language"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("" to t("Automatic")) + languages).forEach { (code, label) ->
                    FilterButton(label, audioLanguage == code) { audioLanguage = code; playbackPrefs.putString("audioLanguage", code) }
                }
            }
            Text(t("Subtitles"))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                (listOf("" to t("Off")) + languages).forEach { (code, label) ->
                    FilterButton(label, subtitleLanguage == code) { subtitleLanguage = code; playbackPrefs.putString("subtitleLanguage", code) }
                }
            }
        }

    }

    @Composable
    override fun MusicSettings() {
        Card(t("Ambient mode")) { AmbientSettingsPanel(screensaverSettings) }
        Card(t("AuraConnect (AuraAmp on your phone)")) { AuraConnectSettings() }
        Card(t("AuraMusic Companion (AMC)")) { AmcSettings() }
        Card(t("Deezer ARL (Eclipse)")) { DeezerArlSettings() }
        Card(t("Spotify import")) { SpotifySettings() }
    }

    @Composable
    private fun Card(title: String, content: @Composable ColumnScope.() -> Unit) {
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(bottom = 18.dp).clip(RoundedCornerShape(12.dp))
            .background(SurfaceColor).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            content()
        }
    }

    @Composable
    private fun UltraMaxSettings() {
        no.aura.box.UltraMaxPluginCard(playback.ultraMax, codeField = { code, change ->
            Field(t("UltraMax code (8 characters)"), code, { value ->
                change(value.uppercase().filter(no.aura.os.v2.ultramax.UltraCode::isValidChar).take(8))
            }, secret = true)
        }, connect = playback::connect, disconnect = playback::disconnect)
    }

    @Composable
    private fun SimklSettings() {
        val scope = rememberCoroutineScope()
        var pairing by remember { mutableStateOf(false) }
        var pin by remember { mutableStateOf<SimklPin?>(null) }
        var note by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(pairing) {
            if (!pairing) return@LaunchedEffect
            val code = simkl.client.begin()
            if (code == null) { note = t("Could not get a link code from SIMKL."); pairing = false; return@LaunchedEffect }
            pin = code
            var interval = code.intervalSeconds
            while (true) {
                delay(interval * 1000)
                when (val answer = simkl.client.check(code)) {
                    SimklPinStatus.Pending -> Unit
                    SimklPinStatus.SlowDown -> interval += 5
                    is SimklPinStatus.Failed -> { note = answer.reason; break }
                    is SimklPinStatus.Approved -> { note = if (simkl.connect(answer.token)) null else t("Could not save the SIMKL connection."); break }
                }
            }
            pin = null
            pairing = false
        }
        val uri = androidx.compose.ui.platform.LocalUriHandler.current
        if (!simkl.client.configured) Text("SIMKL er ikke konfigurert i dette bygget (SIMKL_CLIENT_ID).", color = Color.LightGray)
        else if (simkl.connected) {
            Text("Tilkoblet · Import til Min liste og Fortsett å se", color = Color.LightGray)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(if (simkl.syncing) t("Syncing …") else t("Sync now")) { if (!simkl.syncing) scope.launch { simkl.sync() } }
                Pill(t("Reconnect for watchlist updates")) {
                    scope.launch { simkl.disconnect(); note = t("Connect SIMKL again to enable watchlist updates."); pairing = true }
                }
                Pill(t("Disconnect")) { scope.launch { simkl.disconnect() } }
            }
        } else if (pairing) {
            val code = pin
            if (code == null) Text("Henter koblingskode …")
            else {
                Text(t("Open %s and enter the code:", code.verificationUrl))
                Text(code.userCode, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, color = Orange)
                Pill(t("Open SIMKL")) { runCatching { uri.openUri(code.verificationUrl) } }
            }
            Pill(t("Cancel")) { pairing = false; pin = null }
        } else Pill(t("Connect SIMKL"), primary = true) { note = null; pairing = true }
        (note ?: simkl.status)?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun AmcSettings() {
        val scope = rememberCoroutineScope()
        if (amc.connected) {
            Text(t("Connected to %s", amc.serverName ?: "AuraCore"), color = Color.LightGray)
            Pill(t("Refresh library")) { scope.launch { amc.refresh(); amc.refreshMusicState() } }
        } else {
            Text(t("Pair AuraCore through AuraConnect in Settings to use the AMC library."), color = Color.LightGray)
        }
        amc.message?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun AuraConnectSettings() {
        val scope = rememberCoroutineScope()
        var sendTo by remember { mutableStateOf<AuraConnect.PairedDevice?>(null) }
        DisposableEffect(amp) { onDispose { if (amp.pairing != null) amp.closePairing() } }
        LaunchedEffect(amp.pairing) { if (amp.pairing != null) { delay(120_000); amp.closePairing() } }
        LaunchedEffect(Unit) { while (true) { amp.refreshDevices(); amp.expireArlWindow(); delay(1500) } }
        Text("Motta spillelister, fjernstyring og Deezer ARL fra AuraAmp (AuraMusicEngine) på telefonen.", color = Color.LightGray, fontSize = 13.sp)
        amp.request?.let { phone ->
            Text(t("Allow %s to send playlists?", phone))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Allow")) { amp.decide(true) }
                Pill(t("Allow and receive Deezer ARL")) { amp.decide(true, receiveArl = true) }
                Pill(t("Decline")) { amp.decide(false) }
            }
        } ?: amp.pairing?.let { pairing ->
            val q = runCatching { URI(pairing.qrData).rawQuery }.getOrNull().orEmpty().split('&')
                .associate { it.substringBefore('=') to it.substringAfter('=', "") }
            Text(t("Open AuraConnect on your phone and choose %s. Enter:", env.deviceName))
            Text(pairing.code, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Orange)
            if (q["host"] != null && q["port"] != null) Text(t("Manual address  %s", "${q["host"]}:${q["port"]}"), color = Color.LightGray)
            amp.sas?.let { Text(t("Check code  %s", it)) }
            Pill(t("Cancel pairing")) { amp.closePairing() }
        } ?: Pill(t("Connect phone"), primary = true) { scope.launch { amp.start(showCode = true) } }
        amp.devices.forEach { phone ->
            Text(phone.name, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Receive Deezer ARL"), primary = amp.credentialDevice == phone.deviceId) { amp.allowArlFrom(phone) }
                if (amp.arlConfigured) Pill(t("Send Deezer ARL")) { sendTo = phone }
                Pill(t("Remove device")) { amp.forget(phone.deviceId) }
            }
        }
        amp.message?.let { Text(it, color = Color.LightGray) }
        sendTo?.let { phone ->
            AlertDialog(onDismissRequest = { sendTo = null }, title = { Text(t("Send the Deezer ARL to %s?", phone.name)) },
                text = { Text("Koden gir tilgang til Deezer-kontoen din.") },
                confirmButton = { Pill(t("Send")) { amp.sendArlTo(phone); sendTo = null } },
                dismissButton = { Pill(t("Cancel")) { sendTo = null } })
        }
    }

    @Composable
    private fun DeezerArlSettings() {
        var editing by remember { mutableStateOf(false) }
        var token by remember { mutableStateOf("") }
        var message by remember { mutableStateOf<String?>(null) }
        Text(if (amp.arlConfigured) t("ARL saved · Eclipse") else t("No Deezer ARL saved"), color = Color.LightGray)
        if (editing) {
            Field(t("Deezer ARL"), token, { token = it.take(256) }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill(t("Save")) { if (amp.saveArl(token)) { token = ""; editing = false; message = null } else message = t("Check that the ARL code is complete.") }
                Pill(t("Cancel")) { token = ""; editing = false; message = null }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(if (amp.arlConfigured) t("Change ARL") else t("Add ARL")) { editing = true }
            if (amp.arlConfigured) Pill(t("Remove ARL")) { amp.clearArl(); message = null }
        }
        message?.let { Text(it, color = Color.LightGray) }
    }

    @Composable
    private fun SpotifySettings() {
        val scope = rememberCoroutineScope()
        Text("Importer spillelister fra Spotify til AuraAmp (innlogging med PKCE, ingen hemmelig nøkkel).", color = Color.LightGray, fontSize = 13.sp)
        if (!spotify.configured) Text("Spotify er ikke konfigurert i dette bygget (SPOTIFY_CLIENT_ID).", color = Color.LightGray)
        else Pill(if (spotify.busy) t("Waiting for Spotify …") else if (spotify.connected) t("Reload playlists") else t("Sign in with Spotify"), primary = !spotify.connected) {
            if (!spotify.busy) scope.launch { spotify.login() }
        }
        spotify.playlists.forEach { list ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AsyncImage(list.image, null, Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(Night), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f)) { Text(list.name, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(t("%s tracks", list.tracks), color = Color.LightGray, fontSize = 12.sp) }
                Pill(if (amp.playlists.any { it.id == "spotify:${list.id}" }) t("Import again") else t("Import")) { scope.launch { spotify.import(list) } }
            }
        }
        spotify.message?.let { Text(it, color = Color.LightGray) }
    }
}

@Composable
internal fun Field(label: String, value: String, change: (String) -> Unit, secret: Boolean = false) =
    OutlinedTextField(value, change, Modifier.widthIn(max = 420.dp).fillMaxWidth(), label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)

