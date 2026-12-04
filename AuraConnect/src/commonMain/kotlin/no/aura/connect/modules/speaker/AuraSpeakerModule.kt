package no.aura.connect.modules.speaker

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.model.AuraJson
import no.aura.connect.model.ConnectedPeer
import no.aura.connect.model.Envelope
import no.aura.connect.model.NodeRole
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext
import no.aura.connect.util.currentTimeMillis

@Serializable
enum class AudioOutputKind(val capabilityName: String) {
    JACK_3_5MM("audio.jack"),
    OPTICAL_SPDIF("audio.optical"),
    HDMI("audio.hdmi"),
    USB_DAC("audio.usb_dac"),
    BLUETOOTH("audio.bluetooth"),
    INTERNAL("audio.internal"),
}

@Serializable
enum class SpeakerSyncMode {
    /** Independent streams / playback per speaker node (multi-zone). */
    MULTI_ZONE,

    /** Phase-aligned synchronized audio across all members of a group using clock master timestamps. */
    SYNCED_MULTIROOM,
}

@Serializable
data class AudioOutputDescriptor(
    val id: String,
    val name: String,
    val kind: AudioOutputKind,
    val supportedSampleRatesHz: List<Int> = listOf(44_100, 48_000, 96_000),
    val maxBitDepth: Int = 24,
    val active: Boolean = false,
    val hardwareLatencyMs: Int = 35,
)

@Serializable
data class SpeakerStatus(
    val deviceId: String,
    val displayName: String,
    val roomId: String? = null,
    val groupId: String? = null,
    val configured: Boolean = false,
    val standby: Boolean = false,
    val volume: Float = 0.75f,
    val muted: Boolean = false,
    val activeOutputId: String? = null,
    val outputs: List<AudioOutputDescriptor> = emptyList(),
    /** Combined hardware + user-calibrated output delay in milliseconds. */
    val latencyMs: Int = 35,
    /** Measured offset against clock master (`masterTimeMs - localTimeMs`). */
    val clockOffsetMs: Long = 0L,
    val playing: Boolean = false,
    val currentTitle: String? = null,
    val updatedAtMs: Long = currentTimeMillis(),
) {
    val activeOutput: AudioOutputDescriptor?
        get() = outputs.firstOrNull { it.id == activeOutputId } ?: outputs.firstOrNull { it.active }
}

@Serializable
data class SpeakerConfigureRequest(
    val displayName: String? = null,
    val roomId: String? = null,
    val groupId: String? = null,
    val activeOutputId: String? = null,
    val volume: Float? = null,
    val muted: Boolean? = null,
    val standby: Boolean? = null,
    val latencyOffsetMs: Int? = null,
    val configured: Boolean? = null,
)

@Serializable
data class SpeakerGroup(
    val id: String,
    val name: String,
    val memberDeviceIds: List<String>,
    val masterDeviceId: String,
    val syncMode: SpeakerSyncMode = SpeakerSyncMode.SYNCED_MULTIROOM,
    val updatedAtMs: Long = currentTimeMillis(),
)

@Serializable
data class SpeakerListResponse(
    val speakers: List<SpeakerStatus> = emptyList(),
    val groups: List<SpeakerGroup> = emptyList(),
)

@Serializable
data class ClockSyncRequest(
    val clientSendTimeMs: Long,
)

@Serializable
data class ClockSyncResponse(
    val masterDeviceId: String,
    val clientSendTimeMs: Long,
    val serverReceiveTimeMs: Long,
    val serverSendTimeMs: Long,
)

data class ClockSyncMeasurement(
    val masterDeviceId: String,
    val clockOffsetMs: Long,
    val roundTripMs: Long,
)

/**
 * AuraSpeaker module (`speaker.*`):
 * Dedicated multi-zone and synchronized multi-room speaker node support over AuraConnect.
 *
 * Supports:
 *  - Headless Pi/Linux audio nodes announcing physical outputs (3.5mm Jack, Optical/SPDIF, HDMI, USB DAC)
 *  - Zero-display onboarding (`configured = false` -> PIN pair -> `speaker.configure` with name/room/output)
 *  - Per-speaker volume, mute, standby, and latency calibration (`speaker.configure` / `speaker.status`)
 *  - Multi-speaker grouping (`MULTI_ZONE` vs `SYNCED_MULTIROOM`)
 *  - 4-timestamp NTP-style clock offset measurement (`speaker.clockSync`) against clock master (`CORE` or sender)
 */
