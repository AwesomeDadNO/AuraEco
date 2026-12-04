package no.aura.connect.modules.play

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.model.AuraJson
import no.aura.connect.model.Envelope
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.util.currentTimeMillis

@Serializable
data class PlayMediaItem(
    val id: String,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationMs: Long = 0L,
    val coverUrl: String? = null,
    val streamUrl: String? = null,
    val source: String = "catalog",
    val sourceRef: String? = null,
)

/**
 * Coordinated multi-speaker playback timing schedule anchored to a clock master (`CORE` or sender).
 * Each receiving speaker computes its exact local start time using its measured [clockOffsetMs]
 * and local DAC/ALSA/PipeWire [hardwareLatencyMs] so multiple rooms stay phase-aligned.
 */
@Serializable
data class SyncPlaybackSchedule(
    val groupId: String,
    val masterDeviceId: String,
    val startAtMasterTimeMs: Long,
    val syncMode: String = SYNC_MODE_MULTIROOM,
) {
    /**
     * Convert [startAtMasterTimeMs] (in master clock epoch ms) to the local monotonic/wall epoch ms
     * at which this speaker should begin feeding samples to its audio hardware.
     *
     * `clockOffsetMs = masterTime - localTime`, so `localTarget = masterTarget - clockOffsetMs - hardwareLatencyMs`.
     */
    fun localStartTimeMs(clockOffsetMs: Long, hardwareLatencyMs: Int): Long =
        startAtMasterTimeMs - clockOffsetMs - hardwareLatencyMs.toLong()

    companion object {
        const val SYNC_MODE_MULTIROOM: String = "SYNCED_MULTIROOM"
        const val SYNC_MODE_MULTIZONE: String = "MULTI_ZONE"
    }
}

@Serializable
data class CastRequest(
    val items: List<PlayMediaItem>,
    val startIndex: Int = 0,
    val positionMs: Long = 0L,
    val autoPlay: Boolean = true,
    val syncSchedule: SyncPlaybackSchedule? = null,
)

@Serializable
enum class PlayAction {
    PLAY,
    PAUSE,
    TOGGLE,
    NEXT,
    PREVIOUS,
    SEEK,
    SET_VOLUME,
    SET_SHUFFLE,
    SET_REPEAT,
    QUEUE_ADD,
    QUEUE_REMOVE,
    QUEUE_MOVE,
    QUEUE_CLEAR,
}

@Serializable
enum class RepeatModeWire {
    OFF,
    ALL,
    ONE,
}

@Serializable
data class PlayCommand(
    val action: PlayAction,
    val positionMs: Long? = null,
    val volume: Float? = null,
    val shuffle: Boolean? = null,
    val repeatMode: RepeatModeWire? = null,
    val item: PlayMediaItem? = null,
    val playNext: Boolean = false,
    val fromIndex: Int? = null,
    val toIndex: Int? = null,
)

@Serializable
data class PlaybackState(
    val deviceId: String,
    val playing: Boolean = false,
    val currentItem: PlayMediaItem? = null,
    val queue: List<PlayMediaItem> = emptyList(),
    val currentIndex: Int = 0,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val volume: Float = 1.0f,
    val shuffle: Boolean = false,
    val repeatMode: RepeatModeWire = RepeatModeWire.OFF,
    val updatedAtMs: Long = currentTimeMillis(),
)

data class IncomingCastEvent(
    val senderId: String,
    val request: CastRequest,
)

data class IncomingPlayCommandEvent(
    val senderId: String,
    val command: PlayCommand,
)

/**
 * AuraPlay module (`play.*`):
 * Unified casting, queue control, and live playback state synchronization over AuraConnect.
 */
