package no.aura.cortex

import no.aura.compat.System

/**
 * The controller half of AuraPlay, shared by every app (AuraAmp on phones, AuraBox on pads/desktop/TV):
 * pick a paired device to play on, hand the queue over, follow its state and send it commands.
 *
 * Apps keep their own player; while [target] is set they show [state] and route play/queue/transport here.
 * [onState] is called on AuraConnect's callback thread with the latest snapshot of the device being controlled.
 */
class AuraPlayRemote(
    private val connect: AuraConnect,
    private val onState: (State?) -> Unit,
) {
    /** The receiver's snapshot, parsed (see [AuraPlaybackTarget.snapshot]). */
    data class State(
        val deviceId: String,
        val title: String, val artist: String, val album: String, val cover: String,
        val playing: Boolean, val positionMs: Long, val durationMs: Long,
        val shuffle: Boolean, val repeat: Boolean, val index: Int,
        val queue: List<QueueItem>, val message: String?, val auraplay: Int, val receivedAtMs: Long,
        val repeatMode: String = if (repeat) AuraRepeatMode.ALL else AuraRepeatMode.OFF,
    ) {
        /** Where the receiver is now, counting the time since this snapshot while it plays. */
        fun positionNowMs(nowMs: Long = System.currentTimeMillis()): Long =
            (positionMs + if (playing) nowMs - receivedAtMs else 0L).coerceIn(0L, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

    data class QueueItem(val id: String, val title: String, val artist: String, val cover: String)

    private val controller = AuraPlayController(connect) { deviceId, data -> if (deviceId == target) publish(parse(deviceId, data)) }
    @kotlin.concurrent.Volatile var target: String? = null
        private set
    @kotlin.concurrent.Volatile var state: State? = null
        private set

    fun register() = controller.register()

    /** Devices we can play on: everything paired except other controllers of the same kind is fine — AuraPlay is any-to-any. */
    fun devices(): List<AuraConnect.PairedDevice> = connect.pairedDevices()

    /** Start controlling [deviceId] (no queue change). */
    fun select(deviceId: String) {
        if (target == deviceId) return
        target = deviceId
        connect.connect(deviceId)
        controller.follow(deviceId)
    }

    /** Reconnect and re-subscribe immediately (e.g. after a Wi-Fi change or wakeup). */
    fun renewNow() = controller.renewNow()

    /** Stop controlling; the device keeps whatever it is doing unless [pause]. */
    fun release(pause: Boolean = false) {
        val id = target ?: return
        if (pause) connect.call(id, AuraConnectContract.PLAYBACK_PAUSE) { }
        controller.stop()
        target = null
        publish(null)
    }

    /** Replace the target's queue with [tracks] (first = plays now) starting [positionMs] into it. */
    fun handoff(tracks: List<AuraTrackReference>, positionMs: Long = 0L, onDone: (CommandResult) -> Unit = {}) {
        val id = target ?: return onDone(CommandResult.fail(CallError.NOT_PAIRED, "No device selected"))
        if (tracks.isEmpty()) return onDone(CommandResult.fail(CallError.BAD_REQUEST, "Nothing to play"))
        val wire = tracks.take(AuraPlaybackCommandHandler.MAX_HANDOFF_TRACKS + 1).map { it.toWire() }
        send(id, AuraConnectContract.PLAYBACK_HANDOFF,
            mapOf("track" to wire.first(), "upcoming" to wire.drop(1), "positionMs" to positionMs.coerceAtLeast(0)), onDone)
    }

    fun add(track: AuraTrackReference, next: Boolean = false) =
        command(AuraConnectContract.QUEUE_ADD, mapOf("track" to track.toWire(), "position" to if (next) "next" else "end"))
    fun play() = command(AuraConnectContract.PLAYBACK_PLAY)
    fun pause() = command(AuraConnectContract.PLAYBACK_PAUSE)
    fun toggle() = if (state?.playing == true) pause() else play()
    fun next() = command(AuraConnectContract.PLAYBACK_NEXT)
    fun previous() = command(AuraConnectContract.PLAYBACK_PREVIOUS)
    fun seek(positionMs: Long) = command(AuraConnectContract.PLAYBACK_SEEK, mapOf("positionMs" to positionMs.coerceAtLeast(0)))
    fun shuffle(on: Boolean) = command(AuraConnectContract.PLAYBACK_SHUFFLE, mapOf("on" to on))
    fun repeat(on: Boolean) = repeatMode(if (on) AuraRepeatMode.ALL else AuraRepeatMode.OFF)
    fun repeatMode(mode: String) {
        val normalized = AuraRepeatMode.normalize(mode, null)
        command(AuraConnectContract.PLAYBACK_REPEAT, mapOf("on" to (normalized != AuraRepeatMode.OFF), "mode" to normalized))
    }
    fun remove(index: Int) = command(AuraConnectContract.QUEUE_REMOVE, mapOf("index" to index))
    fun clearUpcoming() = command(AuraConnectContract.QUEUE_CLEAR)

    private fun command(op: String, args: Map<String, Any?> = emptyMap()) {
        val id = target ?: return
        send(id, op, args) { }
    }

    private fun send(id: String, op: String, args: Map<String, Any?>, onDone: (CommandResult) -> Unit) {
        connect.call(id, op, args) { result ->
            if (result.ok && id == target) publish(parse(id, result.data))
            onDone(result)
        }
    }

    private fun publish(s: State?) {
        state = s
        onState(s)
    }

    companion object {
        fun parse(deviceId: String, data: Map<String, Any?>): State {
            fun str(k: String) = data[k] as? String ?: ""
            fun num(k: String) = (data[k] as? Number)?.toLong() ?: 0L
            val rows = (data["queue"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
            val repeatMode = AuraRepeatMode.normalize(data["repeatMode"] as? String, data["repeat"] as? Boolean)
            return State(
                deviceId = deviceId, title = str("title"), artist = str("artist"), album = str("album"), cover = str("cover"),
                playing = data["playing"] as? Boolean ?: false, positionMs = num("positionMs"), durationMs = num("durationMs"),
                shuffle = data["shuffle"] as? Boolean ?: false, repeat = repeatMode != AuraRepeatMode.OFF,
                index = (data["index"] as? Number)?.toInt() ?: -1,
                queue = rows.map { QueueItem(it["id"] as? String ?: "", it["title"] as? String ?: "", it["artist"] as? String ?: "", it["cover"] as? String ?: "") },
                message = data["message"] as? String, auraplay = (data["auraplay"] as? Number)?.toInt() ?: 1,
                receivedAtMs = System.currentTimeMillis(),
                repeatMode = repeatMode,
            )
        }
    }
}
