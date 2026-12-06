package no.aura.box

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Search
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.material3.Icon
import androidx.compose.ui.unit.sp
import no.aura.box.resources.Res
import no.aura.box.resources.profile_clouds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.border
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.graphics.Brush
import no.aura.box.resources.aurabox_film_mark
import org.jetbrains.compose.resources.painterResource
import kotlinx.coroutines.delay
import no.aura.os.v2.tmdb.MediaType
import no.aura.os.v2.tmdb.TmdbDetails
import no.aura.os.v2.tmdb.TmdbEpisode
import no.aura.os.v2.tmdb.TitleRef
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import kotlinx.datetime.TimeZone
import kotlinx.datetime.todayIn
import kotlin.time.Clock
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import no.aura.box.ui.*
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.compat.SecureRandom
import no.aura.box.jvm.newPortableParentalPin
import no.aura.box.jvm.validProfilePin
import no.aura.box.jvm.verifyPortableParentalPin
import kotlin.io.encoding.Base64
import kotlinx.coroutines.launch
import coil3.compose.AsyncImage
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import no.aura.os.v2.tmdb.TmdbResult
import no.aura.os.v2.tmdb.TmdbTitle

internal data class LocalProfile(val id: String, val name: String, val child: Boolean = false, val avatar: Int = 0)

internal class LocalProfiles(private val store: KeyValueStore) {
    private val pinAttempts = PinAttempts(store::get, store::put)
    var revision by mutableIntStateOf(0)
        private set
    fun reload() { revision++ }
    var localRevision by mutableIntStateOf(0)
        private set
    fun refreshLocal() { localRevision++ }

    private val owner = LocalProfile("main", store.get("profiles.ownerName") ?: t("Main profile"), avatar = store.get("profiles.ownerAvatar")?.toIntOrNull() ?: 0)
    var entries by mutableStateOf(load())
        private set

    var defaultId by mutableStateOf(store.get("profiles.default"))
        private set

    fun remoteId(id: String) = if (id == "main") "p_admin" else store.get("aurasync.profile.$id") ?: id

    fun backupRows() = entries.map {
        AuraBackupProfile(remoteId(it.id),
            it.name, it.child, it.avatar, age = options(it).age)
    }

    fun restore(backup: List<AuraBackupProfile>): Int {
        val restored = backup.map { source ->
            LocalProfile(if (source.id in setOf("main", "p_admin", "default") && !source.child) "main" else entries.firstOrNull { it.id == source.id }?.id ?: source.localId(),
                source.name, source.child, source.avatar)
        }.distinctBy { it.id }
        if (restored.isEmpty()) return 0
        backup.forEach { source ->
            val incoming = restored.firstOrNull { it.id == source.localId() }
            if (incoming != null && source.age == ProfileAge.TEEN && entries.none { it.id == incoming.id }) {
                store.put("profiles.age.${incoming.id}", ProfileAge.TEEN.name)
            }
            if (source.id !in setOf("main", "p_admin", "default") || source.child) {
                store.put("aurasync.profile.${source.localId()}", source.id)
            }
        }
        val replace = restored.associateBy { it.id }
        entries = (entries.map { replace[it.id] ?: it } + restored.filter { incoming -> entries.none { it.id == incoming.id } }).take(12)
        save()
        return restored.count { incoming -> entries.any { it.id == incoming.id } }
    }
    fun photo(id: String) = store.getSecret("profiles.photo.$id")
    fun setPhoto(id: String, value: String?) = store.putSecret("profiles.photo.$id", value)

    private fun archiveKeys(): List<String> {
        val day = Clock.System.todayIn(TimeZone.currentSystemDefault()).toEpochDays()
        return listOf("watchlist", "liked", "watched-episodes", "video-resume", "music-playlists", "music-favorites", "music-artists") + listOf(AuraAppearance.profileKey) + portableSportsKeys +
            PlaybackMedium.entries.flatMap { medium ->
                val total = "playback.seconds.${medium.name}"
                listOf(total) + (day - 6..day).map { "$total.day.$it" }
            }
    }

    fun archiveByRemoteId(id: String): String? = entries.firstOrNull { remoteId(it.id) == id }?.let(::archive)

    fun archive(profile: LocalProfile): String {
        val id = profile.id
        val scoped = storeFor(id)
        val data = JSONObject()
        archiveKeys().forEach { key -> scoped.get(key)?.let { data.put(key, it) } }
        return JSONObject().put("version", 1).put("profile_id", remoteId(id)).put("name", profile.name)
            .put("child", profile.child).put("age", options(profile).age.name).put("avatar", profile.avatar)
            .put("photo", photo(id)).put("data", data).toString()
    }

    fun applyArchive(profileId: String, archive: String): Boolean {
        if (archive.length > 1_500_000) return false
        val root = runCatching { JSONObject(archive) }.getOrNull() ?: return false
        if (root.optInt("version") != 1 || root.optString("profile_id") != profileId) return false
        val name = root.optString("name").take(28).ifBlank { return false }
        val child = root.optBoolean("child")
        if (child && !hasPin) return false
        val data = root.optJSONObject("data") ?: return false
        val remote = AuraBackupProfile(profileId, name, child, root.optInt("avatar").coerceIn(0, ProfileAvatarCount - 1))
        val existing = entries.firstOrNull { remoteId(it.id) == profileId }
        val id = existing?.id ?: remote.localId()
        if (existing == null && entries.size >= 12) return false
        if (id == "main" && child) return false
        val updated = LocalProfile(id, name, child, remote.avatar)
        entries = if (existing == null) entries + updated else entries.map { if (it.id == id) updated else it }
        if (id != "main") store.put("aurasync.profile.$id", profileId)
        explicitProfileAge(root.optString("age"), child)?.let { age ->
            if (store.get("profiles.age.$id") != age.name) store.put("profiles.age.$id", age.name)
        }
        save()
        val scoped = storeFor(id)
        archiveKeys().forEach { key ->
            (data.opt(key) as? String)?.takeIf { it.length <= 1_000_000 }?.let { scoped.put(key, it) }
        }
        localRevision++
        (root.opt("photo") as? String)?.takeIf { it.length <= 180_000 && imageBytes(it) != null }
            ?.let { setPhoto(id, it.takeIf(String::isNotEmpty)) }
        return true
    }
    fun updateImportedAge(profileId: String, age: ProfileAge): Boolean {
        val profile = entries.firstOrNull { remoteId(it.id) == profileId } ?: return false
        if (!hasPin || !profile.child || age == ProfileAge.ADULT) return false
        store.put("profiles.age.${profile.id}", age.name)
        return true
    }

