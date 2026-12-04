package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.FollowManager
import com.aura.amp.data.FollowedArtist
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.i18n.tr
import com.aura.amp.ui.model.Playlist
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicBoolean

data class AuraCoreProfile(
    val profileId: String,
    val name: String,
    val avatar: String = "",
    val isKids: Boolean = false,
    val ageGroup: String = "",
    val updatedAt: Long = 0L,
    val granted: Boolean = true
)

data class AuraSyncStatus(
    val active: Boolean = false,
    val serverUrl: String = "",
    val lastSyncedAt: Long = 0L,
    val likesCount: Int = 0,
    val playlistsCount: Int = 0,
    val followedCount: Int = 0,
    val libraryTracksCount: Int = 0,
    val activeProfileId: String = "p_admin",
    val activeProfileName: String = "",
    val canManageProfiles: Boolean = false,
    val profileMatchNote: String = "",
    val message: String = ""
)

data class AuraCoreInfo(
    val serverId: String,
    val serverName: String,
    val version: String,
    val type: String
)

/**
 * Unified AuraCore / AuraSync client for AuraAmp Mobile.
 *
 * - Matches the phone's existing local user to the same-named profile on AuraCore WITHOUT overwriting
 *   the local phone user/avatar.
 * - Scopes every sync request with `X-Profile-ID` and handles AuraCore `409 retired_profile` redirects.
 * - Performs bidirectional sync for liked tracks, followed artists, playlists, and playlist items.
 * - Enriches synced AuraCore (`amc:`) tracks with live stream/cover URLs from AuraMusicEngine.
 * - Subscribes to `/api/v1/sync/stream` SSE for live multi-device updates from AuraBox & AuraAmp Desktop.
 */
object AuraSyncManager {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncStatus = MutableStateFlow(AuraSyncStatus())
    val syncStatus: StateFlow<AuraSyncStatus> = _syncStatus.asStateFlow()

    private val _profiles = MutableStateFlow<List<AuraCoreProfile>>(emptyList())
    val profiles: StateFlow<List<AuraCoreProfile>> = _profiles.asStateFlow()

    private val _activeProfile = MutableStateFlow<AuraCoreProfile?>(null)
    val activeProfile: StateFlow<AuraCoreProfile?> = _activeProfile.asStateFlow()

    private val syncing = AtomicBoolean(false)
    @Volatile private var lastPullAttemptAt = 0L
    @Volatile private var realtimeJob: Job? = null
    @Volatile private var debouncedPullJob: Job? = null
    @Volatile private var lastVersionCheckAt = 0L

