package no.aura.corelink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import no.aura.compat.URI
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.connect.storage.SecureStorage
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.MediaResponse
import no.aura.os.v2.mediaserver.ServerAddress
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal typealias CoreJson = Map<String, Any?>

internal data class CoreServer(val id: String, val name: String, val address: String)

internal sealed interface CoreResult {
    data class Ok(val data: CoreJson) : CoreResult
    data class Error(val status: Int, val description: String) : CoreResult
}

internal interface CoreEventStream {
    suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int
}

/** The authenticated AuraGuard connection and its local signed-media relay. */
internal interface CoreGuardTransport {
    data class Peer(val serverId: String, val address: String, val fingerprint: String)

    suspend fun confirmCode(address: String, code: String): CoreJson? = null
    fun activeRoute(peer: Peer?): String? = null
    fun enabled(peer: Peer?): Boolean = true
    fun forget(peer: Peer) {}
    suspend fun enroll(peer: Peer, token: String, offer: CoreJson): Boolean = false

    suspend fun request(peer: Peer, token: String, method: String, path: String, headers: Map<String, String>, body: String?): MediaResponse
    suspend fun events(peer: Peer, token: String, path: String, onEvent: suspend (CoreJson) -> Unit): Int
    fun signedMediaUrl(peer: Peer, token: String, path: String): String?
}

internal fun parseCoreJson(text: String?): CoreJson? =
    text?.let { runCatching { jsonObjToMap(JSONObject(it)) }.getOrNull() }

private fun jsonObjToMap(obj: JSONObject): Map<String, Any?> {
    val out = linkedMapOf<String, Any?>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        out[k] = unwrapJsonValue(obj.opt(k))
    }
    return out
}

private fun jsonArrToList(arr: JSONArray): List<Any?> =
    (0 until arr.length()).map { idx -> unwrapJsonValue(arr.opt(idx)) }

private fun unwrapJsonValue(v: Any?): Any? = when (v) {
    null -> null
    is JSONObject -> jsonObjToMap(v)
    is JSONArray -> jsonArrToList(v)
    else -> if (v.toString() == "null" && v !is String) null else v
}

private fun String.encoded(): String = encodeToByteArray().joinToString("") { byte ->
    val c = byte.toInt() and 255
    if (c in 65..90 || c in 97..122 || c in 48..57 || c == 45 || c == 46 || c == 95 || c == 126)
        c.toChar().toString()
    else "%" + c.toString(16).uppercase().padStart(2, '0')
}

private val loopbackRelay = Regex("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/[a-f0-9]{48}")

