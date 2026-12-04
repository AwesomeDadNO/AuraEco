package no.aura.connect.registry

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import no.aura.connect.model.ConnectedPeer
import no.aura.connect.model.DeviceInfo
import no.aura.connect.model.Envelope

/**
 * Contract implemented by every AuraConnect feature module
 * (`sync`, `play`, `remote`, `backup`, `music`, `media`, or future modules like `sports`).
 *
 * Modules contain pure data contracts and message handlers — never raw sockets, pairing,
 * or encryption code.
 */
interface AuraModule {
    /** Unique namespace routed via [Envelope.module], e.g. `"sync"`, `"play"`, `"remote"`. */
    val id: String

    /** Capabilities advertised in the `system.hello` handshake, e.g. `setOf("sync.profiles", "auth.deezer")`. */
    val capabilities: Set<String>

    /** Called when this module is registered on an [no.aura.connect.AuraConnectNode]. */
    fun onAttach(context: AuraModuleContext) {}

    /** Called whenever a paired peer completes handshake and joins the encrypted mesh. */
    suspend fun onPeerConnected(peer: ConnectedPeer) {}

    /**
     * Handle an inbound [Envelope] routed to this module.
     * Return a non-null reply [Envelope] to answer request/response calls, or `null` for fire-and-forget.
     */
    suspend fun handle(envelope: Envelope): Envelope?

    /** Called when the parent node stops. */
    fun onDetach() {}
}

/**
 * Messaging and node context provided to every attached [AuraModule].
 */
interface AuraModuleContext {
    /** Identity of the local node hosting this module. */
    val localDevice: DeviceInfo

    /** Live list of authenticated connected peers. */
    val connectedPeers: StateFlow<List<ConnectedPeer>>

    /** Coroutine scope tied to the node lifecycle. */
    val scope: CoroutineScope

    /** Send a fire-and-forget encrypted [Envelope] to a peer, `"core"`, or `"broadcast"`. */
    suspend fun send(envelope: Envelope): Boolean

    /** Send a request [Envelope] and await the correlated reply (`replyTo == envelope.id`). */
    suspend fun request(envelope: Envelope, timeoutMs: Long = 10_000L): Envelope?

    /** Convenience helper to broadcast an [Envelope] to every connected peer. */
    suspend fun broadcast(module: String, action: String, payload: kotlinx.serialization.json.JsonElement): Int
}