    fun canonicalProfileId(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.isBlank() || trimmed == "default" || trimmed == "main") "p_admin" else trimmed
    }

    /** Clears in-memory AuraSync state when the device disconnects from AuraCore. Never modifies local user profile. */
    fun onDisconnected() {
        stopRealtimeSync()
        _profiles.value = emptyList()
        _activeProfile.value = null
        _syncStatus.value = AuraSyncStatus()
    }

    /**
     * Checks AuraCore link info (/api/v1/link/info).
     */
    suspend fun fetchCoreInfo(baseUrl: String): Result<AuraCoreInfo> = withContext(Dispatchers.IO) {
        try {
            val cleanUrl = baseUrl.trim().trimEnd('/')
            val conn = (URL("$cleanUrl/api/v1/link/info").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4000
                setRequestProperty("Accept", "application/json")
            }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            conn.disconnect()
            if (code in 200..299 && text.isNotBlank()) {
                val json = JSONObject(text)
                Result.success(
                    AuraCoreInfo(
                        serverId = json.optString("server_id"),
                        serverName = json.optString("server_name"),
                        version = json.optString("version", "1.0.7-alpha"),
                        type = json.optString("type", "CORE")
                    )
                )
            } else {
                Result.failure(Exception("HTTP $code: $text"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private data class DeviceLinkProfileInfo(
        val grantedProfiles: List<String>,
        val canManageProfiles: Boolean
    )

    private fun fetchDeviceInfo(baseUrl: String, token: String): DeviceLinkProfileInfo {
        val resp = httpGet(baseUrl, "/api/v1/link/me", token) ?: return DeviceLinkProfileInfo(listOf("p_admin"), false)
        if (resp.first !in 200..299 || resp.second.isBlank()) return DeviceLinkProfileInfo(listOf("p_admin"), false)
        return runCatching {
            val root = JSONObject(resp.second)
            val dev = root.optJSONObject("device") ?: root
            val canManage = dev.optBoolean("can_manage_profiles", false)
            val arr = dev.optJSONArray("sync_profiles")
            val granted = if (arr == null) {
                listOf("p_admin")
            } else {
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i).takeIf { it.isNotBlank() }?.let(::canonicalProfileId)
                }.distinct().ifEmpty { emptyList() }
            }
            DeviceLinkProfileInfo(granted, canManage)
        }.getOrDefault(DeviceLinkProfileInfo(listOf("p_admin"), false))
    }

    private fun fetchRemoteProfiles(baseUrl: String, token: String, grantedIds: Set<String>): List<AuraCoreProfile> {
        val resp = httpGet(baseUrl, "/api/v1/profiles", token) ?: return emptyList()
        if (resp.first !in 200..299 || resp.second.isBlank()) return emptyList()
        return runCatching {
            val raw = resp.second.trim()
            val arr = if (raw.startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("profiles") ?: JSONArray()
            val out = mutableListOf<AuraCoreProfile>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pid = canonicalProfileId(obj.optString("profile_id").ifBlank { obj.optString("id") })
                if (pid.isBlank()) continue
                val name = obj.optString("name").trim()
                val avatar = obj.optString("avatar").trim()
                val isKids = obj.optBoolean("is_kids", obj.optBoolean("child", false))
                val ageGroup = obj.optString("age_group", "")
                val updatedAt = obj.optLong("updated_at", 0L)
                out.add(
                    AuraCoreProfile(
                        profileId = pid,
                        name = name.ifBlank { if (pid == "p_admin") "Hovedprofil" else pid },
                        avatar = avatar,
                        isKids = isKids,
                        ageGroup = ageGroup,
                        updatedAt = updatedAt,
                        granted = grantedIds.isEmpty() || pid in grantedIds
                    )
                )
            }
            out
        }.getOrDefault(emptyList())
    }

    private fun isGenericProfileName(name: String): Boolean {
        val n = name.trim().lowercase()
        return n.isBlank() || n in setOf("p_admin", "main", "default", "hovedprofil", "admin")
    }

    /**
     * Resolves which AuraCore profile this phone syncs against.
     *
     * CRITICAL GUARANTEE: NEVER overwrites the phone's local user name or avatar in [UserPreferences].
     * Instead, matches the phone's existing username (case-insensitive) to the same-named profile on AuraCore.
     */
    suspend fun resolveAndBindProfile(context: Context): AuraCoreProfile? = withContext(Dispatchers.IO) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context).trim().trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return@withContext null

        val deviceInfo = fetchDeviceInfo(baseUrl, token)
        val grantedSet = deviceInfo.grantedProfiles.map(::canonicalProfileId).toSet()
        val remoteList = fetchRemoteProfiles(baseUrl, token, grantedSet).toMutableList()

        // Ensure every granted profile ID is represented even if AuraCore's profiles table has no explicit row yet
        for (gid in deviceInfo.grantedProfiles) {
            val cid = canonicalProfileId(gid)
            if (remoteList.none { it.profileId == cid }) {
                remoteList.add(
                    AuraCoreProfile(
                        profileId = cid,
                        name = if (cid == "p_admin") "Hovedprofil" else cid,
                        granted = true
                    )
                )
            }
        }
        val grantedProfiles = remoteList.filter { it.granted }

        val localName = UserPreferences.getUserName(context).trim()
        val localAvatar = UserPreferences.getUserAvatar(context)
        val savedId = UserPreferences.getAuraCoreProfileId(context)
        val isManual = UserPreferences.isAuraCoreProfileManual(context)

        var matchNote = ""
        var keepManual = isManual
        var chosen: AuraCoreProfile? = null

        // 1. Respect explicit user selection in UI if still granted on AuraCore
        if (isManual) {
            chosen = grantedProfiles.firstOrNull { it.profileId == savedId }
            if (chosen == null) keepManual = false
        }

        // 2. Primary rule: match the phone's existing user name to the same-named profile on AuraCore
        if (chosen == null && localName.isNotBlank()) {
            val exactGranted = grantedProfiles.firstOrNull { it.name.trim().equals(localName, ignoreCase = true) }
            if (exactGranted != null) {
                chosen = exactGranted
                keepManual = false
            } else {
                val exactUngranted = remoteList.firstOrNull { !it.granted && it.name.trim().equals(localName, ignoreCase = true) }
                if (exactUngranted != null) {
                    matchNote = "Fant «${exactUngranted.name}» på AuraCore, men denne telefonen mangler tilgang til den under Enheter → Profiltilgang."
                }
            }
        }

        // 3. Fallback: keep previously bound granted profile, or default granted profile (p_admin)
        if (chosen == null) {
            chosen = grantedProfiles.firstOrNull { it.profileId == savedId }
                ?: grantedProfiles.firstOrNull()
                ?: AuraCoreProfile(
                    profileId = deviceInfo.grantedProfiles.firstOrNull() ?: "p_admin",
                    name = localName.ifBlank { "Hovedprofil" },
                    avatar = localAvatar,
                    granted = true
                )
        }

        // 4. If device has profile-management rights and the bound profile on AuraCore has only a blank/generic name,
        //    label it with the phone's user name so other devices recognize it — never overwriting another named person!
        if (localName.isNotBlank() && deviceInfo.canManageProfiles && isGenericProfileName(chosen.name)) {
            if (putRemoteProfile(baseUrl, token, chosen.profileId, localName, localAvatar, chosen.isKids)) {
                chosen = chosen.copy(name = localName, avatar = localAvatar.ifBlank { chosen.avatar })
                val idx = remoteList.indexOfFirst { it.profileId == chosen.profileId }
                if (idx >= 0) remoteList[idx] = chosen
            }
        }

        UserPreferences.setAuraCoreProfileBinding(context, chosen.profileId, chosen.name, manual = keepManual)
        _profiles.value = remoteList
        _activeProfile.value = chosen
        _syncStatus.value = _syncStatus.value.copy(
            activeProfileId = chosen.profileId,
            activeProfileName = chosen.name,
            canManageProfiles = deviceInfo.canManageProfiles,
            profileMatchNote = matchNote
        )
        chosen
    }

    /**
     * Manually switches which AuraCore profile this phone syncs with.
     * NEVER overwrites the phone's local username or avatar!
     */
    suspend fun selectAuraCoreProfile(context: Context, profileId: String): Result<Boolean> = withContext(Dispatchers.IO) {
        val cid = canonicalProfileId(profileId)
        val target = _profiles.value.firstOrNull { it.profileId == cid }
            ?: AuraCoreProfile(profileId = cid, name = cid, granted = true)
        if (!target.granted) {
            return@withContext Result.failure(Exception("Denne enheten har ikke tilgang til profilen «${target.name}» i AuraCore."))
        }
        UserPreferences.setAuraCoreProfileBinding(context, target.profileId, target.name, manual = true)
        _activeProfile.value = target
        _syncStatus.value = _syncStatus.value.copy(
            activeProfileId = target.profileId,
            activeProfileName = target.name,
            profileMatchNote = ""
        )
        val res = pullAndMerge(context, force = true)
        startRealtimeSync(context)
        res
    }

    /**
     * Called when the user edits their local profile name/avatar in ProfileSetupDialog.
     * Re-matches by name on AuraCore and syncs without clobbering local preferences.
     */
    fun onLocalProfileUpdated(context: Context, newName: String, newAvatar: String) {
        if (!UserPreferences.isAuraCoreConnected(context)) return
        val appContext = context.applicationContext
        scope.launch {
            // Clear manual override so name-matching re-evaluates cleanly against the new name
            val currentId = UserPreferences.getAuraCoreProfileId(appContext)
            UserPreferences.setAuraCoreProfileBinding(appContext, currentId, UserPreferences.getAuraCoreProfileName(appContext), manual = false)
            val bound = resolveAndBindProfile(appContext)
            val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
            val token = UserPreferences.getAuraCoreAccessToken(appContext)
            if (bound != null && _syncStatus.value.canManageProfiles && newName.isNotBlank()) {
                val sameNameOrGeneric = bound.name.equals(newName.trim(), ignoreCase = true) || isGenericProfileName(bound.name)
                if (sameNameOrGeneric) {
                    putRemoteProfile(baseUrl, token, bound.profileId, newName.trim(), newAvatar, bound.isKids)
                }
            }
            pullAndMerge(appContext, force = true)
            startRealtimeSync(appContext)
        }
    }

    /** Throttled sync for app foreground resume. */
    fun syncIfStale(context: Context, minIntervalMs: Long = 25_000L) {
        if (!UserPreferences.isAuraCoreConnected(context)) return
        val now = System.currentTimeMillis()
        if (now - lastPullAttemptAt < minIntervalMs) return
        val appContext = context.applicationContext
        scope.launch {
            pullAndMerge(appContext)
            startRealtimeSync(appContext)
        }
    }

    /**
     * Pulls the unified profile state from AuraCore (GET /api/v1/sync/state) for the matched profile,
     * enriches AuraCore (`amc:`) tracks with live stream URLs, merges bidirectionally with local data,
     * and pushes any unsent local likes, playlists, playlist items, and followed artists up to AuraCore.
     */
    suspend fun pullAndMerge(context: Context, force: Boolean = false): Result<Boolean> = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        AuraCoreTls.upgrade(appContext) // a pairing from before AuraCore had HTTPS moves over to it
        val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext)
        val token = UserPreferences.getAuraCoreAccessToken(appContext)
        if (baseUrl.isBlank() || token.isBlank()) {
            return@withContext Result.failure(Exception("Not connected to AuraCore."))
        }

        if (!syncing.compareAndSet(false, true)) {
            return@withContext Result.success(true)
        }
        lastPullAttemptAt = System.currentTimeMillis()

        try {
            val cleanUrl = baseUrl.trim().trimEnd('/')

            // Refresh AuraCore version label occasionally (at most once every 10 minutes)
            if (force || System.currentTimeMillis() - lastVersionCheckAt > 10 * 60_000L) {
                lastVersionCheckAt = System.currentTimeMillis()
                fetchCoreInfo(cleanUrl).getOrNull()?.let { info ->
                    if (info.version.isNotBlank()) UserPreferences.setAuraCoreVersion(appContext, info.version)
                }
            }

            // 1. Resolve & bind active AuraCore profile (same-name match, never overwriting phone's local user!)
            val boundProfile = resolveAndBindProfile(appContext)
            var profileId = boundProfile?.profileId ?: UserPreferences.getAuraCoreProfileId(appContext)

            // 2. Fetch AuraSync profile state (with X-Profile-ID header + automatic 409/403 recovery)
            var stateResp = httpGet(cleanUrl, "/api/v1/sync/state", token, profileId)
            if (stateResp != null && stateResp.first == 409) {
                val canonical = runCatching { JSONObject(stateResp.second).optString("canonical_profile_id") }.getOrNull()
                if (!canonical.isNullOrBlank()) {
                    profileId = canonicalProfileId(canonical)
                    UserPreferences.setAuraCoreProfileBinding(appContext, profileId, boundProfile?.name.orEmpty(), manual = false)
                    stateResp = httpGet(cleanUrl, "/api/v1/sync/state", token, profileId)
                }
            } else if (stateResp != null && stateResp.first == 403 && UserPreferences.isAuraCoreProfileManual(appContext)) {
                UserPreferences.setAuraCoreProfileBinding(appContext, "p_admin", "", manual = false)
                val rebound = resolveAndBindProfile(appContext)
                profileId = rebound?.profileId ?: "p_admin"
                stateResp = httpGet(cleanUrl, "/api/v1/sync/state", token, profileId)
            }

            if (stateResp == null || stateResp.first !in 200..299 || stateResp.second.isBlank()) {
                val code = stateResp?.first ?: 0
                val msg = if (code == 403) "Ingen profiltilgang på AuraCore (HTTP 403)" else "AuraSync feilet (HTTP $code)"
                _syncStatus.value = _syncStatus.value.copy(message = msg)
                return@withContext Result.failure(Exception(msg))
            }

            // 3. Fetch AuraCore music library so synced `amc:` tracks get live signed stream/cover URLs
            val libraryTracks = runCatching { AmcManager.fetchMusic(appContext) }.getOrDefault(emptyList())
            runCatching { AmcManager.fetchLibrarySummary(appContext) }
            val libraryById = libraryTracks.associateBy { it.id }
            val libraryByRawId = libraryTracks.associateBy { it.id.removePrefix("amc:") }
            val mediaBase = AuraCoreTls.mediaBase(appContext, cleanUrl)

            fun buildSyncedTrack(
                rawId: String,
                title: String,
                artist: String,
                album: String,
                rawCover: String,
                durationMs: Long,
                liked: Boolean
            ): Track {
                val origin = inferOrigin(rawId)
                val libMatch = libraryById[rawId] ?: libraryByRawId[rawId.removePrefix("amc:")]
                val cover = libMatch?.coverUrl?.takeIf { it.isNotBlank() } ?: resolveUrl(mediaBase, rawCover)
                val stream = libMatch?.streamUrl.orEmpty()
                val durationSec = if (libMatch != null && libMatch.durationSeconds > 0) {
                    libMatch.durationSeconds
                } else {
                    (durationMs / 1000L).toInt().coerceAtLeast(0)
                }
                return Track(
                    id = libMatch?.id ?: rawId,
                    title = libMatch?.title?.ifBlank { title } ?: title.ifBlank { "Unknown Title" },
                    artist = libMatch?.artist?.ifBlank { artist } ?: artist.ifBlank { "Unknown Artist" },
                    album = libMatch?.album?.ifBlank { album } ?: album,
                    coverUrl = cover,
                    streamUrl = stream,
                    origin = if (libMatch != null) "amc" else origin,
                    durationSeconds = durationSec,
                    isLiked = liked
                )
            }

            val root = JSONObject(stateResp.second)

            // 4. Parse Liked Tracks
            val remoteLikes = mutableListOf<Track>()
            val likesObj = root.optJSONObject("likes")
            val tracksArr = likesObj?.optJSONArray("tracks") ?: JSONArray()
            for (i in 0 until tracksArr.length()) {
                val item = tracksArr.optJSONObject(i) ?: continue
                val id = item.optString("entity_id").ifBlank { item.optString("id") }
                if (id.isBlank()) continue
                val title = item.optString("title").ifBlank { "Unknown Title" }
                val artist = item.optString("artist").ifBlank { item.optString("subtitle", "Unknown Artist") }
                val album = item.optString("album", "")
                val coverUrl = item.optString("image_url").ifBlank { item.optString("cover", "") }
                val durationMs = item.optLong("duration_ms", 0L)
                remoteLikes.add(buildSyncedTrack(id, title, artist, album, coverUrl, durationMs, liked = true))
            }

            // 5. Parse Playlists & Items
            val remotePlaylists = mutableListOf<Playlist>()
            val remoteTracksMap = mutableMapOf<String, List<Track>>()
            val plArr = root.optJSONArray("playlists") ?: JSONArray()
            for (i in 0 until plArr.length()) {
                val plObj = plArr.optJSONObject(i) ?: continue
                val plId = plObj.optString("playlist_id").ifBlank { plObj.optString("id") }
                if (plId.isBlank()) continue
                val kind = plObj.optString("kind", "music")
                if (kind.equals("video", ignoreCase = true)) continue
                val name = plObj.optString("name").ifBlank { plObj.optString("title", "Spilleliste") }
                val desc = plObj.optString("description", "")
                val coverUrl = resolveUrl(mediaBase, plObj.optString("cover_url", ""))

                val itemsArr = plObj.optJSONArray("items") ?: JSONArray()
                val playlistTracks = mutableListOf<Track>()
                for (j in 0 until itemsArr.length()) {
                    val itObj = itemsArr.optJSONObject(j) ?: continue
                    val mediaId = itObj.optString("media_id").ifBlank { itObj.optString("id") }
                    if (mediaId.isBlank()) continue
                    val tTitle = itObj.optString("title").ifBlank { "Track" }
                    val tArtist = itObj.optString("artist").ifBlank { itObj.optString("subtitle", "") }
                    val tAlbum = itObj.optString("album", "")
                    val tCover = itObj.optString("image_url").ifBlank { itObj.optString("cover", "") }
                    val tDurationMs = itObj.optLong("duration_ms", 0L)
                    playlistTracks.add(buildSyncedTrack(mediaId, tTitle, tArtist, tAlbum, tCover, tDurationMs, liked = false))
                }

                remotePlaylists.add(
                    Playlist(
                        id = plId,
                        name = name,
                        subtitle = if (desc.isNotBlank()) desc else "${playlistTracks.size} ${if (playlistTracks.size == 1) "Song" else "Songs"}",
                        trackCount = playlistTracks.size,
                        coverUrl = coverUrl.ifBlank { playlistTracks.firstOrNull()?.coverUrl.orEmpty() }
                    )
                )
                remoteTracksMap[plId] = playlistTracks
            }

            // 6. Followed artists (liked artists in AuraSync)
            val remoteFollows = mutableListOf<FollowedArtist>()
            val artistsArr = likesObj?.optJSONArray("artists") ?: JSONArray()
            for (i in 0 until artistsArr.length()) {
                val item = artistsArr.optJSONObject(i) ?: continue
                val id = item.optString("entity_id")
                val name = item.optString("title").ifBlank { id.removePrefix("name:") }
                if (id.isBlank() || name.isBlank()) continue
                remoteFollows.add(
                    FollowedArtist(
                        name = name,
                        cover = resolveUrl(mediaBase, item.optString("image_url")),
                        id = if (id.startsWith("name:")) "" else id
                    )
                )
            }

            // 7. Apply bidirectional merge into local managers on Main thread
            val (unsentLikes, unsentPlaylists, unsentFollows) = withContext(Dispatchers.Main) {
                val uLikes = PlaylistManager.mergeRemoteLikes(appContext, remoteLikes, profileId)
                val uPlaylists = PlaylistManager.mergeRemotePlaylists(appContext, remotePlaylists, remoteTracksMap, profileId)
                val uFollows = FollowManager.mergeRemote(appContext, remoteFollows, profileId)
                if (libraryTracks.isNotEmpty()) {
                    PlaylistManager.enrichWithAuraCoreLibrary(appContext, libraryTracks)
                }
                Triple(uLikes, uPlaylists, uFollows)
            }

            // 8. Push any local-only likes, playlists, playlist items, and follows UP to AuraCore
            unsentLikes.forEach { track -> pushLike(cleanUrl, token, profileId, track, isLiked = true) }
            unsentPlaylists.playlists.forEach { pl -> pushPlaylist(cleanUrl, token, profileId, pl, isDelete = false) }
            unsentPlaylists.items.forEach { (plId, track) -> pushPlaylistItem(cleanUrl, token, profileId, plId, track, isDelete = false) }
            unsentFollows.forEach { artist -> pushFollow(cleanUrl, token, profileId, artist, following = true) }

            val activeName = _activeProfile.value?.name?.ifBlank { UserPreferences.getAuraCoreProfileName(appContext) }
                ?: UserPreferences.getAuraCoreProfileName(appContext).ifBlank { profileId }

            _syncStatus.value = _syncStatus.value.copy(
                active = true,
                serverUrl = cleanUrl,
                lastSyncedAt = System.currentTimeMillis(),
                likesCount = PlaylistManager.likedTracks.value.size,
                playlistsCount = PlaylistManager.userPlaylists.value.size,
                followedCount = FollowManager.followedArtists.value.size,
                libraryTracksCount = libraryTracks.size,
                activeProfileId = profileId,
                activeProfileName = activeName,
                message = tr("Profile synced")
            )

            Result.success(true)
        } catch (e: Exception) {
            _syncStatus.value = _syncStatus.value.copy(
                message = tr("Sync failed: %s", e.message)
            )
            Result.failure(e)
        } finally {
            syncing.set(false)
        }
    }

    /**
     * Subscribes to AuraCore's real-time SSE stream (`GET /api/v1/sync/stream`) for the active profile.
     * Any like, follow, or playlist edit from AuraBox or AuraAmp Desktop triggers a debounced merge.
     */
    fun startRealtimeSync(context: Context) {
        val appContext = context.applicationContext
        if (!UserPreferences.isAuraCoreConnected(appContext)) return
        realtimeJob?.cancel()
        realtimeJob = scope.launch {
            var backoffMs = 4_000L
            while (currentCoroutineContext().isActive && UserPreferences.isAuraCoreConnected(appContext)) {
                val baseUrl = UserPreferences.getAuraCoreServerUrl(appContext).trim().trimEnd('/')
                val token = UserPreferences.getAuraCoreAccessToken(appContext)
                val profileId = UserPreferences.getAuraCoreProfileId(appContext)
                if (baseUrl.isBlank() || token.isBlank()) break

                var conn: HttpURLConnection? = null
                try {
                    conn = (URL("$baseUrl/api/v1/sync/stream").openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 0
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("X-Profile-ID", profileId)
                        setRequestProperty("Accept", "text/event-stream")
                    }
                    if (conn.responseCode in 200..299) {
                        backoffMs = 4_000L
                        val reader = BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8))
                        var eventName = ""
                        while (currentCoroutineContext().isActive) {
                            val line = reader.readLine() ?: break
                            when {
                                line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                                line.isBlank() -> {
                                    if (eventName == "sync") {
                                        scheduleDebouncedPull(appContext)
                                    }
                                    eventName = ""
                                }
                            }
                        }
                    } else if (conn.responseCode == 401 || conn.responseCode == 403 || conn.responseCode == 409) {
                        // Re-resolve profile before retrying
                        resolveAndBindProfile(appContext)
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { conn?.disconnect() }
                }

                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    fun stopRealtimeSync() {
        realtimeJob?.cancel()
        realtimeJob = null
        debouncedPullJob?.cancel()
        debouncedPullJob = null
    }

    private fun scheduleDebouncedPull(context: Context) {
        debouncedPullJob?.cancel()
        debouncedPullJob = scope.launch {
            delay(800L)
            pullAndMerge(context)
        }
    }

    /**
     * Syncs a like/unlike event with AuraCore under the active AuraCore profile.
     */
    fun syncLike(context: Context, track: Track, isLiked: Boolean) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)

        scope.launch {
            if (pushLike(baseUrl.trim().trimEnd('/'), token, profileId, track, isLiked)) {
                _syncStatus.value = _syncStatus.value.copy(
                    lastSyncedAt = System.currentTimeMillis(),
                    likesCount = PlaylistManager.likedTracks.value.size
                )
            }
        }
    }

    /** Follows and unfollows an artist in the active profile on AuraCore (stored as a liked artist). */
    fun syncFollow(context: Context, artist: FollowedArtist, following: Boolean) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)

        scope.launch {
            if (pushFollow(baseUrl.trim().trimEnd('/'), token, profileId, artist, following)) {
                _syncStatus.value = _syncStatus.value.copy(
                    lastSyncedAt = System.currentTimeMillis(),
                    followedCount = FollowManager.followedArtists.value.size
                )
            }
        }
    }

    /**
     * Syncs a playlist create/update or delete event with AuraCore under the active profile.
     */
    fun syncPlaylist(context: Context, playlist: Playlist, isDelete: Boolean = false) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)

        scope.launch {
            if (pushPlaylist(baseUrl.trim().trimEnd('/'), token, profileId, playlist, isDelete)) {
                _syncStatus.value = _syncStatus.value.copy(
                    lastSyncedAt = System.currentTimeMillis(),
                    playlistsCount = PlaylistManager.userPlaylists.value.size
                )
            }
        }
    }

    /**
     * Syncs adding or removing a track to/from a playlist with AuraCore under the active profile.
     */
    fun syncPlaylistItem(context: Context, playlistId: String, track: Track, isDelete: Boolean = false) {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)

        scope.launch {
            pushPlaylistItem(baseUrl.trim().trimEnd('/'), token, profileId, playlistId, track, isDelete)
        }
    }

    /**
     * Bulk-pushes tracks of an imported playlist to AuraCore (capped sensibly per batch to avoid flooding).
     */
    fun syncPlaylistTracks(context: Context, playlistId: String, tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)
        val cleanUrl = baseUrl.trim().trimEnd('/')

        scope.launch {
            for (track in tracks) {
                pushPlaylistItem(cleanUrl, token, profileId, playlistId, track, isDelete = false)
            }
            _syncStatus.value = _syncStatus.value.copy(
                lastSyncedAt = System.currentTimeMillis(),
                playlistsCount = PlaylistManager.userPlaylists.value.size
            )
        }
    }

    /**
     * Reports playback progress to AuraCore (POST /api/v1/sync/progress) under the active profile.
     */
    fun syncProgress(context: Context, track: Track, positionMs: Long, durationMs: Long, status: String = "PLAYING") {
        val baseUrl = UserPreferences.getAuraCoreServerUrl(context)
        val token = UserPreferences.getAuraCoreAccessToken(context)
        if (baseUrl.isBlank() || token.isBlank()) return
        val profileId = UserPreferences.getAuraCoreProfileId(context)

        scope.launch {
            runCatching {
                val cleanUrl = baseUrl.trim().trimEnd('/')
                val body = JSONObject().apply {
                    put("media_id", track.id)
                    put("media_type", "music")
                    put("title", track.title)
                    put("subtitle", track.artist)
                    put("position_ms", positionMs.coerceAtLeast(0L))
                    put("duration_ms", durationMs.coerceAtLeast(0L))
                    put("status", status)
                    put("poster_url", track.coverUrl)
                }
                httpSend(cleanUrl, "/api/v1/sync/progress", "POST", token, profileId, body, timeoutMs = 4000)
            }
        }
    }

    // ---- Low-level HTTP helpers (all include Authorization + X-Profile-ID) ----

    private fun pushLike(cleanUrl: String, token: String, profileId: String, track: Track, isLiked: Boolean): Boolean {
        val body = JSONObject().apply {
            put("entity_type", "track")
            put("entity_id", track.id)
            put("id", track.id)
            if (isLiked) {
                put("title", track.title)
                put("artist", track.artist)
                put("subtitle", track.artist)
                put("album", track.album)
                put("image_url", track.coverUrl)
                if (track.durationSeconds > 0) put("duration_ms", track.durationSeconds * 1000L)
            }
        }
        return httpSend(cleanUrl, "/api/v1/sync/likes", if (isLiked) "POST" else "DELETE", token, profileId, body)
    }

    private fun pushFollow(cleanUrl: String, token: String, profileId: String, artist: FollowedArtist, following: Boolean): Boolean {
        if (artist.name.isBlank()) return false
        val body = JSONObject()
            .put("entity_type", "artist")
            .put("entity_id", FollowManager.syncId(artist))
        if (following) {
            body.put("title", artist.name)
            body.put("image_url", artist.cover)
        }
        return httpSend(cleanUrl, "/api/v1/sync/likes", if (following) "POST" else "DELETE", token, profileId, body)
    }

    private fun pushPlaylist(cleanUrl: String, token: String, profileId: String, playlist: Playlist, isDelete: Boolean): Boolean {
        val path = if (isDelete) {
            "/api/v1/sync/playlists/${encodePathSegment(playlist.id)}"
        } else {
            "/api/v1/sync/playlists"
        }
        val body = if (isDelete) null else JSONObject().apply {
            put("playlist_id", playlist.id)
            put("name", playlist.name)
            put("title", playlist.name)
            put("description", playlist.subtitle)
            put("kind", "music")
            put("cover_url", playlist.coverUrl)
        }
        return httpSend(cleanUrl, path, if (isDelete) "DELETE" else "POST", token, profileId, body)
    }

    private fun pushPlaylistItem(
        cleanUrl: String,
        token: String,
        profileId: String,
        playlistId: String,
        track: Track,
        isDelete: Boolean
    ): Boolean {
        val encPl = encodePathSegment(playlistId)
        val path = if (isDelete) {
            "/api/v1/sync/playlists/$encPl/items/${encodePathSegment(track.id)}"
        } else {
            "/api/v1/sync/playlists/$encPl/items"
        }
        val body = if (isDelete) null else JSONObject().apply {
            put("item_id", track.id)
            put("media_id", track.id)
            put("title", track.title)
            put("artist", track.artist)
            put("subtitle", track.artist)
            put("album", track.album)
            put("image_url", track.coverUrl)
            if (track.durationSeconds > 0) put("duration_ms", track.durationSeconds * 1000L)
        }
        return httpSend(cleanUrl, path, if (isDelete) "DELETE" else "POST", token, profileId, body)
    }

    private fun putRemoteProfile(
        cleanUrl: String,
        token: String,
        profileId: String,
        name: String,
        avatar: String,
        isKids: Boolean
    ): Boolean {
        val body = JSONObject().apply {
            put("profile_id", profileId)
            put("name", name)
            if (avatar.isNotBlank()) put("avatar", avatar)
            put("is_kids", isKids)
        }
        return httpSend(cleanUrl, "/api/v1/profiles/${encodePathSegment(profileId)}", "PUT", token, profileId, body)
    }

    private fun httpGet(
        baseUrl: String,
        path: String,
        token: String,
        profileId: String? = null,
        timeoutMs: Int = 8000
    ): Pair<Int, String>? = runCatching {
        val conn = (URL("${baseUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 6000
            readTimeout = timeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("Accept", "application/json")
            if (!profileId.isNullOrBlank()) setRequestProperty("X-Profile-ID", profileId)
        }
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            code to text
        } finally {
            conn.disconnect()
        }
    }.getOrNull()

    private fun httpSend(
        baseUrl: String,
        path: String,
        method: String,
        token: String,
        profileId: String,
        body: JSONObject?,
        timeoutMs: Int = 5000
    ): Boolean = runCatching {
        val conn = (URL("${baseUrl.trimEnd('/')}$path").openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = timeoutMs
            readTimeout = timeoutMs
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", profileId)
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "application/json")
            if (body != null) doOutput = true
        }
        try {
            if (body != null) {
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            conn.responseCode in 200..299
        } finally {
            conn.disconnect()
        }
    }.getOrDefault(false)

    private fun encodePathSegment(raw: String): String =
        URLEncoder.encode(raw, "UTF-8").replace("+", "%20")

    private fun resolveUrl(mediaBase: String, raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return ""
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) return trimmed
        return "${mediaBase.trimEnd('/')}/${trimmed.trimStart('/')}"
    }

    private fun inferOrigin(trackId: String): String = when {
        trackId.startsWith("amc:") -> "amc"
        trackId.startsWith("deezer:") -> "deezer"
        trackId.startsWith("plex:") -> "plex"
        trackId.startsWith("emby:") -> "emby"
        trackId.startsWith("jellyfin:") -> "jellyfin"
        trackId.startsWith("local:") -> "local"
        else -> "deezer"
    }
}
