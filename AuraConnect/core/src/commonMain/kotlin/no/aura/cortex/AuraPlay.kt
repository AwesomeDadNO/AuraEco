package no.aura.cortex

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.compat.ConcurrentHashMap
import no.aura.compat.System
import no.aura.compat.synchronized

// =====================================================================================
// AuraPlay v2 – casting music from a controller (AuraAmp, AuraBox on a pad/desktop) to a receiver (AuraBox / AuraOS).
//
//  Controller                               Receiver
//  ──────────                               ────────
//  playback.handoff {track, upcoming,  ──►  replaces its queue, starts at positionMs
//                    positionMs}
//  play.subscribe {leaseMs}            ──►  remembers the controller until the lease ends
//                                      ◄──  play.state {snapshot}   on every change (coalesced)
//  (local file)                        ◄──  media.open {sourceRef}  → {url}  short-lived link, receiver's IP only
//  playback.* / queue.*                ──►  AuraPlaybackCommandHandler (seek, shuffle, repeat, queue edits …)
//
// Everything runs over the existing AuraConnect session (paired, encrypted). Track objects stay metadata-only.
// =====================================================================================

/** Where a cast track's audio lives. The receiver resolves it with its own access, or falls back to [CATALOG]. */
object AuraPlaySource {
    const val DEEZER = "deezer"
    const val LOCAL = "local"
    const val PLEX = "plex"
    const val JELLYFIN = "jellyfin"
    const val EMBY = "emby"
    const val AMC = "amc"
    /** No playable source of its own: match on ISRC / artist + title. */
    const val CATALOG = "catalog"
    val ALL = setOf(DEEZER, LOCAL, PLEX, JELLYFIN, EMBY, AMC, CATALOG)
}

/**
 * Receiver side: keeps the controllers that subscribed and pushes the player's snapshot to them.
 * Call [changed] with a fresh snapshot (taken on the player's own thread) whenever the state changes; pushes are
 * coalesced to at most one per [minIntervalMs] and always carry the latest snapshot.
 * [snapshot] is only used to answer play.subscribe, on AuraConnect's callback thread.
 */
class AuraPlayEvents(
    private val connect: AuraConnect,
    private val snapshot: () -> Map<String, Any?>?,
    private val minIntervalMs: Long = 300,
) {
    private val subscribers = ConcurrentHashMap<String, Long>() // deviceId -> lease end (ms)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val lock = Any()
    private var pending: Job? = null
    private var lastPush = 0L
    private var latest: Map<String, Any?>? = null

    /** Registers play.subscribe / play.unsubscribe. [allowed] can refuse a device (e.g. wrong profile). */
    fun register(allowed: (CommandContext) -> Boolean = { true }) {
        connect.registerSimpleCommand(AuraConnectContract.PLAY_SUBSCRIBE, Permission.PLAYBACK_STATUS) { ctx ->
            if (!allowed(ctx)) throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Not available for this profile")
            val lease = ((ctx.args["leaseMs"] as? Number)?.toLong() ?: DEFAULT_LEASE_MS).coerceIn(10_000L, MAX_LEASE_MS)
            subscribers[ctx.device.deviceId] = System.currentTimeMillis() + lease
            mapOf("leaseMs" to lease, "auraplay" to AuraConnectContract.AURAPLAY_VERSION) + (snapshot() ?: emptyMap())
        }
        connect.registerSimpleCommand(AuraConnectContract.PLAY_UNSUBSCRIBE, Permission.PLAYBACK_STATUS) { ctx ->
            subscribers.remove(ctx.device.deviceId)
            emptyMap()
        }
    }

    fun unregister() {
        connect.unregisterCommand(AuraConnectContract.PLAY_SUBSCRIBE)
        connect.unregisterCommand(AuraConnectContract.PLAY_UNSUBSCRIBE)
        subscribers.clear()
    }

    val hasSubscribers: Boolean get() = subscribers.isNotEmpty()

    /** The player changed (track, play/pause, seek, queue …): push [state] soon. */
    fun changed(state: Map<String, Any?>) = synchronized(lock) {
        latest = state
        if (subscribers.isEmpty() || pending?.isActive == true) return@synchronized
        val wait = (lastPush + minIntervalMs - System.currentTimeMillis()).coerceAtLeast(0L)
        pending = scope.launch {
            if (wait > 0) delay(wait)
            val state = synchronized(lock) { lastPush = System.currentTimeMillis(); latest }
            if (state != null) push(state)
        }
    }

    private fun push(state: Map<String, Any?>) {
        val now = System.currentTimeMillis()
        subscribers.entries.toList().forEach { (deviceId, leaseEnd) ->
            if (leaseEnd < now) { subscribers.remove(deviceId); return@forEach }
            connect.call(deviceId, AuraConnectContract.PLAY_STATE, state) { result ->
                // A controller that went away or no longer trusts us stops getting pushes.
                if (!result.ok && result.error in setOf(CallError.NOT_PAIRED, CallError.DENIED, CallError.UNKNOWN_OPERATION)) {
                    subscribers.remove(deviceId)
                }
            }
        }
    }

    companion object {
        const val DEFAULT_LEASE_MS = 5 * 60_000L
        const val MAX_LEASE_MS = 15 * 60_000L
    }
}

