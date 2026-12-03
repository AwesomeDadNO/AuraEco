package no.aura.launcher

import no.aura.box.ui.AuraAppearance
import no.aura.box.ui.ProfileAppearanceField

import android.content.Context
import android.util.Base64
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import no.aura.box.PlaybackMedium
import no.aura.box.AuraProfileAvatar
import no.aura.box.ProfileAvatarCount
import no.aura.box.ProfileAvatarPicker
import no.aura.box.ProfileStatsCards
import org.json.JSONObject
import java.util.Locale
import java.time.LocalDate
import no.aura.box.localId
import no.aura.box.t
import java.util.UUID
import no.aura.box.PinAttempts
import no.aura.box.jvm.newPortableParentalPin
import no.aura.box.jvm.validProfilePin
import no.aura.box.jvm.verifyPortableParentalPin

internal val LocalProfiles = staticCompositionLocalOf<Profiles?> { null }

internal class Profiles(private val context: Context) {
    private val prefs = context.getSharedPreferences("aura_profiles", 0)
    var users by mutableStateOf(load())
        private set
    var active by mutableStateOf(prefs.getString("active", "main").orEmpty().takeIf { it in users } ?: "main")
        private set
    var defaultProfile by mutableStateOf(prefs.getString("default_profile", null)?.takeIf { it in users })
        private set
    private var children by mutableStateOf(users.keys.filter { prefs.getBoolean("child_$it", false) }.toSet())
    private var avatars by mutableStateOf(users.keys.associateWith { prefs.getInt("avatar_$it", 0) })
    private val pinVault = no.aura.cortex.AndroidKeystoreStorage(context, "aura_profile_pin")
    private val pinAttempts = PinAttempts({ prefs.getString(it, null) }, { key, value ->
        prefs.edit().putString(key, value).apply()
    })
    var hasPin by mutableStateOf(prefs.contains("pin_hash") || pinVault.get("parental") != null)
        private set
    var restoreRevision by mutableIntStateOf(0)
        private set
    val isChild get() = active in children
    val allowsMusic get() = options(active).allowsMusic
    val catalogGenre get() = 10751.takeIf { options(active).age == no.aura.box.ProfileAge.CHILD }

    private fun load(): Map<String, String> {
        val stored = runCatching { JSONObject(prefs.getString("users", "{}").orEmpty()) }.getOrElse { JSONObject() }
        return linkedMapOf("main" to stored.optString("main", "AwesomeDad")).apply {
            stored.keys().forEach { id ->
                stored.optString(id).takeIf { id != "main" && it.isNotBlank() }?.let { put(id, it) }
            }
        }
    }

    fun backupDone(serverId: String) = prefs.getBoolean("aurasync.$serverId.profileSetup", false)
    fun markBackupDone(serverId: String) { prefs.edit().putBoolean("aurasync.$serverId.profileSetup", true).apply() }

    fun backupRows() = users.map { (id, name) ->
        no.aura.box.AuraBackupProfile(if (id == "main") "p_admin" else prefs.getString("aurasync.profile.$id", id) ?: id,
            name, isChild(id), avatar(id), age = options(id).age)
    }

    fun restore(backup: List<no.aura.box.AuraBackupProfile>): Int =
        if (active == "main") restoreRows(backup) else 0

    private fun restoreRows(backup: List<no.aura.box.AuraBackupProfile>): Int {
        val edit = prefs.edit()
        var count = 0
        for (profile in backup) {
            val id = if (profile.id in setOf("main", "p_admin", "default") && !profile.child) "main"
                else users.keys.firstOrNull { it == profile.id || prefs.getString("aurasync.profile.$it", null) == profile.id } ?: profile.localId()
            if (id !in users && profile.age == no.aura.box.ProfileAge.TEEN) {
                edit.putString("age_$id", profile.age.name)
            }
            users = users + (id to profile.name)
            children = if (profile.child) children + id else children - id
            avatars = avatars + (id to profile.avatar)
            edit.putString("aurasync.profile.$id", profile.id).putBoolean("child_$id", profile.child).putInt("avatar_$id", profile.avatar)
            count++
        }
        edit.putString("users", JSONObject(users).toString()).apply()
        return count
    }

    fun isChild(id: String): Boolean = id in children
    fun avatar(id: String): Int = avatars[id] ?: 0
    fun needsParentPin(id: String): Boolean = no.aura.box.requiresParentalProfilePin(hasPin, isChild, isChild(id), id == "main")
    fun needsPersonalPin(id: String): Boolean = id != "main" && !isChild(id) && pinVault.get("profile_$id") != null
    fun needsPin(id: String): Boolean = needsParentPin(id) || needsPersonalPin(id)
    fun mayCreate(): Boolean = active == "main"