    fun setDefault(id: String?) {
        defaultId = id?.takeIf { candidate -> entries.any { it.id == candidate } }
        store.put("profiles.default", defaultId)
    }

    private fun load(): List<LocalProfile> {
        val rows = runCatching { JSONArray(store.get("profiles.list") ?: "[]") }.getOrElse { JSONArray() }
        return listOf(owner) + (0 until rows.length()).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id")
            val name = row.optString("name").trim()
            if (!id.matches(Regex("[a-f0-9]{24}")) || name.isEmpty()) null
            else LocalProfile(id, name.take(28), row.optBoolean("child", true), row.optInt("avatar", 0))
        }.distinctBy { it.id }
    }

    private fun save() {
        val rows = JSONArray()
        entries.firstOrNull { it.id == "main" }?.let {
            store.put("profiles.ownerName", it.name)
            store.put("profiles.ownerAvatar", it.avatar.toString())
        }
        entries.drop(1).forEach {
            rows.put(JSONObject().put("id", it.id).put("name", it.name).put("child", it.child).put("avatar", it.avatar))
        }
        store.put("profiles.list", rows.toString())
    }

    val hasPin get() = parentalPinVerifier() != null

    fun parentalPinVerifier(): String? = store.getSecret("profiles.parentPin")

    fun importParentalPin(verifier: String): Boolean {
        if (hasPin || !isPortableParentalPin(verifier)) return false
        store.putSecret("profiles.parentPin", verifier)
        return parentalPinVerifier() == verifier
    }

    fun verifyPin(pin: String): Boolean = verifyPinVerifier("profiles.parentPin", pin)

    fun hasPersonalPin(id: String): Boolean = store.getSecret("profiles.pin.$id") != null

    fun verifyPersonalPin(id: String, pin: String): Boolean = verifyPinVerifier("profiles.pin.$id", pin)

    fun savePersonalPin(id: String, current: String, next: String?): Boolean {
        if (id == "main" || entries.none { it.id == id && !it.child } ||
            hasPersonalPin(id) && !verifyPersonalPin(id, current)) return false
        val verifier = next?.let {
            if (!validProfilePin(it)) return false
            runCatching { newPortableParentalPin(it) }.getOrElse { return false }
        }
        store.putSecret("profiles.pin.$id", verifier)
        return store.getSecret("profiles.pin.$id") == verifier
    }

    private fun verifyPinVerifier(key: String, pin: String): Boolean = runCatching {
        val verifier = store.getSecret(key) ?: return false
        pinAttempts.verify(key) {
            if (!verifyPortableParentalPin(verifier, pin)) return@verify false
            if (!verifier.startsWith("pbkdf2:")) {
                runCatching { store.putSecret(key, newPortableParentalPin(pin)) }
            }
            true
        }
    }.getOrDefault(false)

    fun setPin(pin: String, replace: Boolean = false): Boolean = runCatching {
        if (!validProfilePin(pin) || (hasPin && !replace)) return false
        val verifier = newPortableParentalPin(pin)
        store.putSecret("profiles.parentPin", verifier)
        parentalPinVerifier() == verifier
    }.getOrDefault(false)

    private fun randomId() = ByteArray(12).also { SecureRandom().nextBytes(it) }.toHexString()

    fun saveProfile(id: String?, name: String, child: Boolean, avatar: Int): Boolean {
        val cleaned = name.trim().take(28)
        if (cleaned.isEmpty() || (id == null && entries.size >= 12) ||
            entries.any { it.id != id && it.name.equals(cleaned, true) } || child && (!hasPin || id == "main")) return false
        val updated = LocalProfile(id ?: randomId(), cleaned, child, avatar)
        entries = if (id == null) entries + updated else entries.map { if (it.id == id) updated else it }
        save()
        return true
    }

    fun options(profile: LocalProfile): ProfileOptions = decodeProfileOptions(
        store.get("profiles.age.${profile.id}"), store.get("profiles.identity.${profile.id}"),
        store.get("profiles.anime.${profile.id}")?.toBoolean(), store.get("profiles.settings.${profile.id}") == "true",
        profile.child, store.get("profiles.youthLimit.${profile.id}")?.toIntOrNull())

    fun saveOptions(id: String, options: ProfileOptions) {
        store.put("profiles.age.$id", options.age.name)
        store.put("profiles.identity.$id", options.identity.name)
        store.put("profiles.anime.$id", options.allowAnime.toString())
        store.put("profiles.youthLimit.$id", options.youthLimit.toString())
        if (id != "main") store.put("profiles.settings.$id", (options.allowSettings && !options.restricted).toString())
        localRevision++
    }

    fun appearance(id: String): AuraAppearance {
        localRevision // The profile store itself is not observable.
        return AuraAppearance.fromStored(storeFor(id).get(AuraAppearance.profileKey)) ?: AuraAppearance.Classic
    }

    fun setAppearance(id: String, appearance: AuraAppearance) {
        storeFor(id).put(AuraAppearance.profileKey, appearance.name)
        localRevision++
    }

    fun setActive(id: String) = store.put("profiles.active", id)

    fun lastProfile(): LocalProfile? = store.get("profiles.active")?.let { id -> entries.firstOrNull { it.id == id } }

    fun removeByRemoteId(id: String) {
        entries.firstOrNull { remoteId(it.id) == id }?.let { remove(it.id) }
    }

    fun remove(id: String) {
        if (id == "main" || entries.none { it.id == id }) return
        val scoped = storeFor(id)
        archiveKeys().forEach { scoped.put(it, null) }
        setPhoto(id, null)
        store.putSecret("profiles.pin.$id", null)
        store.put("aurasync.profile.$id", null)
        if (store.get("profiles.active") == id) store.put("profiles.active", null)
        entries = entries.filterNot { it.id == id }
        listOf("age", "identity", "anime", "settings", "youthLimit").forEach { store.put("profiles.$it.$id", null) }
        if (defaultId == id) setDefault(null)
        save()
    }

    fun storeFor(id: String): KeyValueStore = if (id == "main") store else object : KeyValueStore {
        override fun get(key: String) = store.get("profile.$id.$key")
        override fun put(key: String, value: String?) = store.put("profile.$id.$key", value)
        override fun getSecret(key: String): String? = null
        override fun putSecret(key: String, value: String?) = Unit
    }

    fun record(id: String, medium: PlaybackMedium, seconds: Long) {
        if (seconds <= 0 || entries.none { it.id == id }) return
        val scoped = storeFor(id)
        val key = "playback.seconds.${medium.name}"
        val current = total(id, medium)
        scoped.put(key, (current + seconds.coerceAtMost(Long.MAX_VALUE - current)).toString())
        val day = Clock.System.todayIn(TimeZone.currentSystemDefault()).toEpochDays()
        val dayKey = "$key.day.$day"
        val today = scoped.get(dayKey)?.toLongOrNull()?.coerceAtLeast(0) ?: 0
        scoped.put(dayKey, (today + seconds.coerceAtMost(Long.MAX_VALUE - today)).toString())
        scoped.put("$key.day.${day - 7}", null)
    }

    fun total(id: String, medium: PlaybackMedium): Long =
        storeFor(id).get("playback.seconds.${medium.name}")?.toLongOrNull()?.coerceAtLeast(0) ?: 0
    fun weekly(id: String, medium: PlaybackMedium): Long {
        val day = Clock.System.todayIn(TimeZone.currentSystemDefault()).toEpochDays()
        val scoped = storeFor(id)
        return (day - 6..day).sumOf { scoped.get("playback.seconds.${medium.name}.day.$it")?.toLongOrNull() ?: 0L }
    }

    fun liked(id: String) = Library(storeFor(id)).liked.size

}