/**
 * Controller side: receives the receiver's pushed state and keeps the subscription alive while casting.
 * Only the device we are subscribed to may push state; anything else is refused.
 * Renews aggressively with fast reconnect backoff so brief Wi-Fi sleep or power-saving hiccups recover automatically.
 */
class AuraPlayController(
    private val connect: AuraConnect,
    private val onState: (deviceId: String, state: Map<String, Any?>) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @kotlin.concurrent.Volatile private var target: String? = null
    private var renewer: Job? = null

    fun register() {
        connect.registerSimpleCommand(AuraConnectContract.PLAY_STATE, null) { ctx ->
            if (ctx.device.deviceId != target) throw AuraConnectCommandException(CallError.NOT_ALLOWED, "Not subscribed")
            onState(ctx.device.deviceId, ctx.args)
            emptyMap()
        }
    }

    /** Subscribe to [deviceId]'s state, renewing the lease until [stop]. [onFirst] gets the immediate snapshot. */
    fun follow(deviceId: String, onFirst: (Boolean) -> Unit = {}) {
        stop()
        target = deviceId
        startRenewer(deviceId, onFirst)
    }

    /** Immediately reconnect and renew the active subscription (e.g. after a Wi-Fi change or wakeup). */
    fun renewNow() {
        val deviceId = target ?: return
        renewer?.cancel()
        connect.connect(deviceId)
        startRenewer(deviceId) { }
    }

    private fun startRenewer(deviceId: String, onFirst: (Boolean) -> Unit) {
        renewer = scope.launch {
            var first = true
            var failures = 0
            while (isActive && target == deviceId) {
                val reply = CompletableDeferred<CommandResult>()
                connect.call(deviceId, AuraConnectContract.PLAY_SUBSCRIBE, mapOf("leaseMs" to LEASE_MS)) { result ->
                    reply.complete(result)
                }
                val result = withTimeoutOrNull(SUBSCRIBE_TIMEOUT_MS) { reply.await() }
                val ok = result?.ok == true
                if (ok) {
                    failures = 0
                    onState(deviceId, result!!.data)
                } else {
                    failures++
                    // Re-establish the session so the next attempt succeeds as soon as the link is back.
                    if (result == null || result.error in setOf(CallError.UNREACHABLE, CallError.TIMEOUT)) {
                        connect.connect(deviceId)
                    }
                }
                if (first) {
                    first = false
                    onFirst(ok)
                }
                val nextDelay = if (ok) {
                    RENEW_INTERVAL_MS
                } else if (result?.error == CallError.UNKNOWN_OPERATION) {
                    // Older v1 receiver without play.subscribe: no need to hammer it.
                    LEASE_MS
                } else {
                    when (failures) {
                        1 -> 3_000L
                        2 -> 5_000L
                        3 -> 10_000L
                        else -> 15_000L
                    }
                }
                delay(nextDelay)
            }
        }
    }

    fun stop() {
        renewer?.cancel()
        renewer = null
        val previous = target
        target = null
        if (previous != null) connect.call(previous, AuraConnectContract.PLAY_UNSUBSCRIBE) { }
    }

    companion object {
        const val LEASE_MS = 3 * 60_000L
        const val RENEW_INTERVAL_MS = 45_000L
        private const val SUBSCRIBE_TIMEOUT_MS = 10_000L
    }
}