    var onSwitch: (String) -> Unit = {}

    fun select(id: String, parentPin: String = "", personalPin: String = ""): Boolean {
        if (id !in users || needsParentPin(id) && !verifyPin(parentPin) ||
            needsPersonalPin(id) && !verifyPersonalPin(id, personalPin)) return false
        if (id != active) onSwitch(id)
        active = id
        prefs.edit().putString("active", id).apply()
        return true
    }

    fun add(name: String, child: Boolean = false, avatar: Int = 0): Boolean {
        val cleaned = name.trim()
        if (!mayCreate() || cleaned.isEmpty() || users.values.any { it.equals(cleaned, true) } || (child && !hasPin)) return false
        val id = UUID.randomUUID().toString()
        users = users + (id to cleaned)
        if (child) children = children + id
        avatars = avatars + (id to avatar)
        prefs.edit().putString("users", JSONObject(users).toString()).putBoolean("child_$id", child).putInt("avatar_$id", avatar).apply()
        return true
    }

    fun update(id: String, name: String, child: Boolean, avatar: Int): Boolean {
        val label = name.trim()
        if ((!mayCreate() && (id != active || child != isChild(id))) || id !in users || label.isBlank() || (child && (id == "main" || !hasPin)) ||
            users.any { (key, value) -> key != id && value.equals(label, true) }) return false
        users = users + (id to label)
        children = if (child) children + id else children - id
        avatars = avatars + (id to avatar)
        prefs.edit().putString("users", JSONObject(users).toString()).putBoolean("child_$id", child).putInt("avatar_$id", avatar).apply()
        return true
    }

    fun setDefault(id: String?) {
        if (!mayCreate() || (id != null && id !in users)) return
        defaultProfile = id
        prefs.edit().putString("default_profile", id).apply()
    }

    fun removeByRemoteId(id: String) {
        users.keys.firstOrNull { remoteId(it) == id }?.let { remove(it) }
    }

    fun remove(id: String, parentPin: String = "") {
        if ((!mayCreate() && (id != active || isChild && hasPin && !verifyPin(parentPin))) ||
            id == "main" || id !in users) return
        pinVault.remove("profile_$id")
        if (defaultProfile == id) {
            defaultProfile = null
            prefs.edit().remove("default_profile").apply()
        }
        if (active == id) {
            onSwitch("")
            active = ""
            prefs.edit().remove("active").apply()
        }
        users = users - id
        children = children - id
        avatars = avatars - id
        prefs.edit().putString("users", JSONObject(users).toString()).remove("child_$id").remove("avatar_$id").remove("photo_$id").remove("aurasync.profile.$id").apply {
            PlaybackMedium.entries.forEach { remove(statKey(id, it)) }
            for (key in listOf("age", "identity", "anime", "settings", AuraAppearance.profileKey)) remove("${key}_$id")
        }.apply()
        listOf("aura", "aura_viewing", "aura_watched", "aura_love", "aura_local_music").forEach { base ->
            context.deleteSharedPreferences("${base}_$id")
        }
    }

    private fun verifyPersonalPin(id: String, pin: String): Boolean = runCatching {
        val key = "profile_$id"
        val verifier = pinVault.get(key) ?: return false
        verifyPinVerifier(key, verifier, pin)
    }.getOrDefault(false)

    fun savePersonalPin(id: String, current: String, next: String?): Boolean {
        if (id != active || id == "main" || isChild || needsPersonalPin(id) && !verifyPersonalPin(id, current)) return false
        val key = "profile_$id"
        if (next == null) {
            pinVault.remove(key)
            return pinVault.get(key) == null
        }
        return savePinVerifier(key, next)
    }

    fun savePin(pin: String, current: String): Boolean {
        if (!mayCreate() || !validProfilePin(pin) || (hasPin && !verifyPin(current))) return false
        if (!savePinVerifier("parental", pin)) return false
        prefs.edit().remove("pin_salt").remove("pin_hash").apply()
        hasPin = true
        return true
    }

    fun parentalPinVerifier(): String? {
        pinVault.get("parental")?.let { return it }
        val salt = prefs.getString("pin_salt", null) ?: return null
        val digest = prefs.getString("pin_hash", null) ?: return null
        return "pbkdf2:${Base64.decode(salt, Base64.NO_WRAP).toHexString()}:${Base64.decode(digest, Base64.NO_WRAP).toHexString()}"
    }

