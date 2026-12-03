package no.aura.box.jvm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.box.AuraBackupProfile
import no.aura.box.AuraSyncResume
import no.aura.box.ProfileAge
import no.aura.box.VideoActivity
import no.aura.box.explicitProfileAge
import no.aura.box.isPortableParentalPin
import no.aura.box.t
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.cortex.AuraConnect
import no.aura.cortex.CallError
import no.aura.cortex.CommandResult
import kotlin.time.Clock
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

internal class LocalProfileSync(private val env: JvmEnv) {
    private val prefs = env.prefs("aura_local_sync")
    @OptIn(ExperimentalUuidApi::class)
    private val replica = prefs.getString("replica") ?: Uuid.random().toHexString().also { prefs.putString("replica", it) }
    private var projections by mutableStateOf<Map<String, Map<String, String>>>(emptyMap())

    fun webProjection(archive: JSONObject, watchlist: Set<String>, resume: String): String {
        val data = archive.optJSONObject("data") ?: JSONObject()
        data.put("lan-import-watch.$replica", watchlist.sorted().joinToString(","))
        data.put("lan-import-resume.$replica", resume)
        return archive.put("data", data).toString()
    }

    fun sharedWatchlist(profile: String): Set<String> = projections[profile].orEmpty().asSequence()
        .filter { it.key.startsWith("data:lan-import-watch.") }
        .flatMap { it.value.split(',').asSequence().filter { key -> key.startsWith("tmdb:") } }.toSet()