class AuraSpeakerModule(
    private val isSink: Boolean = false,
    private val isController: Boolean = true,
    initialLocalStatus: SpeakerStatus? = null,
    private val clockProvider: () -> Long = ::currentTimeMillis,
    private val onConfigureSink: (suspend (SpeakerConfigureRequest, SpeakerStatus) -> SpeakerStatus)? = null,
) : AuraModule {

    override val id: String = MODULE_ID

    private var ctx: AuraModuleContext? = null

    private val _localStatus = MutableStateFlow(initialLocalStatus)
    val localStatus: StateFlow<SpeakerStatus?> = _localStatus.asStateFlow()

    private val _speakers = MutableStateFlow<Map<String, SpeakerStatus>>(
        if (initialLocalStatus != null) mapOf(initialLocalStatus.deviceId to initialLocalStatus) else emptyMap()
    )
    val speakers: StateFlow<Map<String, SpeakerStatus>> = _speakers.asStateFlow()

    private val _groups = MutableStateFlow<Map<String, SpeakerGroup>>(emptyMap())
    val groups: StateFlow<Map<String, SpeakerGroup>> = _groups.asStateFlow()

    override val capabilities: Set<String>
        get() = buildSet {
            if (isSink) {
                add("speaker.sink")
                add("speaker.multiroom")
                _localStatus.value?.outputs?.forEach { add(it.kind.capabilityName) }
            }
            if (isController) {
                add("speaker.controller")
            }
            add("speaker.clock")
        }

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    /** Publish this speaker sink's live [SpeakerStatus] to `CORE` or broadcast to controllers. */
    suspend fun publishLocalStatus(
        status: SpeakerStatus? = _localStatus.value,
        targetId: String = Envelope.TARGET_BROADCAST,
    ): Boolean {
        val current = status ?: return false
        _localStatus.value = current
        recordSpeaker(current)
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_STATUS,
                payload = current,
            )
        )
    }

    /** Query a peer or `CORE` for all known speakers and multi-room groups. */
    suspend fun listSpeakers(targetId: String = Envelope.TARGET_CORE): SpeakerListResponse? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_LIST,
            )
        ) ?: return null
        val resp = runCatching { reply.decodePayload<SpeakerListResponse>() }.getOrNull() ?: return null
        resp.speakers.forEach(::recordSpeaker)
        resp.groups.forEach(::recordGroup)
        return resp
    }

    /** Configure a remote speaker node (name, room, physical output, volume, mute, standby, latency). */
    suspend fun configureSpeaker(targetDeviceId: String, request: SpeakerConfigureRequest): SpeakerStatus? {
        val context = ctx ?: return null
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetDeviceId,
                module = MODULE_ID,
                action = ACTION_CONFIGURE,
                payload = request,
            )
        ) ?: return null
        val updated = runCatching { reply.decodePayload<SpeakerStatus>() }.getOrNull() ?: return null
        recordSpeaker(updated)
        return updated
    }

    /** Create or update a multi-speaker group (`MULTI_ZONE` or `SYNCED_MULTIROOM`) and broadcast it. */
    suspend fun upsertGroup(group: SpeakerGroup): Boolean {
        recordGroup(group)
        val context = ctx ?: return false
        val targets = buildSet {
            add(Envelope.TARGET_BROADCAST)
            addAll(group.memberDeviceIds)
        }
        var sentAny = false
        for (target in targets) {
            if (target == context.localDevice.id) continue
            if (context.send(
                    Envelope.create(
                        senderId = context.localDevice.id,
                        targetId = target,
                        module = MODULE_ID,
                        action = ACTION_GROUP,
                        payload = group,
                    )
                )
            ) {
                sentAny = true
            }
        }
        return sentAny
    }

    /**
     * Perform an NTP-style 4-timestamp round-trip clock sync against [masterDeviceId] (default `"core"`).
     * Stores the resulting [ClockSyncMeasurement.clockOffsetMs] on this speaker's local status.
     */
    suspend fun syncClock(masterDeviceId: String = Envelope.TARGET_CORE): ClockSyncMeasurement? {
        val context = ctx ?: return null
        val t1 = clockProvider()
        val reply = context.request(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = masterDeviceId,
                module = MODULE_ID,
                action = ACTION_CLOCK_SYNC,
                payload = ClockSyncRequest(clientSendTimeMs = t1),
            )
        ) ?: return null
        val t4 = clockProvider()
        val resp = runCatching { reply.decodePayload<ClockSyncResponse>() }.getOrNull() ?: return null
        val t2 = resp.serverReceiveTimeMs
        val t3 = resp.serverSendTimeMs

        // Standard NTP offset & RTT formulas:
        //   offset = ((t2 - t1) + (t3 - t4)) / 2  (masterTime - localTime)
        //   rtt    = (t4 - t1) - (t3 - t2)
        val offsetMs = ((t2 - t1) + (t3 - t4)) / 2L
        val rttMs = ((t4 - t1) - (t3 - t2)).coerceAtLeast(0L)

        _localStatus.value?.let { cur ->
            val updated = cur.copy(clockOffsetMs = offsetMs, updatedAtMs = clockProvider())
            _localStatus.value = updated
            recordSpeaker(updated)
        }
        return ClockSyncMeasurement(
            masterDeviceId = resp.masterDeviceId,
            clockOffsetMs = offsetMs,
            roundTripMs = rttMs,
        )
    }

    override suspend fun onPeerConnected(peer: ConnectedPeer) {
        val context = ctx ?: return
        if (isSink) {
            // Announce our hardware outputs & status whenever we connect to CORE or a controller
            publishLocalStatus(targetId = peer.device.id)
            if (peer.device.role == NodeRole.CORE) {
                syncClock(masterDeviceId = peer.device.id)
            }
        } else if (peer.device.role == NodeRole.CORE && isController) {
            listSpeakers(targetId = peer.device.id)
        }
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        val context = ctx ?: return null
        return when (envelope.action) {
            ACTION_STATUS -> {
                val status = runCatching { envelope.decodePayload<SpeakerStatus>() }.getOrNull() ?: return null
                recordSpeaker(status)
                // If CORE received a speaker status update, fan it out to all other connected controllers
                if (context.localDevice.role == NodeRole.CORE) {
                    val payload = AuraJson.encodeToJsonElement(status)
                    for (peer in context.connectedPeers.value) {
                        if (peer.device.id == envelope.senderId) continue
                        context.send(
                            Envelope(
                                senderId = context.localDevice.id,
                                targetId = peer.device.id,
                                module = MODULE_ID,
                                action = ACTION_STATUS,
                                payload = payload,
                            )
                        )
                    }
                }
                null
            }

            ACTION_LIST -> {
                val resp = SpeakerListResponse(
                    speakers = _speakers.value.values.toList(),
                    groups = _groups.value.values.toList(),
                )
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_LIST.reply",
                    payload = AuraJson.encodeToJsonElement(resp),
                )
            }

            ACTION_CONFIGURE -> {
                if (!isSink) return null
                val req = runCatching { envelope.decodePayload<SpeakerConfigureRequest>() }.getOrNull() ?: return null
                val cur = _localStatus.value ?: SpeakerStatus(
                    deviceId = context.localDevice.id,
                    displayName = context.localDevice.name,
                )
                val updatedOutputs = if (req.activeOutputId != null) {
                    cur.outputs.map { it.copy(active = it.id == req.activeOutputId) }
                } else {
                    cur.outputs
                }
                val selectedOut = updatedOutputs.firstOrNull { it.active }
                val base = cur.copy(
                    displayName = req.displayName?.takeIf { it.isNotBlank() } ?: cur.displayName,
                    roomId = req.roomId ?: cur.roomId,
                    groupId = req.groupId ?: cur.groupId,
                    activeOutputId = req.activeOutputId ?: cur.activeOutputId,
                    outputs = updatedOutputs,
                    volume = req.volume?.coerceIn(0f, 1f) ?: cur.volume,
                    muted = req.muted ?: cur.muted,
                    standby = req.standby ?: cur.standby,
                    latencyMs = req.latencyOffsetMs ?: selectedOut?.hardwareLatencyMs ?: cur.latencyMs,
                    configured = req.configured ?: true,
                    updatedAtMs = clockProvider(),
                )
                val finalStatus = onConfigureSink?.invoke(req, base) ?: base
                _localStatus.value = finalStatus
                recordSpeaker(finalStatus)
                // Also broadcast updated status to CORE/other controllers
                publishLocalStatus(finalStatus, targetId = Envelope.TARGET_BROADCAST)
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_CONFIGURE.reply",
                    payload = AuraJson.encodeToJsonElement(finalStatus),
                )
            }

            ACTION_GROUP -> {
                val group = runCatching { envelope.decodePayload<SpeakerGroup>() }.getOrNull() ?: return null
                recordGroup(group)
                if (isSink && context.localDevice.id in group.memberDeviceIds) {
                    _localStatus.value?.let { cur ->
                        val updated = cur.copy(groupId = group.id, updatedAtMs = clockProvider())
                        _localStatus.value = updated
                        recordSpeaker(updated)
                    }
                }
                null
            }

            ACTION_CLOCK_SYNC -> {
                val recvTime = clockProvider()
                val req = runCatching { envelope.decodePayload<ClockSyncRequest>() }.getOrNull() ?: return null
                val sendTime = clockProvider()
                envelope.reply(
                    fromDeviceId = context.localDevice.id,
                    action = "$ACTION_CLOCK_SYNC.reply",
                    payload = AuraJson.encodeToJsonElement(
                        ClockSyncResponse(
                            masterDeviceId = context.localDevice.id,
                            clientSendTimeMs = req.clientSendTimeMs,
                            serverReceiveTimeMs = recvTime,
                            serverSendTimeMs = sendTime,
                        )
                    ),
                )
            }

            else -> null
        }
    }

    private fun recordSpeaker(status: SpeakerStatus) {
        val next = LinkedHashMap(_speakers.value)
        next[status.deviceId] = status
        _speakers.value = next
    }

    private fun recordGroup(group: SpeakerGroup) {
        val next = LinkedHashMap(_groups.value)
        next[group.id] = group
        _groups.value = next
    }

    companion object {
        const val MODULE_ID: String = "speaker"
        const val ACTION_LIST: String = "list"
        const val ACTION_STATUS: String = "status"
        const val ACTION_CONFIGURE: String = "configure"
        const val ACTION_GROUP: String = "group"
        const val ACTION_CLOCK_SYNC: String = "clockSync"
    }
}