internal val LocalAuraProfileRevision = staticCompositionLocalOf { 0 }
internal val LocalAuraRemoteProfile = staticCompositionLocalOf { "p_admin" }
internal val LocalOpenUsers = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalOpenProfileManager = staticCompositionLocalOf<(() -> Unit)?> { null }
internal val LocalAuraProfileSettings = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

@Composable
internal fun SharedProfileGate(
    platform: AuraPlatform,
    onAppearanceChanged: (AuraAppearance) -> Unit,
    content: @Composable (AuraPlatform, LocalProfile, () -> Unit) -> Unit,
) {
    remember(platform) {
        I18n.language = platform.store.get("language")?.let { code -> Language.entries.firstOrNull { it.code == code } }
            ?: Language.EN
    }
    val profiles = remember(platform) { LocalProfiles(platform.store) }
    var active by remember(platform) { mutableStateOf(profiles.lastProfile()) }
    var picker by remember(platform) { mutableStateOf(true) }
    var splash by remember(platform) { mutableStateOf(true) }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(platform) {
        delay(260)
        progress.animateTo(1f, tween(480))
        delay(300)
        splash = false
        val default = profiles.entries.firstOrNull { it.id == profiles.defaultId }
        if (default != null && !requiresParentalProfilePin(profiles.hasPin, active?.child == true, default.child, default.id == "main") &&
            (default.child || !profiles.hasPersonalPin(default.id))) {
            profiles.setActive(default.id)
            active = default
            picker = false
        }
    }
    var pinAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var personalUnlock by remember { mutableStateOf<Pair<LocalProfile, () -> Unit>?>(null) }
    var manage by remember { mutableStateOf(false) }
    var personal by remember { mutableStateOf(false) }
    var creatingPin by remember { mutableStateOf(false) }
    var newPinAction by remember { mutableStateOf<(() -> Unit)?>(null) }

    fun requirePin(action: () -> Unit) {
        if (profiles.hasPin) pinAction = action
        else { creatingPin = true; newPinAction = action }
    }

    val profile = active?.let { selected -> profiles.entries.firstOrNull { it.id == selected.id } }
    SideEffect {
        val policy = profile?.let(profiles::options)
        platform.extensions?.selectAuraStoreProfile(profile?.let { profiles.remoteId(it.id) } ?: "p_admin",
            policy?.restricted != false, policy)
        profile?.let { platform.extensions?.selectPlaybackProfile(it.id) }
    }
    LaunchedEffect(profile?.id) {
        val id = profile?.id ?: return@LaunchedEffect
        I18n.language = Language.fromCode(profiles.storeFor(id).get("language") ?: platform.store.get("language").orEmpty())
    }
    platform.extensions?.Startup()
    val appearance = profile?.let { profiles.appearance(it.id) } ?: AuraAppearance.Classic
    LaunchedEffect(appearance) { onAppearanceChanged(appearance) }
    if (splash) {
        BrandSplash("AuraBox", progress.value, appearance.splashBackdrop)
        return
    }
    AuraAppearanceTheme(appearance) {
        val ext = platform.extensions
        ext?.BindLocalProfiles(profile?.id == "main" && !picker, profiles::backupRows, profiles::archiveByRemoteId,
            profiles::applyArchive, profiles::refreshLocal,
            parentalPin = ParentalPinAccess(profiles::parentalPinVerifier, { profiles.setPin(it) }, profiles::importParentalPin),
            updateAge = profiles::updateImportedAge)
        val backupServer = ext?.auraSyncServer
        val autoSync = ext?.auraAutoSync == true
        val catalogBackup = profiles.backupRows()
        LaunchedEffect(backupServer, catalogBackup, profile?.id, autoSync) {
            if (!autoSync || backupServer == null || profile?.id != "main" || picker || ext == null) return@LaunchedEffect
            val signature = catalogBackup.toString()
            val key = "aurasync.$backupServer.registeredProfiles"
            while (platform.store.get(key) != signature) {
                val known = ext.fetchAuraProfileBackup() as? AuraProfileBackupResult.Loaded
                if (known != null) {
                    val existing = known.profiles.mapTo(mutableSetOf()) { it.id }
                    if (catalogBackup.any { it.id !in existing }) {
                        existing += ext.managedAuraProfiles()?.aliases.orEmpty().keys
                    }
                    val incoming = catalogBackup.filter { it.id !in existing }
                    if (incoming.isEmpty() || ext.saveAuraProfileBackup(incoming) is AuraProfileBackupResult.Loaded) {
                        platform.store.put(key, signature)
                        break
                    }
                }
                delay(120_000)
            }
        }
        val backupDone: (String) -> Boolean = { platform.store.get("aurasync.$it.profileSetup") == "true" }
        val finishBackup: (String) -> Unit = { platform.store.put("aurasync.$it.profileSetup", "true") }
        if (backupServer != null && (!profiles.hasPin || !picker) && (profile == null || profile.id == "main")) {
            AuraProfileRestore(backupServer, backupDone, finishBackup,
                fetch = { ext.fetchAuraProfileBackup() }, restore = profiles::restore, showSettingsButton = false)
        }
        if (picker || profile == null) {
            ProfilePicker(profiles.entries.sortedBy { it.id != profiles.defaultId }, photo = profiles::photo, options = profiles::options, canCancel = profile != null,
                select = { next ->
                    val switch = {
                        if (next.id != profile?.id) {
                            platform.extensions?.closeProfilePlayback()
                            platform.extensions?.selectPlaybackProfile(next.id)
                        }
                        profiles.setActive(next.id); active = next; picker = false
                    }
                    val unlockProfile = {
                        if (next.id != "main" && !next.child && profiles.hasPersonalPin(next.id)) personalUnlock = next to switch
                        else switch()
                    }
                    if (requiresParentalProfilePin(profiles.hasPin, profile?.child == true, next.child, next.id == "main")) requirePin(unlockProfile)
                    else unlockProfile()
                },
                openManagement = {
                    if (profiles.hasPin) requirePin { personal = false; manage = true }
                    else if (profile == null || profile.id == "main") { personal = false; manage = true }
                },
                cancel = { picker = false },
            )
        } else {
            key(profile.id, profiles.revision) {
                val options = profiles.options(profile)
                val portrait = ProfilePortrait(profile.avatar, profiles.photo(profile.id))
                val owner = profile.id == "main"
                val personalProfile: () -> Unit = { personal = true; manage = true }
                val choose = { picker = true }
                val record = remember(profiles, profile.id) {
                    { medium: PlaybackMedium, seconds: Long -> profiles.record(profile.id, medium, seconds) }
                }
                if (profile.child) {
                    val childPlatform = remember(platform, profile.id) {
                        object : AuraPlatform by platform {
                            override val store = profiles.storeFor(profile.id)
                            override val apps: AppCatalog? = null
                            override val homeApps = platform.homeApps?.approvedHomeApps(platform.store)
                            override val extensions = platform.extensions?.let { ProfileVideoExtensions(it) }
                        }
                    }
                    CompositionLocalProvider(LocalPlatform provides childPlatform, LocalPlaybackAccounting provides record,
                        LocalAuraRemoteProfile provides profiles.remoteId(profile.id), LocalProfileSettingsAccess provides false,
                        LocalOpenProfileManager provides personalProfile, LocalProfilePortrait provides portrait) {
                        val childLibrary = remember(childPlatform, profiles.localRevision) { Library(childPlatform.store) }
                        ChildProfileHome(profile.name, options, childLibrary, childPlatform.extensions, choose)
                    }
                } else {
                    val scoped = remember(platform, profile.id) {
                        if (profile.id == "main") platform else object : AuraPlatform by platform {
                            override val store = profiles.storeFor(profile.id)
                            override val extensions: AuraExtensions? = platform.extensions?.let { ProfileVideoExtensions(it, allowPlaybackSettings = true) }
                            override val apps: AppCatalog? = null
                            override val homeApps = platform.homeApps
                        }
                    }
                    CompositionLocalProvider(LocalPlatform provides scoped, LocalPlaybackAccounting provides record) {
                        val profileSettings: (@Composable () -> Unit)? = if (profile.id == "main" && ext != null) {
                            {
                                AuraSyncSettings(ext, profiles.backupRows(), profiles::archiveByRemoteId,
                                    restore = profiles::applyArchive,
                                    removeLocal = profiles::removeByRemoteId,
                                    onRestored = profiles::reload,
                                    syncNow = { syncAuraVideoNow(scoped.store, ext, profiles.remoteId(profile.id)) },
                                    settings = {
                                        AuraPortableSettings(I18n.language, false,
                                            false, platform.store.get("module.anime") != "false",
                                            platform.store.get("module.auraHome") != "false",
                                            platform.store.get("module.auraLibrary") != "false").encode()
                                    },
                                    applySettings = { data ->
                                        val settings = AuraPortableSettings.decode(data)
                                        if (settings == null) false else {
                                            platform.store.put("language", settings.language.code)
                                            platform.store.put("module.anime", settings.anime.toString())
                                            platform.store.put("module.auraHome", settings.auraHome.toString())
                                            settings.auraLibrary?.let { platform.store.put("module.auraLibrary", it.toString()) }
                                            I18n.language = settings.language
                                            profiles.reload()
                                            true
                                        }
                                    })
                            }
                        } else null
                        val openProfile: () -> Unit = { if (profiles.hasPin) requirePin { personal = false; manage = true } else { personal = false; manage = true } }
                        CompositionLocalProvider(LocalAuraProfileSettings provides profileSettings,
                            LocalOpenProfileManager provides personalProfile, LocalOpenUsers provides openProfile.takeIf { profile.id == "main" }, LocalProfileSettingsAccess provides owner, LocalAuraProfileRevision provides profiles.localRevision,
                            LocalAuraRemoteProfile provides profiles.remoteId(profile.id), LocalProfilePortrait provides portrait) {
                            content(scoped, profile, choose)
                        }
                    }
                }
            }
        }

        pinAction?.let { action ->
            ParentPinDialog(setup = false, dismiss = { pinAction = null }) {
                if (!profiles.verifyPin(it)) false else { pinAction = null; action(); true }
            }
        }
        personalUnlock?.let { (target, action) ->
            ParentPinDialog(setup = false, dismiss = { personalUnlock = null }, personal = true) {
                if (!profiles.verifyPersonalPin(target.id, it)) false else { personalUnlock = null; action(); true }
            }
        }
        if (creatingPin) {
            ParentPinDialog(setup = true, dismiss = { creatingPin = false; newPinAction = null }) {
                if (!profiles.setPin(it, replace = manage && !personal)) false else {
                    creatingPin = false
                    val next = newPinAction
                    newPinAction = null
                    next?.invoke()
                    true
                }
            }
        }
        if (ext != null && profile?.id == "main" && !picker) {
            ProfileBackupReceiver(ext) { id, archive ->
                if (profiles.applyArchive(id, archive)) { picker = true; true } else false
            }
        }
        if (manage && !creatingPin) {
            ProfileManager(profiles, personal = personal, dismiss = { manage = false },
                changePin = { creatingPin = true; newPinAction = null },
                remove = { id ->
                    val removeProfile = {
                        if (id != "main") {
                            if (active?.id == id) {
                                platform.extensions?.closeProfilePlayback()
                                active = null
                                picker = true
                                manage = false
                            }
                            profiles.remove(id)
                        }
                    }
                    if (profile?.child == true && profiles.hasPin) requirePin(removeProfile) else removeProfile()
                },
                activeId = profile?.id, playlists = 0, platform = platform,
            )
        }
    }
}