    fun sharedResume(profile: String): List<AuraSyncResume> = projections[profile].orEmpty().asSequence()
        .filter { it.key.startsWith("data:lan-import-resume.") }.flatMap { (_, raw) ->
            val rows = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
            (0 until minOf(50, rows.length())).asSequence().mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val key = row.optString("ref").takeIf { it.startsWith("tmdb:") } ?: return@mapNotNull null
                val fraction = row.optDouble("progress", 0.0).takeIf { it.isFinite() } ?: return@mapNotNull null
                AuraSyncResume(key, row.optString("title"), row.optInt("season").takeIf { it > 0 },
                    row.optInt("episode").takeIf { it > 0 }, row.optLong("position").coerceAtLeast(0),
                    fraction.coerceIn(0.0, 1.0).toFloat(), row.optLong("time"))
            }
        }.sortedByDescending { it.updatedAtMs }.distinctBy { Triple(it.refKey, it.season, it.episode) }.take(50).toList()

    private fun updateProjections(profile: String, fields: Map<String, Field>) {
        val next = fields.filterKeys(::isProjection).mapNotNull { (key, field) ->
            field.value?.let { key to it }
        }.toMap()
        if (projections[profile] != next) projections = projections + (profile to next)
    }
    private data class Link(val group: String, val profile: String, val device: String)
    private data class Field(val clock: Long, val device: String, val value: String?)
    private data class Document(
        val fields: Map<String, Field>,
        val observed: Map<String, String?>,
    )
    class Offer(val group: String, val device: String, val sender: String, val profileName: String,
        val archive: String, val restricted: Boolean, val age: ProfileAge?, internal val parentalPin: String?)

    data class Profiles(
        val rows: () -> List<AuraBackupProfile>,
        val read: (String) -> String?,
        val apply: (String, String) -> Boolean,
        val changed: () -> Unit,
        val connectSimkl: suspend (String) -> Boolean,
        val readConnections: suspend () -> String?,
        val applyConnections: suspend (String) -> Boolean,
        val readParentalPin: () -> String?,
        val importParentalPin: (String) -> Boolean,
        val updateAge: (String, ProfileAge) -> Boolean,
    )

    var profiles: Profiles? = null
    var canManage = false
    class SimklOffer(val sender: String, val device: String, internal val bundle: String, val connections: Boolean = false)
    var simklOffer by mutableStateOf<SimklOffer?>(null)
        private set
    val hasSimklConnection: Boolean get() = env.simklTokens.has(ServerProfile)
    fun declineSimkl() { simklOffer = null }
    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var offer by mutableStateOf<Offer?>(null)
        private set
    private var links by mutableStateOf(readLinks())
    var status by mutableStateOf<String?>(null)
        private set
    var receiveError by mutableStateOf<String?>(null)
        private set
    var lastAutomaticSync by mutableStateOf(prefs.getString("lastAutomaticSync")?.toLongOrNull())
        private set
    var lastManualSync by mutableStateOf(prefs.getString("lastManualSync")?.toLongOrNull())
        private set

    fun enable(value: Boolean) {
        prefs.putBoolean("enabled", value)
        enabled = value
        if (!value) {
            offer = null
            declineSimkl()
            projections = emptyMap()
        }
    }

    fun linkedProfiles(device: String, rows: List<AuraBackupProfile>): List<AuraBackupProfile> =
        rows.filter { row -> links.any { it.device == device && it.profile == row.id } }

    fun disconnect(device: String, profile: String) {
        saveLinks(links.filterNot { it.device == device && it.profile == profile })
        if (links.none { it.profile == profile }) projections = projections - profile
        if (simklOffer?.device == device) declineSimkl()
    }

    fun disconnectDevice(device: String) {
        val detached = links.filter { it.device == device }.map { it.profile }.toSet()
        saveLinks(links.filterNot { it.device == device })
        projections = projections - detached
        if (offer?.device == device) decline()
        if (simklOffer?.device == device) declineSimkl()
    }

    fun register(connect: AuraConnect) {
        connect.registerCommand(CONNECTIONS_OFFER, null) { context, respond ->
            env.callbackExecutor.execute {
                val group = context.args["group"] as? String
                val payload = context.args["connection"] as? String
                val allowed = links.any { it.group == group && it.device == context.device.deviceId && it.profile == "p_admin" }
                if (!enabled || !canManage || simklOffer != null || !allowed || !localSyncPairingScope(context.profileId) ||
                    !context.device.type.isAuraBoxDevice() || payload == null || !validConnections(payload)) {
                    respond(CommandResult.fail(CallError.NOT_ALLOWED))
                } else {
                    simklOffer = SimklOffer(context.device.name, context.device.deviceId, payload, connections = true)
                    respond(CommandResult.ok())
                }
            }
        }
        connect.registerCommand(SIMKL_OFFER, null) { context, respond ->
            env.callbackExecutor.execute {
                val group = context.args["group"] as? String
                val bundle = context.args["connection"] as? String
                val allowed = links.any { it.group == group && it.device == context.device.deviceId && it.profile == "p_admin" }
                if (!enabled || !canManage || simklOffer != null || !allowed || !localSyncPairingScope(context.profileId) ||
                    !context.device.type.isAuraBoxDevice() || bundle == null || !validSimklBundle(bundle)) {
                    respond(CommandResult.fail(CallError.NOT_ALLOWED))
                } else {
                    simklOffer = SimklOffer(context.device.name, context.device.deviceId, bundle)
                    respond(CommandResult.ok())
                }
            }
        }
        connect.registerCommand(OFFER, null) { context, respond ->
            env.callbackExecutor.execute {
                val group = (context.args["group"] as? String)?.takeIf(::validGroup)
                val archive = context.args["archive"] as? String
                val profile = archive?.let(::readArchive)
                val name = profile?.optString("name")?.trim()?.take(28)
                if (!enabled || !canManage || profiles == null || offer != null || !localSyncPairingScope(context.profileId) ||
                    !context.device.type.isAuraBoxDevice() || group == null || name.isNullOrEmpty() || profile.optJSONObject("data") == null) {
                    respond(CommandResult.fail(CallError.NOT_ALLOWED))
                } else {
                    receiveError = null
                    val restricted = profile.optBoolean("child")
                    val pin = (context.args["parental_pin"] as? String)?.takeIf {
                        !restricted && profile.optString("profile_id") == "p_admin" && isPortableParentalPin(it)
                    }
                    offer = Offer(group, context.device.deviceId, context.device.name, name, archive, restricted,
                        explicitProfileAge(profile.optString("age"), restricted), pin)
                    respond(CommandResult.ok())
                }
            }
        }
        connect.registerCommand(ACCEPT, null) { context, respond ->
            env.callbackExecutor.execute {
                val group = context.args["group"] as? String
                val pending = links.firstOrNull { it.group == group && it.device == context.device.deviceId }
                if (!enabled || !localSyncPairingScope(context.profileId) || !context.device.type.isAuraBoxDevice() || pending == null) {
                    respond(CommandResult.fail(CallError.NOT_ALLOWED))
                } else {
                    status = t("Profile accepted. Local sync is active.")
                    respond(CommandResult.ok())
                }
            }
        }
        connect.registerCommand(EXCHANGE, null) { context, respond ->
            env.callbackExecutor.execute {
                val group = context.args["group"] as? String
                val link = links.firstOrNull { it.group == group && it.device == context.device.deviceId }
                val incoming = decodeFields(context.args["fields"] as? String)
                val binding = profiles
                if (!enabled || !localSyncPairingScope(context.profileId) || !context.device.type.isAuraBoxDevice() || link == null || incoming.isEmpty() || binding == null) {
                    respond(CommandResult.fail(CallError.NOT_ALLOWED))
                } else {
                    val doc = exchange(binding, link, incoming)
                    if (doc == null) respond(CommandResult.fail(CallError.NOT_ALLOWED))
                    else respond(CommandResult.ok(mapOf("fields" to encodeFields(doc.fields))))
                }
            }
        }
    }

    @OptIn(ExperimentalUuidApi::class)
    suspend fun share(connect: AuraConnect, device: String, profile: String) {
        if (!enabled || !canManage) return
        val binding = profiles ?: return
        val archive = binding.read(profile)?.takeIf { readArchive(it) != null }
        if (archive == null) {
            status = t("Could not prepare this profile for local sharing. The profile may be too large.")
            return
        }
        val group = links.firstOrNull { it.profile == profile }?.group ?: Uuid.random().toHexString()
        val link = Link(group, profile, device)
        val alreadyLinked = link in links
        if (!alreadyLinked) saveLinks(links + link)
        val payload = mutableMapOf("group" to group, "archive" to archive)
        if (profile == "p_admin") binding.readParentalPin()?.takeIf(::isPortableParentalPin)?.let {
            payload["parental_pin"] = it
        }
        val result = call(connect, device, OFFER, payload)
        if (result?.ok != true && !alreadyLinked) disconnect(device, profile)
        status = when {
            result?.ok == true -> t("Request sent. Confirm on the other device.")
            result?.error == CallError.UNKNOWN_OPERATION -> t("Update AuraBox or AuraOS on the other device.")
            result?.error == CallError.NOT_ALLOWED -> t("Open the main profile on the other device, enable local sync and close any pending request.")
            result?.error == CallError.NOT_PAIRED -> t("Pair the devices again in AuraSync.")
            result == null || result.error == CallError.UNREACHABLE || result.error == CallError.TIMEOUT ->
                t("Could not reach the other device. Keep AuraBox open on the same local network.")
            else -> t("Profile sharing failed. Try again.")
        }
    }

    fun decline() {
        offer = null
        receiveError = null
    }

    suspend fun offerSimkl(connect: AuraConnect, target: String) {
        if (!enabled || !canManage) return
        val link = links.firstOrNull { it.device == target && it.profile == "p_admin" } ?: return
        val bundle = withContext(Dispatchers.IO) { env.simklTokens.get(ServerProfile) }
        if (bundle == null || !validSimklBundle(bundle)) {
            status = t("Connect SIMKL on this device before sharing.")
            return
        }
        val result = call(connect, target, SIMKL_OFFER, mapOf("group" to link.group, "connection" to bundle))
        status = t(if (result?.ok == true) "SIMKL request sent. Confirm on the other device."
            else "Could not share SIMKL. Both devices must link their main profiles.")
    }

    suspend fun offerConnections(connect: AuraConnect, target: String) {
        if (!enabled || !canManage) return
        val link = links.firstOrNull { it.device == target && it.profile == "p_admin" } ?: return
        val bundle = profiles?.readConnections()
        if (bundle == null || !validConnections(bundle)) {
            status = t("There are no configured connections to share.")
            return
        }
        val result = call(connect, target, CONNECTIONS_OFFER, mapOf("group" to link.group, "connection" to bundle))
        status = t(if (result?.ok == true) "Connection request sent. Confirm on the other device."
            else "Could not share connections. Both devices must link their main profiles.")
    }

    suspend fun acceptSimkl() {
        val request = simklOffer ?: return
        if (!enabled || !canManage || links.none { it.device == request.device && it.profile == "p_admin" }) return
        val binding = profiles ?: return
        val connected = if (request.connections) binding.applyConnections(request.bundle) else binding.connectSimkl(request.bundle)
        status = t(if (connected) "Connections copied." else "Could not save the connections.")
        if (simklOffer === request) declineSimkl()
    }

    fun receivingProfile(request: Offer, selectedProfile: String?): String =
        links.firstOrNull { it.group == request.group }?.profile ?: selectedProfile ?: request.group

    suspend fun accept(connect: AuraConnect, profile: String?) {
        if (!canManage) return
        val request = offer ?: return
        val binding = profiles ?: return
        receiveError = null
        val id = receivingProfile(request, profile)
        if (links.any { it.profile == id && it.group != request.group }) {
            receiveError = t("This profile already belongs to another local sync group. Add the incoming profile as new or choose an unlinked profile.")
            return
        }
        val archive = readArchive(request.archive) ?: return
        val existing = binding.rows().firstOrNull { it.id == id }
        if (existing != null && existing.child != archive.optBoolean("child")) {
            receiveError = t("Link profiles of the same type to keep parental controls intact.")
            return
        }
        if (existing == null && env.deviceType != AuraConnect.DeviceType.TV && binding.rows().size >= 12) {
            receiveError = t("This device already has 12 profiles. Link to an existing profile or remove one in Settings.")
            return
        }
        val link = Link(request.group, id, request.device)
        try {
            // A repeated invitation to an existing link must not replace locally synced changes.
            if (link !in links || existing == null) {
                archive.put("profile_id", id)
                if (!binding.apply(id, archive.toString())) {
                    receiveError = t("Could not import this profile. Check parental PIN and profile settings on this device.")
                    return
                }
                val observed = binding.read(id)?.let(::values).orEmpty()
                saveDocument(link.group, Document(observed.mapValues { Field(0, "", it.value) }, observed))
                saveLinks((links + link).distinct())
                binding.changed()
            } else if (request.age != null && request.age != existing.age) {
                // Only the age follows an approved resend. Keep the current profile data and sync history.
                if (!binding.updateAge(id, request.age)) {
                    receiveError = t("Could not update the profile age group. Try again.")
                    return
                }
                binding.changed()
            }
            if (id == "p_admin" && request.parentalPin != null && binding.readParentalPin() == null &&
                !binding.importParentalPin(request.parentalPin)) {
                receiveError = t("The profile was imported, but its parental PIN could not be saved. Try again.")
                return
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            receiveError = t("Could not save the incoming profile. Try again.")
            return
        }
        offer = null
        status = t("Profile connected.")
        call(connect, request.device, ACCEPT, mapOf("group" to request.group))
    }

    suspend fun poll(connect: AuraConnect, paired: Set<String>, manual: Boolean) {
        if (!enabled) return
        val binding = profiles ?: return
        var exchanged = false
        for (link in links.filter { it.device in paired }) {
            val doc = exchange(binding, link, emptyMap()) ?: continue
            val result = call(connect, link.device, EXCHANGE,
                mapOf("group" to link.group, "fields" to encodeFields(doc.fields)))
            if (result?.ok == true && enabled && link in links && profiles === binding) {
                val incoming = decodeFields(result.data["fields"] as? String)
                exchange(binding, link, incoming)
                exchanged = true
            }
        }
        if (exchanged) {
            val now = Clock.System.now().toEpochMilliseconds()
            if (manual) {
                lastManualSync = now
                prefs.putString("lastManualSync", now.toString())
                status = t("Manual sync complete.")
            } else {
                lastAutomaticSync = now
                prefs.putString("lastAutomaticSync", now.toString())
            }
        } else if (manual) status = t("No linked device answered. Open AuraBox on the same local network.")
    }

    private fun exchange(binding: Profiles, link: Link, incoming: Map<String, Field>): Document? {
        val archive = binding.read(link.profile)?.let(::readArchive) ?: return null
        val local = values(archive.toString())
        val current = readDocument(link.group)
        val oldestDay = Clock.System.now().toEpochMilliseconds() / 86_400_000L - 14
        fun recent(key: String) = key.substringAfter(".day.", "").toLongOrNull()?.let { it >= oldestDay } ?: true
        val fields = current?.fields.orEmpty().filterKeys(::recent).toMutableMap()
        val before = current?.observed.orEmpty()
        var clock = maxOf(Clock.System.now().toEpochMilliseconds(), fields.values.maxOfOrNull { it.clock } ?: 0)
        for (key in (before.keys + local.keys).filter(::recent)) {
            if (local[key] != before[key] || (key !in fields && key in local)) {
                fields[key] = Field(++clock, link.profile + ":" + env.deviceName, local[key])
            }
        }
        incoming.forEach { (key, value) ->
            val prior = fields[key]
            if (recent(key) && key != "child" && (prior == null || value.clock > prior.clock ||
                (value.clock == prior.clock && value.device > prior.device))) fields[key] = value
        }
        updateProjections(link.profile, fields)
        val desired = fields.filterKeys { !isProjection(it) }.mapValues { it.value.value }.filterValues { it != null }
        val localProfileData = local.filterKeys { !isProjection(it) }
        var observed = local
        if (desired != localProfileData && !VideoActivity.active) {
            val data = JSONObject()
            for ((key, value) in desired) {
                if (key.startsWith("data:")) data.put(key.removePrefix("data:"), value)
                else when (key) {
                    "avatar" -> archive.put(key, value?.toIntOrNull() ?: 0)
                    "child" -> archive.put(key, value == "true")
                    "name", "photo" -> archive.put(key, value)
                }
            }
            if ("photo" !in desired) archive.put("photo", "")
            archive.put("data", data)
            if (binding.apply(link.profile, archive.toString())) {
                observed = binding.read(link.profile)?.let(::values) ?: desired
                val plugins = "data:$PluginProfileKey"
                if (observed[plugins] != desired[plugins]) {
                    val nextClock = maxOf(clock, fields.values.maxOfOrNull { it.clock } ?: 0) + 1
                    fields[plugins] = Field(nextClock, link.profile + ":" + env.deviceName, observed[plugins])
                }
                binding.changed()
            }
        }
        return Document(fields, observed).also { saveDocument(link.group, it) }
    }

    private fun values(raw: String): Map<String, String?> {
        val archive = readArchive(raw) ?: return emptyMap()
        return buildMap {
            for (name in listOf("name", "child", "avatar", "photo")) {
                archive.opt(name)?.toString()?.takeIf { it.isNotEmpty() }?.let { put(name, it) }
            }
            archive.optJSONObject("data")?.let { data ->
                data.keys().forEach { key ->
                    (data.opt(key) as? String)?.let { raw ->
                        val value = when (key) {
                            "watchlist", "liked", "watched-episodes" -> raw.split(',').filter(String::isNotEmpty).distinct().sorted().joinToString(",")
                            "video-resume" -> normalizeResume(raw)
                            else -> raw
                        }
                        put("data:$key", value)
                    }
                }
            }
        }
    }

    private fun readArchive(raw: String): JSONObject? = raw.takeIf { it.length <= 300_000 }
        ?.let { runCatching { JSONObject(it) }.getOrNull() }?.takeIf { it.optInt("version") == 1 }

    private fun encodeFields(fields: Map<String, Field>): String = JSONObject().apply {
        fields.forEach { (key, field) ->
            put(key, JSONObject().put("clock", field.clock.toString()).put("device", field.device).put("value", field.value))
        }
    }.toString()

    private fun decodeFields(raw: String?): Map<String, Field> {
        val json = raw?.takeIf { it.length <= 450_000 }?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return emptyMap()
        val maxClock = Clock.System.now().toEpochMilliseconds() + 86_400_000L
        return json.keys().asSequence().take(150).mapNotNull { key ->
            if (!allowedField(key)) return@mapNotNull null
            val item = json.optJSONObject(key) ?: return@mapNotNull null
            val clock = item.optString("clock").toLongOrNull()?.takeIf { it in 0..maxClock } ?: return@mapNotNull null
            key to Field(clock, item.optString("device").take(96), item.opt("value") as? String)
        }.toMap()
    }

    private fun saveDocument(group: String, doc: Document) {
        prefs.putString("fields.$group", encodeFields(doc.fields))
        prefs.putString("observed.$group", JSONObject().apply { doc.observed.forEach { (key, value) -> put(key, value) } }.toString())
    }

    private fun readDocument(group: String): Document? {
        val fields = prefs.getString("fields.$group") ?: return null
        val observed = runCatching { JSONObject(prefs.getString("observed.$group").orEmpty()) }.getOrElse { JSONObject() }
        return Document(decodeFields(fields), observed.keys().asSequence().associateWith { observed.opt(it) as? String })
    }

    private fun readLinks(): List<Link> {
        val json = runCatching { JSONObject(prefs.getString("links").orEmpty()) }.getOrElse { JSONObject() }
        return json.keys().asSequence().mapNotNull { key ->
            val row = json.optJSONObject(key) ?: return@mapNotNull null
            Link(row.optString("group"), row.optString("profile"), row.optString("device"))
        }.toList()
    }

    private fun saveLinks(value: List<Link>) {
        if (value == links) return
        (links.map { it.group }.toSet() - value.map { it.group }.toSet()).forEach { group ->
            prefs.putString("fields.$group", null)
            prefs.putString("observed.$group", null)
        }
        prefs.putString("links", JSONObject().apply {
            value.forEachIndexed { index, link ->
                put(index.toString(), JSONObject().put("group", link.group).put("profile", link.profile).put("device", link.device))
            }
        }.toString())
        links = value
    }

    private suspend fun call(connect: AuraConnect, target: String, operation: String, args: Map<String, Any?>): CommandResult? {
        val result = CompletableDeferred<CommandResult>()
        connect.call(target, operation, args) { result.complete(it) }
        return withTimeoutOrNull(5_000) { result.await() }
    }

    companion object {
        const val CONNECTIONS_OFFER = "aurabox.local.connections.offer"
        private fun validConnections(raw: String): Boolean {
            if (raw.length !in 8..96_000) return false
            val data = runCatching { JSONObject(raw) }.getOrNull() ?: return false
            return data.optInt("version") == 1 && data.length() > 1
        }
        const val SIMKL_OFFER = "aurabox.local.simkl.offer"
        private fun validSimklBundle(raw: String): Boolean {
            if (raw.length !in 16..24_000) return false
            val data = runCatching { JSONObject(raw) }.getOrNull() ?: return false
            return data.optString("access_token").startsWith("simkl_at_") &&
                data.optString("refresh_token").startsWith("simkl_rt_") && data.optLong("expires_at") > 0
        }
        const val OFFER = "aurabox.local.profile.offer"
        const val ACCEPT = "aurabox.local.profile.accept"
        const val EXCHANGE = "aurabox.local.profile.exchange"
        private fun isProjection(key: String) = key.matches(Regex("data:lan-import-(watch|resume)\\.[a-f0-9]{32}"))
        private fun allowedField(key: String): Boolean = isProjection(key) ||
            key.removePrefix("data:") in no.aura.box.portableSportsKeys ||
            key in setOf("data:$PluginProfileKey", "data:playback-quality", "data:audio-language", "data:subtitle-language") || key in setOf("name", "child", "avatar", "photo",
            "data:watchlist", "data:liked", "data:watched-episodes", "data:video-resume",
            "data:music-favorites", "data:music-playlists", "data:music-artists") ||
            key.matches(Regex("data:playback\\.seconds\\.(Movie|Series|Music)(\\.day\\.-?[0-9]{1,8})?"))
        private fun normalizeResume(raw: String): String {
            val rows = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
            return JSONArray((0 until minOf(50, rows.length())).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val ref = row.optString("ref")
                if (!ref.startsWith("tmdb:")) return@mapNotNull null
                val season = row.optInt("season")
                val episode = row.optInt("episode")
                JSONObject().put("id", if (episode == 0) ref else "$ref:$season:$episode").put("ref", ref)
                    .put("title", row.optString("title")).put("artwork", row.optString("artwork"))
                    .put("time", row.optLong("time")).put("season", season).put("episode", episode)
                    .put("position", row.optLong("position")).put("progress", row.optDouble("progress", 0.0))
            }.sortedByDescending { it.optLong("time") }).toString()
        }
        private fun validGroup(id: String) = id.matches(Regex("[a-f0-9]{32}"))
    }
}

internal fun AuraConnect.DeviceType.isAuraBoxDevice() =
    this == AuraConnect.DeviceType.DESKTOP || this == AuraConnect.DeviceType.TABLET || this == AuraConnect.DeviceType.TV

// The pairing initiator has an authenticated peer, but AuraConnect leaves its local profile unassigned.
internal fun localSyncPairingScope(profile: String) = profile.isEmpty() || profile == "main"