    fun importParentalPin(verifier: String): Boolean {
        if (!mayCreate() || hasPin || !no.aura.box.isPortableParentalPin(verifier)) return false
        pinVault.put("parental", verifier)
        hasPin = pinVault.get("parental") == verifier
        return hasPin
    }

    private fun savePinVerifier(key: String, pin: String): Boolean = runCatching {
        if (!validProfilePin(pin)) return false
        val verifier = newPortableParentalPin(pin)
        pinVault.put(key, verifier)
        pinVault.get(key) == verifier
    }.getOrDefault(false)

    private fun verifyPinVerifier(key: String, verifier: String, pin: String) = pinAttempts.verify(key) {
        if (!verifyPortableParentalPin(verifier, pin)) return@verify false
        if (!verifier.startsWith("pbkdf2:")) savePinVerifier(key, pin)
        if (key == "parental" && prefs.contains("pin_hash")) {
            runCatching {
                if (pinVault.get(key) == null) pinVault.put(key, verifier)
                if (pinVault.get(key) != null) prefs.edit().remove("pin_salt").remove("pin_hash").apply()
            }
        }
        true
    }

    private fun verifyPin(pin: String): Boolean = runCatching {
        val verifier = parentalPinVerifier() ?: return false
        verifyPinVerifier("parental", verifier, pin)
    }.getOrDefault(false)

    private var appearanceRevision by mutableIntStateOf(0)

    fun appearance(id: String): AuraAppearance {
        appearanceRevision // Android preferences are not observable.
        return AuraAppearance.fromStored(prefs.getString("${AuraAppearance.profileKey}_$id", null))
            ?: AuraAppearance.Classic
    }

    fun setAppearance(id: String, appearance: AuraAppearance) {
        if (id !in users || (id != active && !mayCreate())) return
        prefs.edit().putString("${AuraAppearance.profileKey}_$id", appearance.name).apply()
        appearanceRevision++
    }

    fun mayOpenSettings(): Boolean = active == "main" || !isChild

    fun options(id: String): no.aura.box.ProfileOptions = no.aura.box.decodeProfileOptions(
        prefs.getString("age_$id", null), prefs.getString("identity_$id", null),
        prefs.getBoolean("anime_$id", false).takeIf { prefs.contains("anime_$id") },
        prefs.getBoolean("settings_$id", false), isChild(id), prefs.getInt("youth_limit_$id", 15))

    fun saveOptions(id: String, options: no.aura.box.ProfileOptions) {
        if (id !in users) return
        if (!mayCreate()) {
            if (id == active) prefs.edit().putString("identity_$id", options.identity.name).apply()
            return
        }
        prefs.edit().putString("age_$id", options.age.name).putString("identity_$id", options.identity.name)
            .putBoolean("anime_$id", options.allowAnime).putInt("youth_limit_$id", options.youthLimit)
            .putBoolean("settings_$id", id != "main" && options.allowSettings && !options.restricted).apply()
    }

    fun canWatch(certification: String?): Boolean {
        return options(active).canWatch(certification, japanese = false, animated = false)
    }

    fun canWatchTitle(detail: no.aura.os.v2.tmdb.TmdbDetails?, genreIds: List<Int> = emptyList()): Boolean {
        if (!isChild) return true
        if (detail == null) return false
        val policy = options(active)
        val rating = detail.norwegianCertification?.takeIf { policy.age == no.aura.box.ProfileAge.TEEN } ?: detail.certification
        return policy.canWatch(rating, detail.originalLanguage == "ja", genreIds.isEmpty() || 16 in genreIds)
    }

    private fun statKey(id: String, medium: PlaybackMedium) = "stat_${id}_${medium.name}"

    @Synchronized
    fun recordPlayback(medium: PlaybackMedium, seconds: Long, id: String = active) {
        if (seconds <= 0 || id !in users) return
        val key = statKey(id, medium)
        val day = LocalDate.now().toEpochDay()
        val dayKey = "${key}_day_${day}"
        val old = prefs.getLong(key, 0)
        val oldDay = prefs.getLong(dayKey, 0)
        prefs.edit().putLong(key, old + seconds.coerceAtMost(Long.MAX_VALUE - old))
            .putLong(dayKey, oldDay + seconds.coerceAtMost(Long.MAX_VALUE - oldDay))
            .remove("${key}_day_${day - 7}").apply()
    }

    fun weeklySeconds(id: String, medium: PlaybackMedium): Long {
        val day = LocalDate.now().toEpochDay()
        val key = statKey(id, medium)
        return (day - 6..day).sumOf { prefs.getLong("${key}_day_${it}", 0L) }
    }

    fun likedCount(id: String): Int {
        val prefsName = if (id == "main") "aura_love" else "aura_love_${id}"
        return context.getSharedPreferences(prefsName, 0).all.values.count { it == true }
    }