/** Device-wide video connections can play for local profiles, while the owner's personal integrations stay private. */
private class ProfileVideoExtensions(private val base: AuraExtensions, private val allowPlaybackSettings: Boolean = false) : AuraExtensions by base {
    override val syncSimklPlayback = false
    override val importedWatchlist = emptySet<String>()
    override val seriesInProgress = emptySet<String>()
    override fun watchlistAdded(ref: TitleRef) = Unit
    @Composable override fun SettingsSections(section: AuraIntegrationSection) { if (allowPlaybackSettings && section == AuraIntegrationSection.Playback) base.SettingsSections(section) }
    @Composable override fun ConnectPrompts() = Unit
    @Composable override fun ServersPage(open: (TmdbTitle) -> Unit, openSettings: () -> Unit) = Unit
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfilePicker(
    profiles: List<LocalProfile>, photo: (String) -> String?, options: (LocalProfile) -> ProfileOptions, canCancel: Boolean, select: (LocalProfile) -> Unit,
    openManagement: () -> Unit, cancel: () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(Color(0xFF0E1518)).padding(24.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 930.dp).verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(22.dp)) {
            Icon(painterResource(Res.drawable.aurabox_film_mark), null, Modifier.size(38.dp), tint = Color.Unspecified)
            Text(t("Who is watching?"), color = Color.White, style = MaterialTheme.typography.headlineMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (profile in profiles) {
                    Column(Modifier.width(128.dp).clip(RoundedCornerShape(20.dp)).clickable { select(profile) }.padding(6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ProfilePhoto(profile.avatar, photo(profile.id), Modifier.size(104.dp))
                        Text(profile.name, color = Color.White, maxLines = 1)
                        if (profile.child) Text(t(options(profile).age.label), color = Color.White, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            Pill(t("Manage profiles"), onClick = openManagement)
            if (canCancel) TextButton(t("Cancel"), cancel)
        }
    }
}

@Composable
private fun ChildProfileHome(name: String, policy: ProfileOptions, library: Library, player: AuraExtensions?, change: () -> Unit) {
    val platform = LocalPlatform.current
    val amp = platform.auraAmp.takeIf { policy.allowsMusic }
    val ampAvailability = rememberAuraAmp(amp)
    val availableSections = buildList {
        addAll(listOf(Destination.Home, Destination.Popular, Destination.ComingSoon, Destination.List, Destination.Likes))
        if (policy.allowAnime) add(Destination.Anime)
        if (ampAvailability.installed) add(Destination.Music)
    }
    val menuOrder = remember(platform.store) { MenuOrder(platform.store) }
    val layout = remember(platform.store) { HomeLayout(platform.store) }
    val favorites = remember(platform.store) { HomeFavorites(platform.store) }
    val homeRows = sharedHomeRows(platform, music = false, restricted = true)
    val apps = platform.homeApps
    var editApps by remember { mutableStateOf(false) }
    if (editApps && apps != null) HomeAppPicker(apps, favorites.ids, "Favorite apps", favorites::save) { editApps = false }
    val sections = availableSections.filter { menuOrder.isVisible(it.name) }
    val homeLabel = t(policy.age.label)
    val menuItems = menuEntries(availableSections.sortedBy { if (it == Destination.Home) 0 else if (it == Destination.Likes) 1 else 2 },
        player?.pluginPages.orEmpty(), homeLabel)
    val orderedMenu = menuOrder.arrange(menuItems.filter { menuOrder.isVisible(it.id) })
    val searchFocus = remember { FocusRequester() }
    var personalSettings by remember { mutableStateOf(false) }
    var editMenu by remember { mutableStateOf(false) }
    if (editMenu) MenuEditor(menuOrder, menuItems,
        menuEntries(listOf(Destination.Popular, Destination.ComingSoon), emptyList())) { editMenu = false }
    if (personalSettings) AlertDialog(
        onDismissRequest = { personalSettings = false },
        title = { Text(t("Settings")) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill(t("Menu editor")) { personalSettings = false; editMenu = true }
            HomeSettingsButtons(layout, homeRows, apps, favorites)
        } },
        confirmButton = { TextButton(t("Close")) { personalSettings = false } },
    )
    val pluginPages = player?.pluginPages.orEmpty()
    var pluginKey by remember { mutableStateOf<String?>(null) }
    var showPlugins by remember { mutableStateOf(false) }
    val plugin = pluginPages.firstOrNull { it.key == pluginKey }
    LaunchedEffect(pluginPages) { if (plugin == null) pluginKey = null }
    var tab by remember { mutableStateOf(Destination.Home) }
    var query by remember { mutableStateOf("") }
    var rows by remember(tab, policy, query) { mutableStateOf<List<TmdbTitle>?>(null) }
    var selected by remember { mutableStateOf<TmdbTitle?>(null) }
    PlatformBackHandler(plugin != null || showPlugins) {
        when {
            selected != null -> selected = null
            plugin != null -> pluginKey = null
            else -> showPlugins = false
        }
    }
    fun allowed(title: TmdbTitle?, detail: TmdbDetails?): Boolean {
        if (detail == null) return false
        val rating = detail.norwegianCertification?.takeIf(String::isNotBlank) ?: detail.certification
        return policy.canWatch(rating, detail.originalLanguage == "ja",
            title?.genreIds.isNullOrEmpty() || title?.genreIds?.contains(16) == true)
    }
    LaunchedEffect(tab, query, policy, I18n.language, library.saved, library.liked) {
        if (tab == Destination.Music) return@LaunchedEffect
        if (query.isNotBlank()) delay(280)
        val candidates = when {
            query.isNotBlank() -> Catalog.search(query).let { titles(it.movies) + titles(it.series) }
            tab == Destination.ComingSoon -> Catalog.upcoming().let { titles(it.movies) + titles(it.series) }
            tab == Destination.List || tab == Destination.Likes -> {
                val keys = if (tab == Destination.List) library.saved else library.liked
                coroutineScope { keys.mapNotNull(TitleRef::parse).map { ref -> async {
                    (Catalog.details(ref) as? TmdbResult.Ok)?.value?.asTitle()
                } }.mapNotNull { it.await() } }
            }
            else -> coroutineScope {
                val genre = when {
                    tab == Destination.Anime -> AnimeGenre
                    policy.age == ProfileAge.CHILD -> 10751
                    else -> null
                }
                val latest = tab == Destination.Popular
                suspend fun candidates(type: MediaType) = if (genre == 10751) Catalog.familyCandidates(type, latest)
                    else titles(Catalog.browse(type, genre, latest))
                val movies = async { candidates(MediaType.MOVIE) }
                val shows = async { candidates(MediaType.TV) }
                movies.await() + shows.await()
            }
        }
        rows = coroutineScope {
            val permits = Semaphore(4)
            candidates.distinctBy { it.ref }.map { title -> async {
                val detail = permits.withPermit { (Catalog.details(title.ref) as? TmdbResult.Ok)?.value }
                title.takeIf { allowed(title, detail) }
            } }.mapNotNull { it.await() }
        }
    }
    fun navigate(destination: Destination) {
        if (destination !in sections) return
        if (destination == Destination.Music) {
            amp?.open()
            return
        }
        tab = destination
        query = ""
        selected = null
        pluginKey = null
        showPlugins = false
    }
    LaunchedEffect(sections, tab) { if (tab !in sections) navigate(Destination.Home) }
    fun openPlugin(page: AuraPluginPage) {
        navigate(Destination.Home)
        pluginKey = page.key
    }
    fun openMenuItem(menuEntry: MenuEntry) {
        sections.firstOrNull { it.name == menuEntry.id }?.let(::navigate)
            ?: pluginPages.firstOrNull { "plugin:${it.key}" == menuEntry.id }?.let(::openPlugin)
    }
    BoxWithConstraints(Modifier.fillMaxSize().auraBackdrop(LocalAuraAppearance.current)) {
        val metrics = metricsFor(maxWidth, maxHeight)
        CompositionLocalProvider(LocalMetrics provides metrics, LocalHeroLibrary provides library) {
            val content: @Composable () -> Unit = {
                Column(Modifier.fillMaxSize().padding(horizontal = metrics.gutter)) {
                    TopBar(tab, ::navigate, query, { query = it; selected = null },
                        t("Search movies or series"),
                        metrics.compact, platform, emptySet(), name, change, onAlert = {}, restrictedLabel = homeLabel,
                        searchFocus = searchFocus, onPersonalSettings = if (!metrics.compact) ({ personalSettings = true }) else null)
                    Box(Modifier.weight(1f)) {
                        val title = selected
                        if (title != null) {
                            TitleDetails(title, library, onRelated = {}, onClose = { selected = null },
                                allowDetails = { allowed(title, it) }, allowPlayback = tab != Destination.ComingSoon)
                        } else if (query.isBlank() && plugin != null) {
                            key(plugin.key) { player?.PluginPage(plugin, onOpenTitle = { selected = it }, policy = policy) }
                        } else if (query.isBlank() && showPlugins) {
                            PageColumn {
                                orderedMenu.forEach { entry ->
                                    item(entry.id) { Pill(entry.label, entry.icon) { openMenuItem(entry) } }
                                }
                            }
                        } else key(tab, query.isNotBlank()) {
                            PageColumn {
                                val items = rows
                                val onHome = tab == Destination.Home && query.isBlank()
                                if (items.isNullOrEmpty() && onHome && apps != null && layout.isShown(HomeRow.Apps)) {
                                    item(HomeRow.Apps.name) { HomeAppsRow(apps, favorites) { editApps = true } }
                                }
                                when {
                                    items == null -> item { StatusText(t("Loading …")) }
                                    items.isEmpty() -> item { StatusText(t("No titles are available for this age group.")) }
                                    else -> {
                                        val heroes = items.filter { it.backdropPath != null }.take(4)
                                        if (query.isBlank() && tab in setOf(Destination.Home, Destination.Popular, Destination.ComingSoon, Destination.Anime) && heroes.isNotEmpty()) {
                                            item("hero") {
                                                HomeHeroCarousel(heroes, emptyMap(), library.liked, { library.toggleLiked(it.ref.key) },
                                                    { selected = it }, showReleaseDate = tab == Destination.ComingSoon, allowTrailer = false)
                                            }
                                        }
                                        val (movies, shows) = items.partition { it.ref.type == MediaType.MOVIE }
                                        if (onHome) {
                                            for (row in layout.arranged(homeRows).filter { layout.isShown(it) }) {
                                                val titles = when (row) {
                                                    HomeRow.Movies -> movies
                                                    HomeRow.Series -> shows
                                                    HomeRow.Family -> items.filter { 10751 in it.genreIds || 10762 in it.genreIds }
                                                    HomeRow.Animation -> items.filter { 16 in it.genreIds }
                                                    else -> emptyList()
                                                }
                                                if (row == HomeRow.Apps && apps != null) item(row.name) {
                                                    HomeAppsRow(apps, favorites) { editApps = true }
                                                }
                                                if (titles.isNotEmpty()) item(row.name) { HomePosters(titles, { selected = it }, t(row.label)) }
                                            }
                                        } else {
                                            if (movies.isNotEmpty()) item("movies") { HomePosters(movies, { selected = it }, t("Movies")) }
                                            if (shows.isNotEmpty()) item("shows") { HomePosters(shows, { selected = it }, t("TV Shows")) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (metrics.compact) {
                Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    Box(Modifier.weight(1f)) { content() }
                    FloatingMenu(Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp)) {
                        orderedMenu.take(2).forEach { item ->
                            FloatingMenuButton(item.icon, item.label, selected == null && query.isBlank() && !showPlugins &&
                                (plugin?.let { "plugin:${it.key}" } ?: tab.name) == item.id) { openMenuItem(item) }
                        }
                        FloatingMenuButton(Icons.Rounded.Search, t("Search"), query.isNotBlank()) { searchFocus.requestFocus() }
                        FloatingMenuButton(Destination.More.icon, t("More"), showPlugins) {
                            navigate(Destination.Home)
                            showPlugins = true
                        }
                        FloatingMenuButton(Destination.Settings.icon, t("Settings"), personalSettings) { personalSettings = true }
                    }
                }
            } else {
                Row(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
                    SideMenu(sections, tab.takeIf { selected == null && query.isBlank() && plugin == null }, ::navigate, homeLabel,
                        pluginPages = pluginPages, activePlugin = plugin?.key, onPlugin = ::openPlugin, menuOrder = menuOrder) {}
                    Box(Modifier.weight(1f)) { content() }
                }
            }
            val overlay = if (player?.videoExpanded == true || metrics.compact) Modifier else Modifier.padding(start = SideMenuWidth)
            Box(Modifier.fillMaxSize().then(overlay)) { player?.Overlay() }
        }
    }
}

@Composable
private fun ProfileSurface(content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().auraBackdrop(LocalAuraAppearance.current).windowInsetsPadding(WindowInsets.safeDrawing).padding(20.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 420.dp).fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            content = content)
    }
}

@Composable
internal fun ParentPinDialog(setup: Boolean, dismiss: () -> Unit, personal: Boolean = false, submit: (String) -> Boolean) {
    var pin by remember { mutableStateOf("") }
    var repeatPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(t(if (personal) "Profile PIN" else if (setup) "Set parental PIN" else "Enter parental PIN")) },
        text = {
            KeepPinDialogPosition()
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PinField(pin, { pin = it; error = false }, t("PIN"), error)
                if (setup) PinField(repeatPin, { repeatPin = it; error = false }, t("Confirm PIN"), error)
                if (error) Text(t(if (setup) "Enter the same PIN twice, using 4 to 8 digits." else "Incorrect PIN."), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(t(if (setup) "Save" else "Unlock")) {
            error = (setup && pin != repeatPin) || !submit(pin)
        } },
        dismissButton = { TextButton(t("Cancel"), dismiss) })
}

@Composable
fun ProfilePinEditor(hasPin: Boolean, dismiss: () -> Unit, save: (String, String?) -> Boolean) {
    var current by remember { mutableStateOf("") }
    var pin by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(t("Profile PIN")) }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (hasPin) PinField(current, { current = it; invalid = false }, t("Current PIN"), invalid)
            PinField(pin, { pin = it; invalid = false }, t("New PIN"), invalid)
            PinField(repeat, { repeat = it; invalid = false }, t("Confirm new PIN"), invalid)
            if (invalid) Text(t("Enter the same PIN twice, using 4 to 8 digits."), color = MaterialTheme.colorScheme.error)
            if (hasPin) TextButton(t("Remove PIN")) {
                if (save(current, null)) dismiss() else invalid = true
            }
        }
    }, confirmButton = { TextButton(t("Save")) {
        if (pin == repeat && save(current, pin)) dismiss() else invalid = true
    } }, dismissButton = { TextButton(t("Cancel"), dismiss) })
}

@Composable
private fun PinField(value: String, update: (String) -> Unit, label: String, error: Boolean) {
    OutlinedTextField(value, { update(it.filter { char -> char in '0'..'9' }.take(8)) }, label = { Text(label) },
        visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        singleLine = true, isError = error)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileStatsCards(usage: List<Triple<String, Long, Long>>, liked: Int, playlists: Int) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        for ((label, total, week) in usage) {
            Row(Modifier.width(192.dp).background(Color(0xFF252525), RoundedCornerShape(22.dp)).padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Bottom) {
                Column {
                    Text(label, color = Color(0xFFB7B7B7))
                    Text("${total / 60}", fontSize = 38.sp, lineHeight = 40.sp, color = Color.White)
                    Text("min · ${week / 60} / 7d", color = Color(0xFFB7B7B7))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                    val ratio = if (total > 0) (week.toFloat() / total).coerceIn(0f, 1f) else 0f
                    Box(Modifier.width(9.dp).height((4 + 32 * ratio).dp).background(Color(0xFFF9F8FF), RoundedCornerShape(3.dp)))
                    Box(Modifier.width(13.dp).height((if (total > 0) 36 else 4).dp).background(Color(0xFFFF8029), RoundedCornerShape(3.dp)))
                }
            }
        }
        for ((label, value) in listOf(t("Liked") to liked, t("Playlists") to playlists)) {
            Column(Modifier.width(136.dp).background(Color(0xFF252525), RoundedCornerShape(22.dp)).padding(14.dp)) {
                Text(label, color = Color(0xFFB7B7B7))
                Text(value.toString(), fontSize = 38.sp, lineHeight = 40.sp, color = Color.White)
            }
        }
    }
}

@Composable
fun AuraProfilePanel(avatar: Int, close: () -> Unit, photo: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(24.dp)
    val fill = if (LocalAuraAppearance.current == AuraAppearance.Classic) LocalAuraAppearance.current.menu
        else Color(0xFF171B20)
    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().heightIn(max = 780.dp)
            .clip(shape).background(fill).border(1.dp, Color(0xFF42505A), shape)
            .verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().height(154.dp)) {
                Box(Modifier.fillMaxWidth().height(117.dp).clip(RoundedCornerShape(bottomStart = 20.dp, bottomEnd = 20.dp))) {
                    Image(painterResource(Res.drawable.profile_clouds), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Transparent, Color(0x38312C49)))))
                }
                Box(Modifier.align(Alignment.TopEnd).padding(12.dp).clip(CircleShape).background(Color(0xB82A2635))) {
                    TextButton("×", close)
                }
                Box(Modifier.align(Alignment.BottomStart).padding(start = 22.dp).size(78.dp)
                    .background(fill, CircleShape).padding(4.dp)) {
                    ProfilePhoto(avatar, photo, Modifier.fillMaxSize())
                }
            }
            Column(Modifier.padding(start = 22.dp, end = 22.dp, top = 8.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
        }
    }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