class AuraPlayModule(
    private val isReceiver: Boolean = true,
    private val isController: Boolean = true,
    private val localStateProvider: (() -> PlaybackState?)? = null,
    private val onCast: (suspend (senderId: String, request: CastRequest) -> Unit)? = null,
    private val onCommand: (suspend (senderId: String, command: PlayCommand) -> Unit)? = null,
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = buildSet {
        if (isReceiver) add("play.receiver")
        if (isController) add("play.controller")
    }

    private var ctx: AuraModuleContext? = null

    private val _remoteStates = MutableStateFlow<Map<String, PlaybackState>>(emptyMap())
    val remoteStates: StateFlow<Map<String, PlaybackState>> = _remoteStates.asStateFlow()

    private val _incomingCasts = MutableSharedFlow<IncomingCastEvent>(extraBufferCapacity = 32)
    val incomingCasts: SharedFlow<IncomingCastEvent> = _incomingCasts.asSharedFlow()

    private val _incomingCommands = MutableSharedFlow<IncomingPlayCommandEvent>(extraBufferCapacity = 64)
    val incomingCommands: SharedFlow<IncomingPlayCommandEvent> = _incomingCommands.asSharedFlow()

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    /** Cast a track or queue to [targetId] (routed directly or via AuraCore). */
    suspend fun cast(targetId: String, request: CastRequest): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_CAST,
                payload = request,
            )
        )
    }

    /**
     * Cast synchronized audio simultaneously to one or more AuraSpeaker / receiver nodes.
     * Schedules a shared future master timestamp (`now + leadTimeMs`) so every speaker starts in phase.
     */
    suspend fun castToGroup(
        targetDeviceIds: List<String>,
        groupId: String,
        items: List<PlayMediaItem>,
        startIndex: Int = 0,
        positionMs: Long = 0L,
        autoPlay: Boolean = true,
        leadTimeMs: Long = 450L,
        masterDeviceId: String? = null,
        masterClockNowMs: Long = currentTimeMillis(),
        syncMode: String = SyncPlaybackSchedule.SYNC_MODE_MULTIROOM,
    ): Int {
        val context = ctx ?: return 0
        if (targetDeviceIds.isEmpty() || items.isEmpty()) return 0
        val schedule = SyncPlaybackSchedule(
            groupId = groupId,
            masterDeviceId = masterDeviceId ?: context.localDevice.id,
            startAtMasterTimeMs = masterClockNowMs + leadTimeMs.coerceAtLeast(0L),
            syncMode = syncMode,
        )
        val req = CastRequest(
            items = items,
            startIndex = startIndex,
            positionMs = positionMs,
            autoPlay = autoPlay,
            syncSchedule = schedule,
        )
        var sentCount = 0
        for (targetId in targetDeviceIds.distinct()) {
            if (cast(targetId, req)) sentCount++
        }
        return sentCount
    }

    /** Send a remote playback or queue command to [targetId]. */
    suspend fun sendCommand(targetId: String, command: PlayCommand): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_COMMAND,
                payload = command,
            )
        )
    }

    /** Publish this node's live [PlaybackState] to [targetId] (defaults to broadcast). */
    suspend fun publishState(state: PlaybackState, targetId: String = Envelope.TARGET_BROADCAST): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_STATE,
                payload = state,
            )
        )
    }

    /** Request the current [PlaybackState] snapshot from [targetId]. */
    suspend fun requestState(targetId: String): PlaybackState? {
        val context = ctx ?: return null
        val req = Envelope(
            senderId = context.localDevice.id,
            targetId = targetId,
            module = MODULE_ID,
            action = ACTION_REQUEST_STATE,
        )
        val reply = context.request(req) ?: return null
        val state = runCatching { reply.decodePayload<PlaybackState>() }.getOrNull() ?: return null
        updateRemoteState(state)
        return state
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_CAST -> {
                val req = runCatching { envelope.decodePayload<CastRequest>() }.getOrNull() ?: return null
                _incomingCasts.emit(IncomingCastEvent(envelope.senderId, req))
                onCast?.invoke(envelope.senderId, req)
                localStateProvider?.invoke()?.let { state ->
                    publishState(state, targetId = envelope.senderId)
                }
                null
            }

            ACTION_COMMAND -> {
                val cmd = runCatching { envelope.decodePayload<PlayCommand>() }.getOrNull() ?: return null
                _incomingCommands.emit(IncomingPlayCommandEvent(envelope.senderId, cmd))
                onCommand?.invoke(envelope.senderId, cmd)
                localStateProvider?.invoke()?.let { state ->
                    publishState(state, targetId = envelope.senderId)
                }
                null
            }

            ACTION_STATE -> {
                val state = runCatching { envelope.decodePayload<PlaybackState>() }.getOrNull() ?: return null
                updateRemoteState(state)
                null
            }

            ACTION_REQUEST_STATE -> {
                val state = localStateProvider?.invoke() ?: return null
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = ACTION_STATE,
                    payload = AuraJson.encodeToJsonElement(state),
                )
            }

            else -> null
        }
    }

    private fun updateRemoteState(state: PlaybackState) {
        val next = LinkedHashMap(_remoteStates.value)
        next[state.deviceId] = state
        _remoteStates.value = next
    }

    companion object {
        const val MODULE_ID: String = "play"
        const val ACTION_CAST: String = "cast"
        const val ACTION_COMMAND: String = "command"
        const val ACTION_STATE: String = "state"
        const val ACTION_REQUEST_STATE: String = "requestState"
    }
}