    fun playbackSeconds(id: String, medium: PlaybackMedium): Long = prefs.getLong(statKey(id, medium), 0L)

    fun photo(id: String): String? = prefs.getString("photo_$id", null)

    fun setPhoto(id: String, photo: String?) {
        prefs.edit().putString("photo_$id", photo).apply()
    }

    private fun profilePrefs(base: String, id: String) =
        context.getSharedPreferences(if (id == "main") base else "${base}_$id", 0)

    fun remoteId(id: String) = if (id == "main") "p_admin" else prefs.getString("aurasync.profile.$id", id) ?: id

    fun archiveByRemoteId(id: String): String? {
        val local = users.keys.firstOrNull { remoteId(it) == id } ?: return null
        val row = backupRows().firstOrNull { it.id == id } ?: return null
        return archive(local, row)
    }

    fun archive(id: String, profile: no.aura.box.AuraBackupProfile): String {
        val data = JSONObject().put(AuraAppearance.profileKey, appearance(id).name)
        data.put("watchlist", profilePrefs("aura", id).getStringSet("watchlist", emptySet()).orEmpty().joinToString(","))
        data.put("liked", profilePrefs("aura_love", id).all.filterValues { it == true }.keys.joinToString(","))
        data.put("watched-episodes", profilePrefs("aura_watched", id).getStringSet("seen", emptySet()).orEmpty()
            .joinToString(",") { key -> key.replace(Regex("^(tmdb:tv:[0-9]+):([0-9]+):([0-9]+)$"), "$1:s$2:e$3") })
        val resume = org.json.JSONArray()
        profilePrefs("aura_viewing", id).all.forEach { (key, value) ->
            val row = runCatching { JSONObject(value as String) }.getOrNull() ?: return@forEach
            resume.put(row.put("id", key).put("artwork", row.optString("art")).put("time", row.optLong("updated")))
        }
        data.put("video-resume", resume.toString())
        val music = profilePrefs("aura_local_music", id)
        for (key in listOf("music-playlists", "music-favorites", "music-artists")) {
            music.getString(key, null)?.let { data.put(key, it) }
        }
        val day = LocalDate.now().toEpochDay()
        for (medium in PlaybackMedium.entries) {
            val key = statKey(id, medium)
            val common = "playback.seconds.${medium.name}"
            data.put(common, prefs.getLong(key, 0).toString())
            for (date in day - 6..day) data.put("$common.day.$date", prefs.getLong("${key}_day_$date", 0).toString())
        }
        return JSONObject().put("version", 1).put("profile_id", profile.id).put("name", profile.name)
            .put("child", profile.child).put("age", options(id).age.name).put("avatar", profile.avatar)
            .put("photo", photo(id)).put("data", data).toString()
    }

    fun applyArchive(profileId: String, archive: String): Boolean =
        active == "main" && applyProfileArchive(profileId, archive)

    fun applyLocalArchive(profileId: String, archive: String): Boolean =
        (active == "main" || users.keys.any { remoteId(it) == profileId }) && applyProfileArchive(profileId, archive)