private fun imageBytes(photo: String): ByteArray? = runCatching { Base64.decode(photo) }.getOrNull()

@Composable
fun ProfilePhoto(avatar: Int, photo: String?, modifier: Modifier) {
    val bytes = remember(photo) { photo?.let(::imageBytes) }
    if (bytes == null) AuraProfileAvatar(avatar, modifier)
    else AsyncImage(bytes, null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProfileManager(
    profiles: LocalProfiles, personal: Boolean, dismiss: () -> Unit, changePin: () -> Unit, remove: (String) -> Unit, activeId: String?, playlists: Int, platform: AuraPlatform,
) {
    var editing by remember(personal, activeId) { mutableStateOf(activeId ?: profiles.entries.firstOrNull()?.id) }
    val selected = profiles.entries.firstOrNull { it.id == editing }
    var avatar by remember(editing) { mutableIntStateOf(selected?.avatar ?: 0) }
    var photo by remember(editing) { mutableStateOf(editing?.let(profiles::photo)) }
    var name by remember(editing) { mutableStateOf(selected?.name.orEmpty()) }
    var options by remember(editing) { mutableStateOf(selected?.let(profiles::options) ?: ProfileOptions()) }
    var appearance by remember(editing) { mutableStateOf(editing?.let(profiles::appearance) ?: AuraAppearance.Classic) }
    var invalid by remember(editing) { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<LocalProfile?>(null) }
    var personalPin by remember { mutableStateOf(false) }
    if (personalPin && selected != null) {
        ProfilePinEditor(profiles.hasPersonalPin(selected.id), { personalPin = false }) { current, next ->
            profiles.savePersonalPin(selected.id, current, next)
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        AuraProfilePanel(avatar, dismiss, photo = photo) {
            Text(selected?.name ?: t("Add profile"), color = Color.White, fontSize = 25.sp)
            if (!personal) FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                profiles.entries.forEach { profile ->
                    FilterButton(profile.name, editing == profile.id) { editing = profile.id }
                }
                FilterButton(t("Add profile"), editing == null) { editing = null }
            }
            if (!personal && selected != null && selected.id != "main") {
                TextButton(t("Delete profile")) { deleting = selected }
            }
            if (selected != null) {
                ProfileStatsCards(PlaybackMedium.entries.map { medium ->
                    val label = when (medium) {
                        PlaybackMedium.Movie -> t("Movies")
                        PlaybackMedium.Series -> t("TV Shows")
                        PlaybackMedium.Music -> t("Music")
                    }
                    Triple(label, profiles.total(selected.id, medium), profiles.weekly(selected.id, medium))
                }, profiles.liked(selected.id), if (selected.id == "main") playlists else 0)
            }
            HorizontalDivider(color = Color(0xFF373D43))
            OutlinedTextField(name, { name = it.take(28); invalid = false }, Modifier.fillMaxWidth(),
                label = { Text(t("Profile name")) }, singleLine = true, isError = invalid)
            ProfileOptionsFields(options, canChooseAge = !personal && editing != "main" && (editing == null || editing != activeId),
                canGrantSettings = false, canSetAnime = !personal) { options = it }
            ProfileAppearanceField(appearance) { appearance = it }
            if (personal && selected != null && selected.id != "main" && !selected.child) {
                Pill(t("Profile PIN")) { personalPin = true }
            }
            if (!profiles.hasPin && options.restricted) Text(t("Set a parental PIN before saving a kids or teen profile."))
            if (personal && selected?.id == activeId && activeId != "main") {
                platform.extensions?.ProfilePluginSwitches()
            }
            HorizontalDivider(color = Color(0xFF373D43))
            Text(t("Profile picture"), color = Color.White)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ProfilePhoto(avatar, photo, Modifier.size(48.dp))
                ProfileAvatarPicker(avatar) { avatar = it; photo = null }
            }
            platform.ProfilePhotoPicker { bytes ->
                if (bytes.size <= 128_000) photo = encodeProfilePhoto(bytes)
            }
            val extension = platform.extensions
            if (!personal && selected != null && extension != null) {
                ProfileTransferActions(extension, profiles.remoteId(selected.id)) {
                    val metadata = AuraBackupProfile(profiles.remoteId(selected.id), selected.name, selected.child, selected.avatar,
                        age = profiles.options(selected).age)
                    extension.backupAuraProfile(metadata, profiles.archive(selected))
                }
            }
            if (invalid) Text(t("Choose a unique profile name. The maximum is 12 profiles."), color = MaterialTheme.colorScheme.error)
            if (!personal) FlowRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                if (selected != null) {
                    TextButton(t(if (selected.id == profiles.defaultId) "Clear default profile" else "Set as default profile")) {
                        profiles.setDefault(selected.id.takeUnless { it == profiles.defaultId })
                    }
                }
                TextButton(t(if (profiles.hasPin) "Change parental PIN" else "Set parental PIN"), changePin)
            }
            HorizontalDivider(color = Color(0xFF373D43))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(t("Cancel"), dismiss)
                Pill(t(if (editing == null) "Add profile" else "Save")) {
                    if (options.restricted && !profiles.hasPin) {
                        changePin()
                    } else if (profiles.saveProfile(editing, name, options.restricted, avatar)) {
                        val id = editing ?: profiles.entries.lastOrNull()?.id
                        if (id != null) {
                            profiles.setPhoto(id, photo)
                            profiles.saveOptions(id, options)
                            profiles.setAppearance(id, appearance)
                        }
                        editing = id
                        invalid = false
                    } else invalid = true
                }
            }
            if (personal && selected != null && selected.id != "main") {
                ProfileDangerZone { remove(selected.id) }
            }
        }
    }
    deleting?.let { profile -> AlertDialog(onDismissRequest = { deleting = null }, title = { Text(t("Remove %s?", profile.name)) },
        confirmButton = { TextButton(t("Delete profile")) { remove(profile.id); editing = "main"; deleting = null } },
        dismissButton = { TextButton(t("Cancel")) { deleting = null } }) }
}

@Composable
private fun TextButton(label: String, action: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = action) { Text(label) }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
fun encodeProfilePhoto(bytes: ByteArray): String = Base64.encode(bytes)