internal class AuraCoreClient(
    private val http: MediaHttp,
    private val events: CoreEventStream,
    private val vault: SecureStorage,
    private val deviceId: () -> String,
    private val deviceName: String,
    private val deviceType: String,
    private val route: (String) -> String? = { null },
    /** Finds AuraCore servers on the home network, to follow this one when it gets a new address. */
    private val discover: suspend () -> List<CoreDiscovery> = { emptyList() },
    /** Registers a server key for a specific HTTPS address, or removes it when the key is null. */
    private val trust: ((String, String?) -> Unit)? = null,
    private val guardedHello: (suspend (token: String, fingerprint: String) -> String?)? = null,
    private val guardedTransport: CoreGuardTransport? = null,
    private val publishProfile: (no.aura.connect.pairing.SharedCoreProfile?) -> Unit = {},
) {
    /**
     * [address] is where calls go: AuraCore's encrypted port when it has one ([pin] set), else its plain address.
     * [plain] is the plain home-network address, which the Tailscale route and discovery know the server by.
     */
    internal class Pairing(val server: CoreServer, val address: ServerAddress, val token: String,
        val plain: ServerAddress = address, val pin: String? = null)
    val musicSession: Pairing? get() = pairing?.takeIf { protectedBase(it.address) != null }
    val serverFingerprint: String? get() = pairing?.pin
    val supportsServerFingerprint: Boolean get() = trust != null

    fun reloadPairing() {
        val previous = pairing
        val current = loadPairing()
        if (previous?.pin != null && previous.address != current?.address) trust?.invoke(previous.address.base, null)
        pairing = current
        updateSharedProfile(tailnetAddress)
        guardAutomation.reload()
    }

    private var pairing by mutableStateOf(loadPairing())

    init { updateSharedProfile() }

    internal val expectedTailnetTag get() = no.aura.connect.tailnet.TailnetDeviceType.fromCoreType(deviceType)?.tag

    internal val siblingDeviceId get() = deviceId()
    internal val hasPairing get() = pairing != null
    internal val usesSiblingNode get() = pairing?.let {
        vault.get("shared-tailnet." + it.server.id) == it.token
    } == true

    internal suspend fun sponsorSibling(app: no.aura.connect.pairing.AuraApp, id: String): no.aura.connect.pairing.SiblingRegistration? {
        val current = pairing ?: return null
        val pin = current.pin ?: return null
        val tag = expectedTailnetTag ?: return null
        if (!auraGuardActive) return null
        val response = request(current.address, "POST", "/link/apps", current.token, mapOf(
            "application" to app.application, "device_id" to id,
            "name" to if (app == no.aura.connect.pairing.AuraApp.Amp) "AuraAmp" else "AuraBox",
        ), forceGuard = true) as? CoreResult.Ok ?: return null
        val profile = no.aura.connect.pairing.SharedCoreProfile(current.server.id, current.address.base, pin, tailnetTag = tag)
        return no.aura.connect.pairing.SiblingRegistration.fromCore(profile, app, id, JsonOut.write(response.data))
    }

    internal suspend fun acceptSibling(grant: no.aura.connect.pairing.SiblingRegistration): Boolean {
        if (pairing != null || trust == null || guardedTransport == null) return false
        val profile = grant.profile
        if (!profile.isValid() || profile.tailnetTag != expectedTailnetTag || !validToken(grant.token)) return false
        val base = address(profile.address)?.takeIf { it.https } ?: return false
        val offer = parseCoreJson(grant.guardOffer.toString()) ?: return false
        val record = Pairing(CoreServer(profile.serverId, "AuraCore", base.base), base, grant.token, base, profile.fingerprint)
        if (!save(record)) return false
        trust.invoke(base.base, profile.fingerprint)
        vault.put("shared-tailnet." + profile.serverId, grant.token)
        pairing = record
        updateSharedProfile()
        guardAutomation.reload()
        enrollAuraGuard(offer)
        return true
    }

    private fun updateSharedProfile(tailnet: String? = null) {
        publishProfile(pairing?.let { current ->
            current.pin?.let { no.aura.connect.pairing.SharedCoreProfile(current.server.id, current.address.base, it, tailnet ?: vault.get("tailnet-url.${current.server.id}"), expectedTailnetTag) }
        })
    }
    private val guardAutomation by lazy {
        CoreGuardAutomation(vault, { pairing?.guardPeer() },
            { guardedTransport?.enabled(pairing?.guardPeer()) == true },
            { connectionSecurity() },
            { val current=pairing ?: return@CoreGuardAutomation CoreResult.Error(401,"Connect AuraCore first.")
                request(current.address,"POST","/link/auraguard/enroll",current.token,emptyMap(),direct=true) },
            { bundle -> enrollAuraGuard(bundle, refresh=false) },
            { enabled -> val current=pairing ?: return@CoreGuardAutomation CoreResult.Error(401,"Connect AuraCore first.")
                request(current.address,"PUT","/link/auraguard",current.token,mapOf("enabled" to enabled),forceGuard=true) },
            { manual -> if(manual) reloadPairing() })
    }
    val auraGuardEnabled get() = guardAutomation.wanted
    val auraGuardBusy get() = guardAutomation.busy
    val auraGuardError get() = guardAutomation.error
    suspend fun ensureAuraGuard(force: Boolean = false): CoreResult =
        if (!canEnrollAuraGuard) CoreResult.Error(503,"AuraGuard is unavailable on this device.") else guardAutomation.ensure(force)
    suspend fun setAuraGuardEnabled(enabled: Boolean) = guardAutomation.setEnabled(enabled)
    private var ordinaryRoute by mutableStateOf<String?>(null)
    val activeConnection: String? get() = if(auraGuardActive) guardedTransport?.activeRoute(pairing?.guardPeer()) else ordinaryRoute
    val localAddress: String? get() = pairing?.address?.base
    private var remoteAddress by mutableStateOf<String?>(null)
    val tailnetAddress: String? get() = remoteAddress ?: pairing?.let { vault.get("tailnet-url.${it.server.id}") }
    suspend fun connectionSecurity(): CoreResult {
        val current=pairing ?: return CoreResult.Error(401,"Connect AuraCore first.")
        val result=request(current.address,"GET","/link/auraguard",current.token,direct=true,forceGuard=true)
        if(result is CoreResult.Ok && pairing===current) {
            val url=tailnetDisplayUrl(result.data["tailscale_url"] as? String)
            if(url!=null) { vault.put("tailnet-url.${current.server.id}",url);remoteAddress=url;updateSharedProfile(url) }
        }
        return result
    }

    val server: CoreServer? get() = pairing?.server
    fun isOurDevice(id: Any?) = id == deviceId()

    private fun address(raw: String): ServerAddress? =
        (ServerAddress.parse(raw, lanHttpApproved = true) as? ServerAddress.Parse.Ok)?.address

    private fun loadPairing(): Pairing? {
        val data = parseCoreJson(vault.get("pairing")) ?: return null
        val base = address(data["address"] as? String ?: return null) ?: return null
        val token = (data["token"] as? String)?.takeIf(::validToken) ?: return null
        val id = (data["server_id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        val pin = (data["pin"] as? String)?.takeIf(::validPin)
        val plain = (data["plain_address"] as? String)?.let(::address) ?: base
        if (pin != null && (!base.https || trust == null)) return null
        if (pin != null) trust?.invoke(base.base, pin)
        return Pairing(CoreServer(id, (data["server_name"] as? String).orEmpty(), base.base), base, token, plain, pin)
    }

    private fun save(p: Pairing): Boolean {
        val record = JsonOut.obj("server_id" to p.server.id, "server_name" to p.server.name, "address" to p.address.base,
            "token" to p.token, "plain_address" to p.plain.base.takeIf { p.pin != null }, "pin" to p.pin)
        return runCatching { vault.put("pairing", record); vault.get("pairing") == record }.getOrDefault(false)
    }

    private fun validPin(pin: String) = pin.length == 44 && pin.endsWith("=") &&
        pin.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }

    /**
     * AuraCore's encrypted address on the home network, from its /link/info answer: same host, its HTTPS port, and the
     * key it holds. null when the server has no HTTPS, the address already is HTTPS, or this platform cannot pin.
     */
    private fun encryptedTwin(plain: ServerAddress, info: CoreJson): Pair<ServerAddress, String>? {
        if (trust == null || !plain.base.startsWith("http://")) return null
        val tls = info["tls"] as? Map<*, *> ?: return null
        val pin = (tls["pin"] as? String)?.takeIf(::validPin) ?: return null
        val port = (tls["port"] as? Number)?.toInt()?.takeIf { it in 1..65535 } ?: return null
        val host = if (':' in plain.host) "[${plain.host}]" else plain.host
        val twin = address("https://$host:$port") ?: return null
        return twin to pin
    }

    private fun validToken(token: String) = token.length in 16..256 && token.startsWith("ac_") &&
        token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    suspend fun pair(rawAddress: String, code: String, expectedServer: String? = null,
        expectedFingerprint: String? = null, replaceExisting: Boolean = false): CoreResult {
        if (!replaceExisting && guardedTransport?.enabled(pairing?.guardPeer()) == true) {
            return CoreResult.Error(426, "Denne tilkoblingen krever AuraGuard-paring.")
        }
        val plain = address(rawAddress) ?: return CoreResult.Error(0, "Skriv inn en gyldig AuraCore-adresse.")
        if (!Regex("[0-9]{6}").matches(code)) return CoreResult.Error(0, "Koden må ha seks sifre.")
        val previous = pairing
        val known = previous?.takeIf { !replaceExisting && (plain == it.address || plain == it.plain) }
        val confirmed = expectedFingerprint?.takeIf { it.isNotBlank() }
        if (confirmed != null && !validPin(confirmed)) return CoreResult.Error(400, "Kontroller AuraCores nøkkel i AuraCore-panelet.")

        val verified = if (confirmed == null && known?.pin == null && trust != null && guardedTransport != null) {
            guardedTransport.confirmCode(plain.base, code)
                ?: return CoreResult.Error(403, "Koden kunne ikke bekreftes. Lag en ny sekssifret kode i AuraCore og prøv igjen.")
        } else null
        val verifiedBase = verified?.let { address(it["address"] as? String ?: "") }
        val verifiedPin = verified?.get("pin") as? String
        if (verified != null && (verifiedBase?.https != true || verifiedPin == null || !validPin(verifiedPin) || (verified["server_id"] as? String).isNullOrBlank()))
            return CoreResult.Error(403,"AuraCore kunne ikke bekreftes.")
        var base = verifiedBase ?: plain
        var pin = verifiedPin ?: if (plain.https && trust != null) confirmed ?: known?.pin else null
        if (!base.https && protectedBase(base) == null) {
            if (trust == null) return secureConnectionRequired()
            // Unauthenticated discovery only supplies the port. The key must come from the trusted panel or a paired device.
            val discovery = request(plain, "GET", "/link/info")
            if (discovery !is CoreResult.Ok) return discovery
            val twin = encryptedTwin(plain, discovery.data) ?: return secureConnectionRequired()
            pin = confirmed ?: known?.pin ?: return CoreResult.Error(428, "Skann QR-koden eller bruk en ny sekssifret kode med oppdatert AuraCore.")
            if (pin != twin.second) return fingerprintChanged()
            base = twin.first
        }

        if (replaceExisting && pin == null) return secureConnectionRequired()
        if (known?.pin != null && pin != null && known.pin != pin) return fingerprintChanged()
        if (pin != null) trust?.invoke(base.base, pin)
        var saved = false
        try {
            val info = request(base, "GET", "/link/info")
            if (info !is CoreResult.Ok) return info
            val id = coreServerId(info.data) ?: return CoreResult.Error(0, "Adressen svarte ikke som en kompatibel AuraCore-server.")
            if (expectedServer != null && expectedServer != id || verified != null && verified["server_id"] != id || known != null && known.server.id != id) {
                return CoreResult.Error(409, "AuraCore-serveren samsvarer ikke.")
            }
            val name = (info.data["server_name"] as? String)?.takeIf { it.isNotBlank() } ?: "AuraCore"
            val claim = request(base, "POST", "/link/claim", body = mapOf(
                "application" to "aurabox", "code" to code, "device_id" to deviceId(), "name" to deviceName, "type" to deviceType))
            if (claim !is CoreResult.Ok) return claim
            val token = (claim.data["token"] as? String)?.takeIf(::validToken)
            val claimServer = claim.data["server"] as? Map<*, *>
            if (token == null || claimServer?.get("server_id") != id || claimServer["type"] != "CORE")
                return CoreResult.Error(0, "AuraCore returnerte en ugyldig paringsbekreftelse.")
            val next = Pairing(CoreServer(id, name, base.base), base, token, known?.plain ?: plain, pin)
            val check = request(base, "GET", "/link/me", token, pairingCheck = true)
            if (check !is CoreResult.Ok) return check
            if (!save(next)) return CoreResult.Error(0, "Kunne ikke lagre AuraCore-tilkoblingen.")
            saved = true
            pairing = next
            updateSharedProfile()
            guardAutomation.reload()
            if (previous?.pin != null && previous.address != base) trust?.invoke(previous.address.base, null)
            return check
        } finally {
            if (!saved && pin != null && (previous?.address != base || previous.pin != pin)) {
                trust?.invoke(base.base, previous?.pin?.takeIf { previous.address == base })
            }
        }
    }

    private fun coreServerId(data: CoreJson): String? = (data["server_id"] as? String)?.takeIf {
        it.isNotBlank() && data["type"] == "CORE" && (data["api"] as? Number)?.toInt() == 1
    }

    private fun fingerprintChanged() = CoreResult.Error(409, "AuraCores nøkkel samsvarer ikke. Kontroller nøkkelen i AuraCore-panelet.")

    private fun secureConnectionRequired() =
        CoreResult.Error(426, "AuraCore krever HTTPS eller en aktiv Tailscale-tilkobling. Par på nytt med en sikker adresse.")

    fun forget(): Boolean {
        if (!runCatching { vault.remove("pairing"); vault.get("pairing") == null }.getOrDefault(false)) return false
        val previous = pairing
        pairing = null
        updateSharedProfile()
        previous?.guardPeer()?.let { guardedTransport?.forget(it) }
        if (previous?.pin != null) trust?.invoke(previous.address.base, null)
        return true
    }

    suspend fun disconnect(): Pair<Boolean, Boolean> {
        val current = pairing ?: return forget() to true
        val result = authenticated("DELETE", "/link/me")
        if (pairing !== current) return false to false
        val removed = result is CoreResult.Ok || result is CoreResult.Error && result.status == 401
        return forget() to removed
    }

    val canEnrollAuraGuard: Boolean
        get() = pairing?.guardPeer() != null && guardedTransport != null

    val auraGuardActive: Boolean
        get() = auraGuardEnabled && guardAutomation.registered

    suspend fun enrollAuraGuard(offer: CoreJson, refresh: Boolean = true): Boolean {
        val current = pairing ?: return false
        val peer = current.guardPeer() ?: return false
        if (guardedTransport?.enroll(peer, current.token, offer) != true || pairing !== current) return false
        if (refresh) reloadPairing()
        return true
    }

    suspend fun createDeviceInvite() = authenticated("POST", "/link/invite")
    /** Built-in Tailscale: AuraCore's tailnet address and a one-time device key (needs AuraCore's Tailscale OAuth client). */
    private val tailnetJoinLock=Mutex()
    private var lastJoin: Triple<Pairing,TimeSource.Monotonic.ValueTimeMark,CoreResult>?=null
    suspend fun tailnetJoin(): CoreResult = tailnetJoinLock.withLock {
        val current=pairing ?: return@withLock CoreResult.Error(401,"Connect AuraCore first.")
        lastJoin?.takeIf {it.first===current && it.second.elapsedNow() < (if(it.third is CoreResult.Ok || (it.third as? CoreResult.Error)?.status==429) 120.seconds else 5.seconds)}?.let {return@withLock it.third}
        val result=authenticated("POST", "/tailnet/join")
        if(pairing===current) lastJoin=Triple(current,TimeSource.Monotonic.markNow(),result)
        result
    }

    suspend fun identity() = authenticated("GET", "/link/me")
    /** The household's other paired devices with their tailnet addresses (AuraConnect's `devices.list`). */
    suspend fun linkDevices() = authenticated("GET", "/link/devices")
    // Unified AuraConnect Hub API (/api/auraconnect/hello, /snapshot, /dispatch, /stream)
    val usesGuardedHello: Boolean get() = auraGuardEnabled && (guardedHello != null || guardedTransport?.enabled(pairing?.guardPeer()) == true)

    suspend fun connectHello(): CoreResult {
        if (auraGuardEnabled && guardedTransport?.enabled(pairing?.guardPeer()) == true) return authenticated("GET", "/api/auraconnect/hello")
        val guard = guardedHello?.takeIf { auraGuardEnabled } ?: return authenticated("GET", "/api/auraconnect/hello")
        val current = pairing ?: return CoreResult.Error(401, "Koble til AuraCore først.")
        val fingerprint = current.pin ?: return CoreResult.Error(403, "AuraGuard krever en bekreftet AuraCore-nøkkel.")
        val result = parseCoreJson(guard(current.token, fingerprint))
        if (pairing !== current || result?.get("protocol") != "AuraConnect/1.0" || result["role"] != "core") {
            return CoreResult.Error(503, "AuraGuard kunne ikke bekrefte tilkoblingen.")
        }
        return CoreResult.Ok(result)
    }
    suspend fun getSnapshot(profileId: String? = null) = authenticated("GET", "/api/auraconnect/snapshot", profileId = profileId)
    suspend fun pushSnapshot(snapshot: CoreJson) = authenticated("POST", "/api/auraconnect/snapshot", snapshot, (snapshot["core"] as? Map<*, *>)?.get("activeProfileId") as? String)
    suspend fun dispatchEnvelope(envelope: CoreJson) = authenticated("POST", "/api/auraconnect/dispatch", envelope, (envelope["payload"] as? Map<*, *>)?.get("profileId") as? String)
    suspend fun connectEvents(onEvent: suspend (CoreJson) -> Unit): Int =
        authenticatedEvents("/api/auraconnect/stream?deviceId=${deviceId().encoded()}", onEvent)

    suspend fun sync(sinceMs: Long) = getSnapshot()
    suspend fun progress(mediaId: String, status: String, positionMs: Long, durationMs: Long, updatedAtMs: Long) =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "media", "action" to "progress",
            "payload" to mapOf("mediaId" to mediaId, "status" to status, "positionMs" to positionMs, "durationMs" to durationMs, "updatedAtMs" to updatedAtMs),
        ))

    suspend fun writeProfileArchive(profileId: String, archive: String, key: String = "aurabox.profile-backup.v1"): CoreResult =
        pushSnapshot(mapOf(
            "schemaVersion" to 1,
            "sourceApp" to "no.aura.box",
            "sourceDeviceId" to deviceId(),
            "core" to mapOf("activeProfileId" to profileId, "profiles" to emptyList<Any>()),
            "modules" to mapOf("box_archive_$profileId" to mapOf("key" to key, "value" to archive)),
        ))

    suspend fun readProfileArchive(profileId: String, key: String = "aurabox.profile-backup.v1"): String? {
        val snap = getSnapshot(profileId) as? CoreResult.Ok ?: return null
        val mods = snap.data["modules"] as? Map<*, *> ?: return null
        val pocket = mods["box_archive_$profileId"] as? Map<*, *> ?: return null
        return pocket["value"] as? String
    }

    suspend fun syncState(profileId: String = "p_admin") =
        authenticated("GET", "/profiles/${profileId.encoded()}/state", profileId = profileId)
    suspend fun syncWatchlist(key: String, type: String, saved: Boolean, profileId: String = "p_admin") =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "media", "action" to "watchlist",
            "payload" to mapOf("profileId" to profileId, "mediaId" to key, "mediaType" to type, "saved" to saved),
        ))
    suspend fun syncLike(type: String, key: String, liked: Boolean, title: String? = null, artist: String? = null, profileId: String = "p_admin") =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "sync", "action" to "like",
            "payload" to mapOf("profileId" to profileId, "entityType" to type, "entityId" to key, "liked" to liked, "title" to title, "artist" to artist),
        ))
    suspend fun syncMusicPlaylist(id: String, name: String, description: String) =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "music", "action" to "playlist",
            "payload" to mapOf("playlistId" to id, "name" to name, "description" to description),
        ))
    suspend fun syncMusicPlaylistItem(id: String, item: CoreJson) =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "music", "action" to "playlistItem",
            "payload" to mapOf("playlistId" to id, "item" to item),
        ))

    suspend fun syncProgress(key: String, type: String, title: String, season: Int?, episode: Int?, position: Long, duration: Long, status: String, profileId: String = "p_admin") =
        dispatchEnvelope(mapOf(
            "senderId" to deviceId(), "targetId" to "core", "module" to "media", "action" to "progress",
            "payload" to mapOf("profileId" to profileId, "mediaId" to key, "mediaType" to type, "title" to title,
                "season" to season, "episode" to episode, "positionMs" to position, "durationMs" to duration, "status" to status),
        ))

    suspend fun managedProfiles() = profiles()
    suspend fun restoreDeletedProfile(id: String, profile: CoreJson) = saveProfile(id, profile)
    suspend fun removeManagedProfile(id: String, backupOnly: Boolean): CoreResult =
        CoreResult.Ok(mapOf("ok" to true))
    suspend fun mergeManagedProfiles(keep: String, remove: String): CoreResult =
        CoreResult.Ok(mapOf("profile_id" to keep))
    suspend fun profiles() = authenticated("GET", "/profiles")
    suspend fun createProfile(profile: CoreJson) = authenticated("POST", "/profiles", profile)
    suspend fun saveProfile(id: String, profile: CoreJson) = authenticated("PUT", "/profiles/${id.encoded()}", profile)
    suspend fun tmdbRules(id: String) = authenticated("GET", "/profiles/${id.encoded()}/tmdb_rules")
    suspend fun saveTmdbRules(id: String, rules: CoreJson) =
        authenticated("PUT", "/profiles/${id.encoded()}/tmdb_rules", rules)

    suspend fun publishRemoteState(state: CoreJson) = authenticated("POST", "/remote/state", state)
    suspend fun guardedRemoteDevices() = authenticated("GET", "/remote/devices")
    suspend fun sendRemoteCommand(command: CoreJson) = authenticated("POST", "/remote/command", command)
    suspend fun remoteEvents(onEvent: suspend (CoreJson) -> Unit): Int =
        authenticatedEvents("/api/v1/remote/stream", onEvent)

    suspend fun musicLibraryRequest(path: String) = authenticated("GET", "/library$path")

    suspend fun mediaRequest(path: String) = authenticated("GET", "/media$path")

    /** The profile's backed-up photos and videos (newest taken first), with signed links to open them. */
    suspend fun photos(profileId: String) = authenticated("GET", "/photos?limit=1000", profileId = profileId)
    /** A signed photo link from [photos] as a full address. */
    fun photoLink(path: Any?): String? {
        val p = (path as? String)?.takeIf { it.startsWith("/api/v1/photo-links/") } ?: return null
        return signedMediaUrl(p)
    }
    suspend fun mediaSearch(query: String) = mediaRequest("/search?q=" + query.take(100).encoded())
    fun mediaUrl(value: Any?, kind: String): String? =
        coreMediaPath(value, kind)?.let(::signedMediaUrl)

    private fun signedMediaUrl(path: String): String? {
        val current = pairing ?: return null
        val peer = current.guardPeer()
        if (auraGuardEnabled && guardedTransport != null && guardedTransport.enabled(peer)) {
            return guardedTransport.signedMediaUrl(peer ?: return null, current.token, path)
        }
        if (canEnrollAuraGuard && auraGuardEnabled) return null
        return protectedBase(current.address)?.trimEnd('/')?.plus(path)
    }

    // Smart home on AuraCore (Home Assistant, Hue, Matter, Google Nest): needs remote-control rights.
    suspend fun home() = authenticated("GET", "/home")
    suspend fun homeAction(id: String, action: String, value: Double? = null, option: String? = null) =
        authenticated("POST", "/home/action", buildMap {
            put("entity_id", id)
            put("action", action)
            if (value != null) put("value", value)
            if (option != null) put("option", option)
        })
    /** Doorbell presses and camera events as they happen. Returns the HTTP status when the stream ends. */
    suspend fun homeEvents(onEvent: suspend (CoreJson) -> Unit): Int =
        authenticatedEvents("/api/v1/home/events", onEvent)

    private suspend fun authenticatedEvents(path: String, onEvent: suspend (CoreJson) -> Unit): Int {
        if (canEnrollAuraGuard && auraGuardEnabled) {
            val ready=ensureAuraGuard()
            if (ready is CoreResult.Error) return ready.status
        }
        val current = pairing ?: return 401
        val peer = current.guardPeer()
        if (auraGuardEnabled && guardedTransport != null && guardedTransport.enabled(peer)) {
            return try {
                guardedTransport.events(peer ?: return 403, current.token, path) { event ->
                    if (pairing !== current) throw CancellationException("AuraCore pairing changed")
                    onEvent(event)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
        }
        val base = protectedBase(current.address) ?: return 426
        return events.read(base + path,
            mapOf("Authorization" to "Bearer ${current.token}", "Accept" to "text/event-stream"), onEvent)
    }

    suspend fun maintenanceStatus() = authenticated("GET", "/link/maintenance")
    suspend fun maintenanceErrors() = authenticated("GET", "/link/maintenance/errors")
    suspend fun maintenanceBackup() = authenticated("POST", "/link/maintenance/backup")
    suspend fun maintenanceRestart() = authenticated("POST", "/link/maintenance/restart")

    // When the Tailscale tunnel stops answering while the home network works, every AuraCore address (calls,
    // music, film streams, pictures) goes over the home network for a minute before the tunnel is tried again.
    private var tunnelDown: TimeSource.Monotonic.ValueTimeMark? = null

    // The tunnel knows AuraCore by its plain home-network address, so an encrypted address is looked up by that.
    fun routedBase(base: String): String {
        if (tunnelDown?.let { it.elapsedNow() < 60.seconds } == true) return base
        val p = pairing
        val known = if (p != null && base == p.address.base) p.plain.base else base
        return route(known)?.takeIf { loopbackRelay.matches(it) || it.startsWith("https://") } ?: base
    }

    // A plaintext local relay is accepted only from the built-in, authenticated Tailscale route.
    private fun protectedBase(address: ServerAddress): String? {
        val routed = routedBase(address.base)
        return routed.takeIf { address.https || it != address.base }
    }

    /**
     * Sends a call to AuraCore: through the built-in Tailscale while it is connected, straight over the home
     * network when the tunnel does not answer, and, when the saved address does not answer at all (the server
     * got a new IP address), to the same AuraCore found again on the network.
     */
    private fun fullPath(path: String): String =
        if (path.startsWith("/api/")) path else "/api/v1$path"

    private suspend fun send(address: ServerAddress, method: String, path: String, headers: Map<String, String>, body: String?): MediaResponse {
        val routed = routedBase(address.base)
        if (!address.https && routed == address.base && ("Authorization" in headers || path == "/link/claim")) {
            return MediaResponse(426, null)
        }
        val fp = fullPath(path)
        var reply = http.send(MediaRequest(method, routed + fp, headers, body))
        if (reply.code == 0 && routed != address.base && address.https) {
            reply = http.send(MediaRequest(method, address.base + fp, headers, body))
            if (reply.code != 0) tunnelDown = TimeSource.Monotonic.markNow()
        }
        if (reply.code == 0 && pairing?.address == address) {
            relocate()?.let { moved -> reply = http.send(MediaRequest(method, moved.base + fp, headers, body)) }
        }
        if(reply.code!=0) ordinaryRoute=if(routed!=address.base && tunnelDown?.elapsedNow()?.let { it<60.seconds }!=true) "Tailscale" else "Local"
        return reply
    }

    private var lastSearch: TimeSource.Monotonic.ValueTimeMark? = null

    /** Looks for this AuraCore (same server id) under a new address on the network and keeps the pairing. */
    private suspend fun relocate(): ServerAddress? {
        val current = pairing ?: return null
        // Discovery can follow an HTTPS server only when we can verify the previously paired key.
        val pin = current.pin ?: return null
        if (lastSearch?.let { it.elapsedNow() < 30.seconds } == true) return null
        lastSearch = TimeSource.Monotonic.markNow()
        for (found in runCatching { discover() }.getOrDefault(emptyList())) {
            val base = address(found.address) ?: continue
            if (base == current.plain) continue
            val info = http.send(MediaRequest("GET", base.base + "/api/v1/link/info"))
            val data = parseCoreJson(info.body)
            if (info.code !in 200..299 || data == null || coreServerId(data) != current.server.id) continue
            val (candidate, advertised) = encryptedTwin(base, data) ?: continue
            if (advertised != pin) continue
            trust?.invoke(candidate.base, pin)
            val verified = http.send(MediaRequest("GET", candidate.base + "/api/v1/link/info"))
            val verifiedInfo = parseCoreJson(verified.body)
            if (verified.code !in 200..299 || verifiedInfo == null || coreServerId(verifiedInfo) != current.server.id) {
                trust?.invoke(candidate.base, null)
                continue
            }
            val next = Pairing(CoreServer(current.server.id, current.server.name, candidate.base),
                candidate, current.token, base, pin)
            if (!save(next)) {
                trust?.invoke(candidate.base, null)
                return null
            }
            pairing = next
            trust?.invoke(current.address.base, null)
            return candidate
        }
        return null
    }

    private fun Pairing.guardPeer(): CoreGuardTransport.Peer? =
        pin?.let { CoreGuardTransport.Peer(server.id, address.base, it) }

    private suspend fun authenticated(method: String, path: String, body: CoreJson? = null, profileId: String? = null): CoreResult {
        if (canEnrollAuraGuard && auraGuardEnabled) {
            val protected=ensureAuraGuard()
            if (protected is CoreResult.Error) return protected
        }
        val current = pairing ?: return CoreResult.Error(401, "Koble til AuraCore først.")
        return request(current.address, method, path, current.token, body, profileId)
    }

    private suspend fun request(address: ServerAddress, method: String, path: String, token: String? = null,
        body: CoreJson? = null, profileId: String? = null, direct: Boolean = false, forceGuard: Boolean = false, pairingCheck: Boolean = false): CoreResult {
        val current = pairing
        val guard = guardedTransport?.takeIf { transport ->
            !pairingCheck && token != null && (forceGuard || auraGuardEnabled) && transport.enabled(current?.guardPeer())
        }
        if (guard == null && (token != null || path == "/link/claim") && protectedBase(address) == null) {
            return secureConnectionRequired()
        }
        val headers = buildMap {
            if (token != null) put("Authorization", "Bearer $token")
            if (!profileId.isNullOrBlank()) put("X-Profile-ID", profileId)
        }
        val encoded = body?.let(JsonOut::write)
        val reply = if (guard != null) {
            if (current == null || current.address != address || current.token != token) {
                return CoreResult.Error(403, "AuraGuard-tilkoblingen er ikke registrert for dette tokenet.")
            }
            val peer = current.guardPeer() ?: return CoreResult.Error(403, "AuraGuard krever en bekreftet AuraCore-nøkkel.")
            val result = try {
                guard.request(peer, current.token, method, fullPath(path), headers - "Authorization", encoded)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                MediaResponse(0, null)
            }
            if (pairing !== current) return CoreResult.Error(409, "AuraCore-tilkoblingen ble endret.")
            result
        } else {
            if (direct) http.send(MediaRequest(method,address.base+fullPath(path),headers,encoded))
            else send(address, method, path, headers, encoded)
        }
        if (reply.code !in 200..299) return CoreResult.Error(reply.code, when (reply.code) {
            0 -> "Kunne ikke nå AuraCore."
            400 -> if (path == "/link/claim") "Koden er feil eller utløpt." else "AuraCore avviste forespørselen."
            502 -> if(path=="/tailnet/join") "AuraCore could not register this device on Tailscale. Check OAuth auth_keys permission and the configured device tag in AuraCore." else "AuraCore svarte med HTTP 502."
            429 -> "Tailscale-tilkoblingen klargjøres allerede. Vent litt før du prøver igjen."
            401 -> "AuraCore-tilkoblingen er utløpt eller fjernet. Par på nytt."
            403 -> "AuraCore avviste tilgangen."
            426 -> "AuraCore krever HTTPS. Par på nytt via AuraCore-adressen på lokalnettet."
            409 -> when (parseCoreJson(reply.body)?.get("error")) {
                "retired_profile", "Profilen er fjernet. Oppdater AuraSync-profiler." ->
                    "AuraCore har slått sammen eller slettet denne profilen. Oppdater AuraSync-profiler på enheten."
                else -> "AuraCore svarte med HTTP 409."
            }
            else -> "AuraCore svarte med HTTP ${reply.code}."
        })
        if (method == "DELETE" && path == "/link/me" && reply.code == 204) {
            return CoreResult.Ok(emptyMap())
        }
        if (path == "/api/auraconnect/dispatch" && reply.code == 202 && reply.body.isNullOrBlank()) {
            return CoreResult.Ok(emptyMap())
        }
        return parseCoreJson(reply.body)?.let(CoreResult::Ok)
            ?: CoreResult.Error(reply.code, "AuraCore returnerte et ugyldig svar.")
    }
}

internal fun coreMediaId(titleKey: String, season: Int?, episode: Int?): String? = when {
    titleKey.startsWith("tmdb:movie:") -> titleKey
    titleKey.startsWith("tmdb:tv:") && season != null && season > 0 && episode != null && episode > 0 ->
        "$titleKey:s${season}e$episode"
    else -> null
}

// Display metadata only. This never authorizes a plaintext HTTP origin for credentials.
private fun tailnetDisplayUrl(raw:String?):String? {
    val text=raw?.trim()?.trimEnd('/') ?: return null
    if(text.length !in 1..512 || text.any {it.isWhitespace() || it<' '}) return null
    val uri=runCatching {URI(text)}.getOrNull() ?: return null
    val host=uri.host?.lowercase() ?: return null
    if(uri.scheme !in setOf("http","https") || !host.endsWith(".ts.net") || host==".ts.net" ||
        uri.rawUserInfo!=null || uri.rawQuery!=null || uri.rawFragment!=null || !uri.rawPath.isNullOrEmpty() || uri.port==0 || uri.port>65535) return null
    return text
}
