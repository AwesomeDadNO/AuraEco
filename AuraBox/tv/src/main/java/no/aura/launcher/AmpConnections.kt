package no.aura.launcher

import android.content.Context
import androidx.compose.runtime.*
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import no.aura.cortex.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import kotlin.time.Duration.Companion.minutes

internal val LocalAmp = staticCompositionLocalOf<AmpConnections?> { null }

internal class AmpConnections(private val context: Context, private val profiles: Profiles) {
    private val vault = AndroidKeystoreStorage(context, "aura_amp")
    private val prefs = context.getSharedPreferences("aura_amp_playlists", 0)
    private val connect get() = AuraCortex.connect
    var playlists by mutableStateOf(readPlaylists())
        private set
    var arlConfigured by mutableStateOf(vault.get("deezer") != null)
        private set
    var pairing by mutableStateOf<AuraConnect.PairingSession?>(null)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var devices by mutableStateOf<List<AuraConnect.PairedDevice>>(emptyList())
        private set
    var player: AmpPlayer? = null
    private var pendingDevice: String? = null
    var credentialDevice by mutableStateOf<String?>(null)
        private set
    private var approval: ((Approval) -> Unit)? = null
    val wasEnabled get() = prefs.getBoolean("enabled", false)
    private var starting = false
    private var started = false
    var request by mutableStateOf<String?>(null)
        private set
    var sas by mutableStateOf<String?>(null)
        private set
    private var credentialDeadline = 0L

    private fun readPlaylists(): List<AuraPlaylistReference> = runCatching {
        val rows = JSONArray(prefs.getString("playlists", "[]"))
        (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            val tracks = row.getJSONArray("tracks")
            AuraPlaylistReference(row.getString("id"), row.getString("title"), "", (0 until tracks.length()).mapNotNull { j ->
                val item = tracks.getJSONObject(j)
                AuraTrackReference.fromWire(item.keys().asSequence().associateWith { key -> item.opt(key) })
            })
        }
    }.getOrDefault(emptyList())

    private fun importPlaylist(list: AuraPlaylistReference) {
        val updated = (listOf(list) + playlists.filterNot { it.id == list.id }).take(50)
        val serialized = JSONArray(updated.map { JSONObject(it.toWire()) }).toString()
        require(serialized.length <= 2_000_000) { "Spillelistelagringen er full" }
        require(prefs.edit().putString("playlists", serialized).commit()) { "Kunne ikke lagre spillelisten" }
        playlists = updated
    }

    fun arl(): String? = if (profiles.active == "main") vault.get("deezer") else null

    fun saveArl(value: String): Boolean {
        val clean = value.trim()
        if (profiles.active != "main" || !clean.matches(Regex("[a-fA-F0-9]{100,256}"))) return false
        return runCatching { vault.put("deezer", clean); arlConfigured = true; true }.getOrDefault(false)
    }

    fun clearArl() {
        if (profiles.active == "main") { vault.remove("deezer"); arlConfigured = false }
    }

    suspend fun start(showCode: Boolean) {
        if (profiles.active != "main" || starting) return
        if (!started) {
            starting = true
            try {
                val ok = withContext(Dispatchers.IO) {
                    runCatching {
                        AuraCortex.start(AuraCortex.Config(context.filesDir, "AuraOS TV", AuraConnect.DeviceType.TV,
                            storage = AndroidKeystoreStorage(context),
                            policy = AuraGuard.GuardPolicy(pairingCodeLifetime = 2.minutes),
                            callbackExecutor = ContextCompat.getMainExecutor(context)))
                    }.isSuccess
                }
                if (!ok) { message = "AuraConnect trenger en lokal nettverkstilkobling."; return }
                started = true
                installHandlers()
            } finally { starting = false }
        }
        devices = connect.devicesForProfile("main")
        if (showCode) {
            prefs.edit().putBoolean("enabled", true).apply()
            message = null
            val session = connect.startAdvertisingAsReceiver()
            if (URI(session.qrData).rawQuery?.contains("host=") != true) {
                closePairing()
                message = "AuraConnect fant ingen lokal adresse."
            } else pairing = session
        }
    }

