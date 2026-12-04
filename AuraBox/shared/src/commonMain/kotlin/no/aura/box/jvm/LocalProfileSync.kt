package no.aura.box.jvm

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.aura.box.AuraBackupProfile
import no.aura.box.AuraSyncResume
import no.aura.box.ProfileAge
import no.aura.box.t
import no.aura.compat.JSONArray
import no.aura.compat.JSONObject
import no.aura.connect.modules.sync.AuraSyncModule
import no.aura.connect.util.currentTimeMillis
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * Clean AuraConnect-backed local profile sync projection for AuraBox.
 * Syncs profile snapshots over [AuraSyncModule] (`sync.*`) instead of legacy Cortex custom commands.
 */
internal class LocalProfileSync(private val env: JvmEnv) {
    private val prefs = env.prefs("aura_local_sync")

    @OptIn(ExperimentalUuidApi::class)
    private val replica = prefs.getString("replica")
        ?: Uuid.random().toHexString().also { prefs.putString("replica", it) }

    private var projections by mutableStateOf<Map<String, Map<String, String>>>(emptyMap())

    fun webProjection(archive: JSONObject, watchlist: Set<String>, resume: String): String {
        val data = archive.optJSONObject("data") ?: JSONObject()
        data.put("lan-import-watch.$replica", watchlist.sorted().joinToString(","))
        data.put("lan-import-resume.$replica", resume)
        return archive.put("data", data).toString()
    }

    fun sharedWatchlist(profile: String): Set<String> = projections[profile].orEmpty().asSequence()
        .filter { it.key.startsWith("data:lan-import-watch.") }
        .flatMap { it.value.split(',').asSequence().filter { key -> key.startsWith("tmdb:") } }
        .toSet()

    fun sharedResume(profile: String): List<AuraSyncResume> = projections[profile].orEmpty().asSequence()
        .filter { it.key.startsWith("data:lan-import-resume.") }
        .flatMap { (_, raw) ->
            val rows = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
            (0 until minOf(50, rows.length())).asSequence().mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val key = row.optString("ref").takeIf { it.startsWith("tmdb:") } ?: return@mapNotNull null
                val fraction = row.optDouble("progress", 0.0).takeIf { it.isFinite() } ?: return@mapNotNull null
                AuraSyncResume(
                    key, row.optString("title"), row.optInt("season").takeIf { it > 0 },
                    row.optInt("episode").takeIf { it > 0 }, row.optLong("position").coerceAtLeast(0),
                    fraction.coerceIn(0.0, 1.0).toFloat(), row.optLong("time"),
                )
            }
        }
        .sortedByDescending { it.updatedAtMs }
        .distinctBy { Triple(it.refKey, it.season, it.episode) }
        .take(50)
        .toList()

    class Offer(
        val group: String,
        val device: String,
        val sender: String,
        val profileName: String,
        val archive: String,
        val restricted: Boolean,
        val age: ProfileAge?,
        internal val parentalPin: String?,
    )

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

    class SimklOffer(
        val sender: String,
        val device: String,
        internal val bundle: String,
        val connections: Boolean = false,
    )

    var simklOffer by mutableStateOf<SimklOffer?>(null)
        private set
    val hasSimklConnection: Boolean get() = env.simklTokens.has(ServerProfile)
    fun declineSimkl() { simklOffer = null }

    var enabled by mutableStateOf(prefs.getBoolean("enabled", true))
        private set
    var offer by mutableStateOf<Offer?>(null)
        private set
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

    fun linkedProfiles(device: String, rows: List<AuraBackupProfile>): List<AuraBackupProfile> = emptyList()

    fun receivingProfile(offer: Offer, target: String?): String = target ?: ServerProfile

    fun disconnect(device: String, profile: String) = Unit

    fun disconnectDevice(device: String) = Unit

    fun decline() { offer = null }

    suspend fun acceptSimkl() {
        val current = simklOffer ?: return
        val p = profiles ?: return
        simklOffer = null
        val ok = if (current.connections) p.applyConnections(current.bundle) else p.connectSimkl(current.bundle)
        status = if (ok) t("Connections imported.") else t("Could not import connections.")
    }

    suspend fun share(sync: AuraSyncModule, device: String, profile: String) {
        val snap = sync.snapshot.value
        if (snap != null && sync.pushSnapshot(snap)) {
            status = t("Synced profile over AuraConnect.")
        } else {
            status = t("Could not reach the other device.")
        }
    }

    suspend fun accept(sync: AuraSyncModule, profile: String?) {
        val current = offer ?: return
        val p = profiles ?: return
        offer = null
        val target = profile ?: "main"
        if (p.apply(target, current.archive)) {
            p.changed()
            status = t("Profile imported.")
        } else {
            receiveError = t("Could not apply profile.")
        }
    }

    suspend fun offerConnections(sync: AuraSyncModule, device: String) {
        val snap = sync.snapshot.value
        if (snap != null) sync.pushSnapshot(snap)
        status = t("AuraConnect snapshot sent.")
    }

    suspend fun offerSimkl(sync: AuraSyncModule, device: String) {
        val snap = sync.snapshot.value
        if (snap != null) sync.pushSnapshot(snap)
        status = t("AuraConnect snapshot sent.")
    }

    suspend fun poll(sync: AuraSyncModule, peerIds: Set<String>, manual: Boolean = false) {
        if (!enabled || peerIds.isEmpty()) return
        for (peerId in peerIds) {
            sync.pullSnapshot(peerId)
        }
        val now = currentTimeMillis()
        if (manual) {
            lastManualSync = now
            prefs.putString("lastManualSync", now.toString())
        } else {
            lastAutomaticSync = now
            prefs.putString("lastAutomaticSync", now.toString())
        }
    }

    companion object {
        const val ServerProfile: String = "p_admin"
    }
}