    private fun applyProfileArchive(profileId: String, archive: String): Boolean {
        if (archive.length > 1_500_000) return false
        val root = runCatching { JSONObject(archive) }.getOrNull() ?: return false
        if (root.optInt("version") != 1 || root.optString("profile_id") != profileId) return false
        val name = root.optString("name").take(28).ifBlank { return false }
        val child = root.optBoolean("child")
        if (child && !hasPin) return false
        val data = root.optJSONObject("data") ?: return false
        val existingId = users.keys.firstOrNull { it == profileId || prefs.getString("aurasync.profile.$it", null) == profileId }
        val profile = no.aura.box.AuraBackupProfile(profileId, name, child, root.optInt("avatar").coerceIn(0, ProfileAvatarCount - 1))
        if (restoreRows(listOf(profile)) != 1) return false
        val id = existingId ?: if (profileId in setOf("main", "p_admin", "default") && !child) "main" else profile.localId()

        val music = profilePrefs("aura_local_music", id).edit()
        for (key in listOf("music-playlists", "music-favorites", "music-artists")) {
            (data.opt(key) as? String)?.let { music.putString(key, it) }
        }
        music.apply()
        fun savedKeys(key: String): Set<String>? = (data.opt(key) as? String)
            ?.split(',')?.filter { it.startsWith("tmdb:") }?.toSet()
        savedKeys("watchlist")?.let { profilePrefs("aura", id).edit().putStringSet("watchlist", it).apply() }
        savedKeys("watched-episodes")?.let { watched ->
            val seen = watched.map { it.replace(Regex("^(tmdb:tv:[0-9]+):s([0-9]+):e([0-9]+)$"), "$1:$2:$3") }.toSet()
            profilePrefs("aura_watched", id).edit().putStringSet("seen", seen).apply()
        }
        savedKeys("liked")?.let { liked ->
            val reactions = profilePrefs("aura_love", id).edit().clear()
            liked.forEach { reactions.putBoolean(it, true) }
            reactions.apply()
        }
        (data.opt("video-resume") as? String)?.let { json ->
            val rows = runCatching { org.json.JSONArray(json) }.getOrNull()
            if (rows != null) {
                val viewing = profilePrefs("aura_viewing", id).edit().clear()
                for (index in 0 until minOf(rows.length(), 50)) {
                    val row = rows.optJSONObject(index) ?: continue
                    val key = row.optString("id").takeIf { it.startsWith("tmdb:") } ?: continue
                    row.put("art", row.optString("artwork")).put("updated", row.optLong("time"))
                    viewing.putString(key, row.toString())
                }
                viewing.apply()
            }
        }
        val edit = prefs.edit()
        no.aura.box.explicitProfileAge(root.optString("age"), child)?.let { edit.putString("age_$id", it.name) }
        val day = LocalDate.now().toEpochDay()
        for (medium in PlaybackMedium.entries) {
            val key = statKey(id, medium)
            val common = "playback.seconds.${medium.name}"
            data.optString(common).toLongOrNull()?.takeIf { it >= 0 }?.let { edit.putLong(key, it) }
            for (date in day - 6..day) data.optString("$common.day.$date").toLongOrNull()
                ?.takeIf { it >= 0 }?.let { edit.putLong("${key}_day_$date", it) }
        }
        (root.opt("photo") as? String)?.takeIf { it.length <= 180_000 }?.let { edit.putString("photo_$id", it.takeIf(String::isNotEmpty)) }
        edit.apply()
        AuraAppearance.fromStored(data.optString(AuraAppearance.profileKey))?.let { appearance ->
            prefs.edit().putString("${AuraAppearance.profileKey}_$id", appearance.name).apply()
            appearanceRevision++
        }
        return true
    }

    fun updateImportedAge(profileId: String, age: no.aura.box.ProfileAge): Boolean {
        val id = users.keys.firstOrNull { remoteId(it) == profileId } ?: return false
        if (!mayCreate() || !hasPin || !isChild(id) || age == no.aura.box.ProfileAge.ADULT) return false
        prefs.edit().putString("age_$id", age.name).apply()
        return true
    }

    fun reloadRestoredProfile() { restoreRevision++ }

    var localSyncRevision by mutableIntStateOf(0)
        private set
    fun refreshLocalSync() { localSyncRevision++ }

    fun preferencesName(base: String) = if (active == "main") base else "${base}_$active"
}

@Composable
internal fun TvAuraProfileRestore(profiles: Profiles, showButton: Boolean) {
    val core = LocalAuraCore.current
    if (profiles.active != "main" || (core == null && !showButton)) return
    no.aura.box.AuraProfileRestore(core?.server?.id, if (showButton) ({ true }) else profiles::backupDone,
        profiles::markBackupDone, fetch = {
            val result = core?.profiles()
            when (result) {
                is no.aura.corelink.CoreResult.Ok -> {
                    val state = core.syncState()
                    val status = when (state) {
                        is no.aura.corelink.CoreResult.Ok -> t("AuraSync profile: %s", state.data["profile_id"] ?: "—")
                        is no.aura.corelink.CoreResult.Error -> state.description
                    }
                    no.aura.box.AuraProfileBackupResult.Loaded(no.aura.box.decodeAuraProfiles(result.data["profiles"]), status)
                }
                is no.aura.corelink.CoreResult.Error -> no.aura.box.AuraProfileBackupResult.Failed(result.description)
                null -> no.aura.box.AuraProfileBackupResult.Failed(t("AuraCore is unavailable."))
            }
        }, restore = profiles::restore, showSettingsButton = showButton, backup = backup@{
            val client = core ?: return@backup no.aura.box.AuraProfileBackupResult.Failed(t("Connect AuraCore in Settings first."))
            val session = client.musicSession
                ?: return@backup no.aura.box.AuraProfileBackupResult.Failed(t("Connect AuraCore in Settings first."))
            val rows = profiles.backupRows()
            for (row in rows) {
                if (client.musicSession !== session) return@backup no.aura.box.AuraProfileBackupResult.Failed(t("AuraCore connection changed."))
                val result = client.saveProfile(row.id, mapOf("name" to row.name, "is_kids" to row.child, "avatar" to row.avatar.toString()))
                if (result is no.aura.corelink.CoreResult.Error) return@backup no.aura.box.AuraProfileBackupResult.Failed(result.description)
            }
            no.aura.box.AuraProfileBackupResult.Loaded(rows, "")
        })
}