    private fun installHandlers() {
        val importer = AuraPlaylistPushHandler {
            object : AuraPlaylistSink {
                override fun canReceive() = profiles.active == "main"
                override fun importOne(playlist: AuraPlaylistReference) = importPlaylist(playlist)
            }
        }
        connect.registerSimpleCommand(AuraConnectContract.PLAYLIST_PUSH, Permission.PLAYLIST_SYNC) { ctx ->
            if (ctx.profileId != "main") throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Feil profil")
            importer.execute(ctx)
        }
        connect.registerSimpleCommand(AuraConnectContract.CREDENTIAL_OFFER, null) { ctx ->
            val kind = ctx.args["kind"] as? String
            val value = ctx.args["value"] as? String
            if (ctx.profileId != "main" || ctx.device.deviceId != credentialDevice || android.os.SystemClock.elapsedRealtime() >= credentialDeadline || kind !in setOf("deezer.arl", "deezer-arl") ||
                value == null || !saveArl(value)) throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Deezer ARL ble ikke mottatt")
            credentialDeadline = 0L
            credentialDevice = null
            message = "Deezer ARL mottatt og lagret."
            mapOf("stored" to true)
        }
        remoteOperations.forEach { (op, permission) ->
            connect.registerSimpleCommand(op, permission) { ctx ->
                val target = player
                if (ctx.profileId != "main" || profiles.active != "main" || target == null)
                    throw AuraConnectCommandException(CallError.NOT_ALLOWED, "AuraAmp er ikke tilgjengelig")
                when (op) {
                    "playback.play" -> target.resume()
                    "playback.pause" -> target.pause()
                    "playback.next" -> target.next()
                    "playback.previous" -> target.previous()
                    "queue.add" -> target.add(wireTrack(ctx.args["track"]))
                    "playback.handoff" -> {
                        val upcoming = ctx.args["upcoming"] as? List<*> ?: emptyList<Any?>()
                        if (upcoming.size > 200) throw AuraConnectCommandException(CallError.BAD_REQUEST, "For mange spor")
                        target.play(listOf(wireTrack(ctx.args["track"])) + upcoming.map(::wireTrack), 0)
                    }
                }
                target.remoteStatus()
            }
        }
        connect.onApprovePairing = { req, decide ->
            if (profiles.active != "main" || pairing == null) decide(Approval.Deny)
            else {
                approval = decide
                pendingDevice = req.deviceId
                request = "${req.name.take(48)} · ${req.shortFingerprint}"
            }
        }
        connect.onShowSas = { code -> if (pairing != null) sas = code }
        connect.onDeviceUnpaired = { devices = connect.devicesForProfile("main") }
    }

    private fun wireTrack(value: Any?) = AuraTrackReference.fromWire(value)?.toAmpTrack()
        ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "Ugyldig spor")

    private val remoteOperations = mapOf(
        "playback.status" to Permission.PLAYBACK_STATUS,
        "playback.play" to Permission.PLAYBACK_CONTROL,
        "playback.pause" to Permission.PLAYBACK_CONTROL,
        "playback.next" to Permission.PLAYBACK_CONTROL,
        "playback.previous" to Permission.PLAYBACK_CONTROL,
        "playback.handoff" to Permission.PLAYBACK_CONTROL,
        "queue.add" to Permission.QUEUE_EDIT,
    )

    fun decide(approved: Boolean, receiveArl: Boolean = false) {
        val callback = approval ?: return
        approval = null
        request = null
        pairing = null
        sas = null
        credentialDevice = pendingDevice.takeIf { approved && receiveArl }
        pendingDevice = null
        credentialDeadline = if (approved && receiveArl) android.os.SystemClock.elapsedRealtime() + 30_000 else 0L
        val permissions = Permission.DEFAULT_CONTROLLER +
            if (receiveArl) setOf(Permission.CREDENTIAL_RECEIVE) else emptySet()
        callback(if (approved && profiles.active == "main") Approval.Approve("main", permissions) else Approval.Deny)
        message = if (approved) "Send spillelister fra AuraAmp på telefonen." else null
    }

    fun closePairing() {
        decide(false)
        if (started) connect.closePairing()
        pairing = null
        sas = null
        credentialDeadline = 0L
        credentialDevice = null
    }

    fun allowArlFrom(device: AuraConnect.PairedDevice) {
        if (!started || profiles.active != "main" || device.profileId != "main" ||
            devices.none { it.deviceId == device.deviceId }) return
        credentialDevice = device.deviceId
        credentialDeadline = android.os.SystemClock.elapsedRealtime() + 120_000
        message = "Send Deezer ARL fra ${device.name} innen to minutter."
    }

    fun expireArlWindow() {
        if (credentialDevice != null && android.os.SystemClock.elapsedRealtime() >= credentialDeadline) {
            credentialDevice = null
            message = "Mottaksvinduet for Deezer ARL er lukket."
        }
    }

    fun sendArlTo(device: AuraConnect.PairedDevice) {
        if (!started || profiles.active != "main" || device.profileId != "main" ||
            devices.none { it.deviceId == device.deviceId }) return
        val token = arl() ?: return
        message = "Sender Deezer ARL til ${device.name} …"
        connect.call(device.deviceId, AuraConnectContract.CREDENTIAL_OFFER,
            mapOf("kind" to "deezer.arl", "value" to token)) { result ->
            message = if (result.ok) "Deezer ARL sendt." else "Telefonen tok ikke imot Deezer ARL."
        }
    }

    fun refreshDevices() { if (started) devices = connect.devicesForProfile("main") }

    fun forget(id: String) { if (profiles.active == "main" && started) connect.unpair(id) }

    fun stop() {
        closePairing()
        if (started) {
            connect.unregisterCommand(AuraConnectContract.PLAYLIST_PUSH)
            connect.unregisterCommand(AuraConnectContract.CREDENTIAL_OFFER)
            remoteOperations.keys.forEach(connect::unregisterCommand)
            AuraCortex.stop()
            started = false
        }
    }
}
