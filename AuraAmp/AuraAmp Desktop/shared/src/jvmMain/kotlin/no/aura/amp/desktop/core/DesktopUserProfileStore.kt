package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Desktop profile & settings store that persists locally AND bridges seamlessly with AuraBox's
 * profile avatars & custom photos on the same Mac (and AuraCore `/api/v1/profiles`).
 */
class DesktopUserProfileStore(
    private val file: File = File(DesktopStorage.dataDir, "profiles.json"),
) : UserProfileStore {

    private val initial = loadFromDiskOrAuraBox()

    private val _profiles = MutableStateFlow(initial.profiles)
    override val profiles: StateFlow<List<UserProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow(
        initial.profiles.firstOrNull { it.id == initial.activeId } ?: initial.profiles.first()
    )
    override val activeProfile: StateFlow<UserProfile> = _activeProfile.asStateFlow()

    private val _followedArtists = MutableStateFlow(initial.followed)
    override val followedArtists: StateFlow<List<FollowedArtist>> = _followedArtists.asStateFlow()

    private val _appLanguage = MutableStateFlow(initial.language)
    override val appLanguage: StateFlow<String> = _appLanguage.asStateFlow()

    private val _onboardingCompleted = MutableStateFlow(initial.onboardingCompleted)
    override val onboardingCompleted: StateFlow<Boolean> = _onboardingCompleted.asStateFlow()

    private data class LoadedData(
        val activeId: String,
        val profiles: List<UserProfile>,
        val followed: List<FollowedArtist>,
        val language: String = "en",
        val onboardingCompleted: Boolean = false,
    )

    @Synchronized
    override fun setAppLanguage(code: String) {
        val clean = code.trim().lowercase().ifBlank { "en" }
        if (_appLanguage.value == clean) return
        _appLanguage.value = clean
        saveToDisk()
    }

    @Synchronized
    override fun setOnboardingCompleted(completed: Boolean) {
        if (_onboardingCompleted.value == completed) return
        _onboardingCompleted.value = completed
        saveToDisk()
    }

    @Synchronized
    override fun switchProfile(profileId: String) {
        val target = _profiles.value.firstOrNull { it.id == profileId } ?: return
        _activeProfile.value = target
        saveToDisk()
    }

    @Synchronized
    override fun createProfile(name: String, avatarIndex: Int): UserProfile? {
        val clean = name.trim()
        if (clean.isBlank()) return null
        val created = UserProfile(
            id = "prof_${System.currentTimeMillis()}",
            name = clean,
            avatarIndex = avatarIndex.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
        )
        _profiles.value = _profiles.value + created
        _activeProfile.value = created
        saveToDisk()
        return created
    }

    @Synchronized
    override fun updateActiveProfile(
        name: String?,
        avatarIndex: Int?,
        customPhotoBase64: String?,
        clearPhoto: Boolean,
        preferredQuality: PreferredAudioQuality?,
        screensaverIdleMinutes: Int?,
        screensaverMode: String?,
        selectedScreensaverId: String?,
    ): UserProfile {
        val current = _activeProfile.value
        val updated = current.copy(
            name = name?.trim()?.takeIf { it.isNotBlank() } ?: current.name,
            avatarIndex = avatarIndex?.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1) ?: current.avatarIndex,
            customPhotoBase64 = when {
                clearPhoto -> null
                customPhotoBase64 != null -> customPhotoBase64
                else -> current.customPhotoBase64
            },
            preferredQuality = preferredQuality ?: current.preferredQuality,
            screensaverIdleMinutes = screensaverIdleMinutes ?: current.screensaverIdleMinutes,
            screensaverMode = screensaverMode ?: current.screensaverMode,
            selectedScreensaverId = selectedScreensaverId ?: current.selectedScreensaverId,
        )
        _profiles.value = _profiles.value.map { if (it.id == updated.id) updated else it }
        _activeProfile.value = updated
        syncBackToAuraBoxPrefs(updated)
        saveToDisk()
        return updated
    }

    @Synchronized
    override fun recordPlayback(deltaMs: Long, trackStarted: Boolean, currentEpochDay: Long) {
        if (deltaMs <= 0L && !trackStarted) return
        val cur = _activeProfile.value
        val today = if (currentEpochDay > 0L) currentEpochDay else System.currentTimeMillis() / 86_400_000L
        val weekReset = cur.weekStartEpochDay <= 0L || (today - cur.weekStartEpochDay) >= 7L
        val nextWeekStart = if (weekReset) today else cur.weekStartEpochDay
        val nextWeekMs = (if (weekReset) 0L else cur.weekPlaybackMs) + deltaMs.coerceAtLeast(0L)
        val updated = cur.copy(
            totalPlaybackMs = cur.totalPlaybackMs + deltaMs.coerceAtLeast(0L),
            weekPlaybackMs = nextWeekMs,
            weekStartEpochDay = nextWeekStart,
            tracksPlayed = cur.tracksPlayed + if (trackStarted) 1 else 0,
        )
        _profiles.value = _profiles.value.map { if (it.id == updated.id) updated else it }
        _activeProfile.value = updated
        saveToDisk()
    }

    @Synchronized
    override fun mergeListeningStats(totalMs: Long, weekMs: Long, weekStartDay: Long, tracksPlayed: Int) {
        val cur = _activeProfile.value
        val sameOrNewerWeek = weekStartDay >= cur.weekStartEpochDay
        val updated = cur.copy(
            totalPlaybackMs = maxOf(cur.totalPlaybackMs, totalMs),
            weekPlaybackMs = if (weekStartDay > cur.weekStartEpochDay) weekMs else if (sameOrNewerWeek) maxOf(cur.weekPlaybackMs, weekMs) else cur.weekPlaybackMs,
            weekStartEpochDay = maxOf(cur.weekStartEpochDay, weekStartDay),
            tracksPlayed = maxOf(cur.tracksPlayed, tracksPlayed),
        )
        if (updated == cur) return
        _profiles.value = _profiles.value.map { if (it.id == updated.id) updated else it }
        _activeProfile.value = updated
        saveToDisk()
    }

    @Synchronized
    override fun deleteProfile(profileId: String) {
        if (profileId == "main" || _profiles.value.size <= 1) return
        val remaining = _profiles.value.filterNot { it.id == profileId }
        _profiles.value = remaining
        if (_activeProfile.value.id == profileId) {
            _activeProfile.value = remaining.first()
        }
        saveToDisk()
    }

    @Synchronized
    override fun toggleFollowArtist(artist: FollowedArtist): Boolean {
        val exists = _followedArtists.value.any { it.name.equals(artist.name, ignoreCase = true) }
        val following = if (exists) {
            _followedArtists.value = _followedArtists.value.filterNot { it.name.equals(artist.name, ignoreCase = true) }
            false
        } else {
            _followedArtists.value = listOf(artist) + _followedArtists.value
            true
        }
        saveToDisk()
        return following
    }

    override fun isFollowing(artistName: String): Boolean =
        _followedArtists.value.any { it.name.equals(artistName.trim(), ignoreCase = true) }

    @Synchronized
    override fun mergeFollowedArtists(remote: List<FollowedArtist>) {
        if (remote.isEmpty()) return
        val map = LinkedHashMap<String, FollowedArtist>()
        _followedArtists.value.forEach { map[it.name.lowercase()] = it }
        remote.forEach { r ->
            val key = r.name.lowercase()
            val prev = map[key]
            map[key] = if (prev != null && prev.imageUrl.isNotBlank() && r.imageUrl.isBlank()) prev else r
        }
        _followedArtists.value = map.values.toList()
        saveToDisk()
    }

    @Synchronized
    override fun mergeRemoteProfiles(remote: List<UserProfile>) {
        if (remote.isEmpty()) return
        val map = LinkedHashMap<String, UserProfile>()
        _profiles.value.forEach { map[it.id] = it }
        remote.forEach { r ->
            val prev = map[r.id]
            map[r.id] = if (prev != null) {
                prev.copy(
                    name = r.name.ifBlank { prev.name },
                    avatarIndex = r.avatarIndex,
                    customPhotoBase64 = r.customPhotoBase64 ?: prev.customPhotoBase64,
                )
            } else {
                r
            }
        }
        _profiles.value = map.values.toList()
        map[_activeProfile.value.id]?.let { _activeProfile.value = it }
        saveToDisk()
    }

    /**
     * Reads AuraBox Desktop's shared user profile (name + avatar index 0..47 + optional custom photo)
     * if AuraBox is installed on the same Mac so both apps stay seamlessly linked.
     */
    private fun importFromAuraBoxIfPresent(): List<UserProfile> = runCatching {
        val prefsCls = Class.forName("java.util.prefs.Preferences")
        val root = prefsCls.getMethod("userRoot").invoke(null)
        val boxPrefs = prefsCls.getMethod("node", String::class.java).invoke(root, "no/aura/box")
        val rawProfiles = prefsCls.getMethod("get", String::class.java, String::class.java)
            .invoke(boxPrefs, "local_profiles", null) as? String ?: return@runCatching emptyList()
        val arr = JSONArray(rawProfiles)
        val out = mutableListOf<UserProfile>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
            val name = obj.optString("name").ifBlank { "Hovedprofil" }
            val avatar = obj.optInt("avatar", 0).coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1)
            out.add(UserProfile(id = id, name = name, avatarIndex = avatar, isKids = obj.optBoolean("child", false)))
        }
        out
    }.getOrDefault(emptyList())

    private fun syncBackToAuraBoxPrefs(profile: UserProfile) {
        runCatching {
            val prefsCls = Class.forName("java.util.prefs.Preferences")
            val root = prefsCls.getMethod("userRoot").invoke(null)
            val sharedNode = prefsCls.getMethod("node", String::class.java).invoke(root, "no/aura/shared/profile")
            val putStr = prefsCls.getMethod("put", String::class.java, String::class.java)
            putStr.invoke(sharedNode, "active_id", profile.id)
            putStr.invoke(sharedNode, "active_name", profile.name)
            prefsCls.getMethod("putInt", String::class.java, Int::class.javaPrimitiveType)
                .invoke(sharedNode, "active_avatar", profile.avatarIndex)
            prefsCls.getMethod("flush").invoke(sharedNode)
        }
    }

    private fun loadFromDiskOrAuraBox(): LoadedData {
        if (file.isFile) {
            runCatching {
                val root = JSONObject(file.readText(Charsets.UTF_8))
                val activeId = root.optString("activeId", "main")
                val profArr = root.optJSONArray("profiles") ?: JSONArray()
                val profiles = mutableListOf<UserProfile>()
                for (i in 0 until profArr.length()) {
                    val obj = profArr.optJSONObject(i) ?: continue
                    val id = obj.optString("id").takeIf { it.isNotBlank() } ?: continue
                    val qualityName = obj.optString("preferredQuality", PreferredAudioQuality.LOSSLESS.name)
                    val quality = PreferredAudioQuality.entries.firstOrNull { it.name == qualityName }
                        ?: PreferredAudioQuality.LOSSLESS
                    profiles.add(
                        UserProfile(
                            id = id,
                            name = obj.optString("name", "Main Profile"),
                            avatarIndex = obj.optInt("avatarIndex", 0).coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1),
                            customPhotoBase64 = obj.optString("customPhotoBase64", "").ifBlank { null },
                            isKids = obj.optBoolean("isKids", false),
                            preferredQuality = quality,
                            screensaverIdleMinutes = obj.optInt("screensaverIdleMinutes", 0),
                            screensaverMode = obj.optString("screensaverMode", "random").ifBlank { "random" },
                            selectedScreensaverId = obj.optString("selectedScreensaverId", "sunset_train").ifBlank { "sunset_train" },
                            totalPlaybackMs = obj.optLong("totalPlaybackMs", 0L),
                            weekPlaybackMs = obj.optLong("weekPlaybackMs", 0L),
                            weekStartEpochDay = obj.optLong("weekStartEpochDay", 0L),
                            tracksPlayed = obj.optInt("tracksPlayed", 0),
                        )
                    )
                }
                val folArr = root.optJSONArray("followedArtists") ?: JSONArray()
                val followed = mutableListOf<FollowedArtist>()
                for (i in 0 until folArr.length()) {
                    val obj = folArr.optJSONObject(i) ?: continue
                    val name = obj.optString("name").takeIf { it.isNotBlank() } ?: continue
                    followed.add(
                        FollowedArtist(
                            name = name,
                            imageUrl = obj.optString("imageUrl", ""),
                            artistId = obj.optString("artistId", ""),
                        )
                    )
                }
                if (profiles.isNotEmpty()) {
                    val savedLang = root.optString("language", "en").ifBlank { "en" }
                    val savedOnboarded = if (root.has("onboardingCompleted")) root.optBoolean("onboardingCompleted", true) else true
                    return LoadedData(activeId, profiles, followed.ifEmpty { defaultFollowedArtists() }, savedLang, savedOnboarded)
                }
            }
        }
        val boxProfiles = importFromAuraBoxIfPresent()
        val initialProfiles = if (boxProfiles.isNotEmpty()) boxProfiles else defaultProfiles()
        return LoadedData(initialProfiles.first().id, initialProfiles, defaultFollowedArtists(), language = "en", onboardingCompleted = false)
    }

    private fun saveToDisk() {
        runCatching {
            file.parentFile?.mkdirs()
            val root = JSONObject().apply {
                put("activeId", _activeProfile.value.id)
                put("language", _appLanguage.value)
                put("onboardingCompleted", _onboardingCompleted.value)
                put(
                    "profiles",
                    JSONArray().apply {
                        _profiles.value.forEach { p ->
                            put(
                                JSONObject().apply {
                                    put("id", p.id)
                                    put("name", p.name)
                                    put("avatarIndex", p.avatarIndex)
                                    put("customPhotoBase64", p.customPhotoBase64 ?: "")
                                    put("isKids", p.isKids)
                                    put("preferredQuality", p.preferredQuality.name)
                                    put("screensaverIdleMinutes", p.screensaverIdleMinutes)
                                    put("screensaverMode", p.screensaverMode)
                                    put("selectedScreensaverId", p.selectedScreensaverId)
                                    put("totalPlaybackMs", p.totalPlaybackMs)
                                    put("weekPlaybackMs", p.weekPlaybackMs)
                                    put("weekStartEpochDay", p.weekStartEpochDay)
                                    put("tracksPlayed", p.tracksPlayed)
                                }
                            )
                        }
                    }
                )
                put(
                    "followedArtists",
                    JSONArray().apply {
                        _followedArtists.value.forEach { a ->
                            put(
                                JSONObject().apply {
                                    put("name", a.name)
                                    put("imageUrl", a.imageUrl)
                                    put("artistId", a.artistId)
                                }
                            )
                        }
                    }
                )
            }
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(root.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