@Composable
internal fun ProfileStartup(profiles: Profiles, core: no.aura.corelink.AuraCoreClient, content: @Composable () -> Unit) {
    var splash by remember { mutableStateOf(true) }
    var ready by remember { mutableStateOf(false) }
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(profiles) {
        delay(260)
        alpha.animateTo(1f, tween(480))
        delay(300)
        splash = false
        val default = profiles.defaultProfile
        if (default != null && !profiles.needsPin(default)) ready = profiles.select(default)
    }
    val backup = profiles.backupRows()
    LaunchedEffect(core.server, backup, profiles.active, ready) {
        val server = core.server ?: return@LaunchedEffect
        if (!ready || profiles.active != "main") return@LaunchedEffect
        val key = "register.${server.id}.${backup.toString().hashCode()}"
        if (profiles.backupDone(key)) return@LaunchedEffect
        val stored = core.profiles() as? no.aura.corelink.CoreResult.Ok ?: return@LaunchedEffect
        val registeredIds = no.aura.box.decodeAuraProfiles(stored.data["profiles"]).map { it.id }.toSet()
        val saved = backup.filter { it.id !in registeredIds }.map { row ->
            core.saveProfile(row.id, mapOf("name" to row.name, "is_kids" to row.child, "avatar" to row.avatar.toString()))
        }
        if (saved.all { it is no.aura.corelink.CoreResult.Ok }) profiles.markBackupDone(key)
    }
    if (!splash && (!profiles.hasPin || ready)) CompositionLocalProvider(LocalAuraCore provides core) { TvAuraProfileRestore(profiles, false) }
    when {
        ready && profiles.active in profiles.users -> content()
        splash -> no.aura.box.ui.BrandSplash("AuraOS", alpha.value, androidx.compose.ui.graphics.SolidColor(Night))
        else -> Box(Modifier.fillMaxSize().background(Night).padding(36.dp), contentAlignment = Alignment.Center) {
            CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
                Column(Modifier.widthIn(max = 720.dp), horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(t("Who is watching?"), color = Color.White, fontSize = 32.sp, fontWeight = FontWeight.Bold)
                    ProfileControls(profiles, manage = false, startup = true) { ready = true }
                }
            }
        }
    }
}


@Composable
private fun ProfileAvatar(avatar: Int) {
    AuraProfileAvatar(avatar, Modifier.size(46.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileControls(profiles: Profiles, manage: Boolean, startup: Boolean = false, playlists: Int = 0, transfer: no.aura.box.AuraExtensions? = null, onSelected: () -> Unit = {}) {
    var editing by remember { mutableStateOf<String?>(null) }
    var editingPin by remember { mutableStateOf(false) }
    var personalPinEditor by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    var parentalDelete by remember { mutableStateOf<String?>(null) }
    var selecting by remember { mutableStateOf<String?>(null) }
    var stats by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val first = remember { FocusRequester() }
    val ordered = profiles.users.entries.sortedBy { if (it.key == profiles.defaultProfile) 0 else 1 }
    val canManage = manage && profiles.mayCreate()
    if (startup) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ordered.forEachIndexed { index, (id, label) ->
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    no.aura.box.ProfilePhoto(profiles.avatar(id), profiles.photo(id), Modifier.size(104.dp))
                    Pill(if (profiles.isChild(id)) "$label · ${t(profiles.options(id).age.label)}" else label,
                        modifier = if (index == 0) Modifier.focusRequester(first) else Modifier) {
                        if (profiles.needsPin(id)) selecting = id
                        else if (profiles.select(id)) onSelected()
                    }
                }
            }
        }
        if (!profiles.hasPin && profiles.mayCreate()) Pill(t("Add profile")) { editing = "" }
    } else Column(Modifier.heightIn(max = 460.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(9.dp)) {
        if (!manage) {
            Pill(t("My profile")) { stats = profiles.active }
            ProfileAppearanceField(profiles.appearance(profiles.active)) { profiles.setAppearance(profiles.active, it) }
        }
        ordered.forEachIndexed { index, (id, label) ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(profiles.avatar(id))
                val role = when {
                    id == "main" -> " · " + t("Main profile")
                    profiles.isChild(id) -> " · ${t(profiles.options(id).age.label)}"
                    else -> ""
                }
                val default = if (id == profiles.defaultProfile) " · " + t("Default") else ""
                Pill("$label$role$default", primary = id == profiles.active, modifier = if (index == 0) Modifier.focusRequester(first) else Modifier) {
                    if (profiles.needsPin(id)) selecting = id
                    else if (profiles.select(id)) onSelected()
                }
                if (canManage) Pill(t("Statistics")) { stats = id }
                if (canManage) {
                    Pill(t("Edit")) { editing = id }
                    if (id != "main") Pill(t("Remove")) { deleting = id }
                }
            }
        }
        if ((manage || startup) && profiles.mayCreate()) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!startup || !profiles.hasPin) Pill(t("Add profile")) { editing = "" }
                if (manage) Pill(if (profiles.hasPin) t("Change PIN") else t("Set PIN")) { editingPin = true }
            }
        }
    }
    if (startup) LaunchedEffect(Unit) { withFrameNanos { }; first.requestFocus() }

    selecting?.let { id ->
        var pin by remember(id) { mutableStateOf("") }
        var wrong by remember(id) { mutableStateOf(false) }
        var personalPin by remember(id) { mutableStateOf("") }
        val input = remember(id) { FocusRequester() }
        val parentRequired = profiles.needsParentPin(id)
        val personalRequired = profiles.needsPersonalPin(id)
        var enterPersonal by remember(id) { mutableStateOf(!parentRequired) }
        val current = if (enterPersonal) personalPin else pin
        fun type(value: String) {
            if (enterPersonal) personalPin = value.take(8) else pin = value.take(8)
            wrong = false
        }
        AlertDialog(onDismissRequest = { selecting = null }, title = { Text(t("PIN for %s", profiles.users[id])) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (parentRequired && personalRequired) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Pill(t("Parental PIN"), primary = !enterPersonal) { enterPersonal = false }
                        Pill(t("Profile PIN"), primary = enterPersonal) { enterPersonal = true }
                    }
                } else Text(t(if (enterPersonal) "Profile PIN" else "Parental PIN"))
                Text("•".repeat(current.length).ifEmpty { "–" }, color = Color.White, fontSize = 22.sp)
                (1..9).chunked(3).forEach { digits ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (digit in digits) Pill(digit.toString(), modifier = if (digit == 1) Modifier.focusRequester(input) else Modifier) {
                            type(current + digit)
                        }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("0") { type(current + "0") }
                    Pill(t("Delete digit")) { type(current.dropLast(1)) }
                }
                if (wrong) Text(t("Incorrect PIN."), color = Orange)
            } },
            confirmButton = { Pill(t(if (parentRequired && personalRequired && !enterPersonal) "Next" else "Open")) {
                if (parentRequired && personalRequired && !enterPersonal) enterPersonal = true
                else if (profiles.select(id, pin, personalPin)) { selecting = null; onSelected() } else wrong = true
            } }, dismissButton = { Pill(t("Cancel")) { selecting = null } })
        LaunchedEffect(id) { withFrameNanos { }; input.requestFocus() }
    }
    if (personalPinEditor) {
        val id = profiles.active
        no.aura.box.ProfilePinEditor(profiles.needsPersonalPin(id), { personalPinEditor = false }) { current, next ->
            profiles.savePersonalPin(id, current, next)
        }
    }
    editing?.let { id ->
        var name by remember(id) { mutableStateOf(profiles.users[id].orEmpty()) }
        var options by remember(id) { mutableStateOf(profiles.options(id)) }
        var appearance by remember(id) { mutableStateOf(profiles.appearance(id)) }
        var avatar by remember(id) { mutableIntStateOf(profiles.avatar(id)) }
        var invalid by remember(id) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editing = null }, title = { Text(if (id.isBlank()) t("Add profile") else t("Edit profile")) },
            text = {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it.take(28); invalid = false }, label = { Text(t("Name")) },
                        singleLine = true, isError = invalid, supportingText = { if (invalid) Text(t("Choose a unique profile name.")) })
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        ProfileAvatar(avatar)
                        ProfileAvatarPicker(avatar) { avatar = it }
                    }
                    no.aura.box.ProfileOptionsFields(options, canChooseAge = canManage && id != "main",
                        canGrantSettings = false, canSetAnime = canManage) { options = it }
                    ProfileAppearanceField(appearance) { appearance = it }
                    if (options.restricted && !profiles.hasPin) Text(t("Set a parental PIN before saving a kids or teen profile."))
                    if (canManage && id.isNotBlank()) Pill(if (profiles.defaultProfile == id) t("Clear default profile") else t("Set as default profile")) {
                        profiles.setDefault(id.takeUnless { profiles.defaultProfile == id })
                    }
                }
            },
            confirmButton = { Pill(t("Save")) {
                if (options.restricted && !profiles.hasPin) {
                    editingPin = true
                    return@Pill
                }
                val saved = if (id.isBlank()) profiles.add(name, options.restricted, avatar) else profiles.update(id, name, options.restricted, avatar)
                if (saved) {
                    val savedId = id.ifBlank { profiles.users.keys.last() }
                    profiles.saveOptions(savedId, options)
                    profiles.setAppearance(savedId, appearance)
                    editing = null
                } else invalid = true
            } }, dismissButton = { Pill(t("Cancel")) { editing = null } })
    }
    if (editingPin) {
        var current by remember { mutableStateOf("") }
        var pin by remember { mutableStateOf("") }
        var repeat by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { editingPin = false }, title = { Text(t("Parental PIN")) },
            text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("Use four to eight digits."))
                if (profiles.hasPin) PinField(current, { current = it }, t("Current PIN"))
                PinField(pin, { pin = it }, t("New PIN"))
                PinField(repeat, { repeat = it }, t("Confirm new PIN"))
                if (invalid) Text(t("Check the current PIN and enter the same new PIN twice."), color = Orange)
            } },
            confirmButton = { Pill(t("Save")) {
                if (pin == repeat && profiles.savePin(pin, current)) editingPin = false else invalid = true
            } }, dismissButton = { Pill(t("Cancel")) { editingPin = false } })
    }
    deleting?.let { id ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(t("Delete %s?", profiles.users[id])) },
            confirmButton = { Pill(t("Delete profile")) { profiles.remove(id); deleting = null } },
            dismissButton = { Pill(t("Cancel")) { deleting = null } })
    }
    parentalDelete?.let { id ->
        var pin by remember { mutableStateOf("") }
        var invalid by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { parentalDelete = null }, title = { Text(t("Enter parental PIN")) },
            text = { PinField(pin, { pin = it; invalid = false }, t("PIN"), error = invalid) },
            confirmButton = { Pill(t("Delete profile")) {
                profiles.remove(id, parentPin = pin)
                if (id in profiles.users) invalid = true else parentalDelete = null
            } }, dismissButton = { Pill(t("Cancel")) { parentalDelete = null } })
    }
    stats?.let { id ->
        var photo by remember(id) { mutableStateOf(profiles.photo(id)) }
        androidx.compose.ui.window.Dialog(onDismissRequest = { stats = null },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            no.aura.box.AuraProfilePanel(profiles.avatar(id), close = { stats = null }, photo = photo) {
                    Text(profiles.users[id].orEmpty(), color = Color.White, fontSize = 26.sp)
                    ProfileStatsCards(listOf(PlaybackMedium.Movie to t("Movies"), PlaybackMedium.Series to t("TV Shows"),
                        PlaybackMedium.Music to t("Music")).map { (medium, label) ->
                        Triple(label, profiles.playbackSeconds(id, medium), profiles.weeklySeconds(id, medium))
                    }, profiles.likedCount(id), if (id == "main") playlists else 0)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (id == profiles.active || canManage) {
                            Pill(t("Edit")) { stats = null; editing = id }
                            if (canManage) Pill(if (profiles.hasPin) t("Change PIN") else t("Set PIN")) { stats = null; editingPin = true }
                        }
                    }
                    if (id == profiles.active) {
                        if (id != "main" && !profiles.isChild) Pill(t("Profile PIN")) { stats = null; personalPinEditor = true }
                        no.aura.box.AndroidProfilePhotoPicker { bytes ->
                            photo = no.aura.box.encodeProfilePhoto(bytes)
                            profiles.setPhoto(id, photo)
                        }
                        if (canManage && transfer != null) {
                            val profile = profiles.backupRows().firstOrNull { it.name == profiles.users[id] }
                            if (profile != null) no.aura.box.ProfileTransferActions(transfer, profile.id) {
                                transfer.backupAuraProfile(profile, profiles.archive(id, profile))
                            }
                        }
                    }
                    if (!manage && id == profiles.active && id != "main") {
                        no.aura.box.ProfileDangerZone {
                            stats = null
                            if (profiles.isChild && profiles.hasPin) parentalDelete = id else profiles.remove(id)
                        }
                    }
            }
        }
    }
}

@Composable
private fun PinField(value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, error: Boolean = false) {
    OutlinedTextField(value, { onValueChange(it.filter { char -> char in '0'..'9' }.take(8)) }, modifier = modifier,
        label = { Text(label) }, singleLine = true, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), isError = error,
        supportingText = { if (error) Text(t("Incorrect PIN.")) })
}
