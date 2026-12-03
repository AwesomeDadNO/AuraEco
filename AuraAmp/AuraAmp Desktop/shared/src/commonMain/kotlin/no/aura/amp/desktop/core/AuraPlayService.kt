package no.aura.amp.desktop.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.aura.amp.desktop.model.RepeatMode
import no.aura.amp.desktop.model.TrackItem

data class AuraPlayDevice(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val type: String = "TV",
    val isPaired: Boolean = false,
    val isConnected: Boolean = false,
)

data class AuraPlayQueueItem(
    val id: String,
    val title: String,
    val artist: String,
    val coverUrl: String = "",
)

data class AuraPlayRemoteState(
    val deviceId: String = "",
    val deviceName: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String = "",
    val coverUrl: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val playing: Boolean = false,
    val active: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.OFF,
    val index: Int = -1,
    val queueItems: List<AuraPlayQueueItem> = emptyList(),
    val auraplayVersion: Int = 2,
    val updatedAtMs: Long = 0L,
)

enum class AuraPlayPhase {
    IDLE,
    SCANNING,
    CONNECTING,
    CONFIRM_SAS,
    AWAITING_APPROVAL,
    CONNECTED,
    FAILED,
}

data class PendingSasPrompt(
    val deviceName: String,
    val sasCode: String,
    val isIncoming: Boolean = false,
)

interface AuraPlayGateway {
    val pairedDevices: StateFlow<List<AuraPlayDevice>>
    val discoveredDevices: StateFlow<List<AuraPlayDevice>>
    val connectedDevice: StateFlow<AuraPlayDevice?>
    val remoteState: StateFlow<AuraPlayRemoteState?>
    val phase: StateFlow<AuraPlayPhase>
    val statusMessage: StateFlow<String?>
    val pendingSas: StateFlow<PendingSasPrompt?>

    fun start()
    fun scan()
    fun pairDevice(device: AuraPlayDevice, code: String = "")
    fun confirmSas(matches: Boolean)
    fun connectPaired(deviceId: String)
    fun disconnectRemote(pauseRemote: Boolean = true)
    fun forgetDevice(deviceId: String)
    fun handoffQueue(tracks: List<TrackItem>, startIndex: Int = 0, positionMs: Long = 0L)
    fun play()
    fun pause()
    fun togglePlay()
    fun next()
    fun previous()
    fun seekTo(positionMs: Long)
    fun setShuffle(enabled: Boolean)
    fun setRepeatMode(mode: RepeatMode)
    fun removeFromQueue(index: Int)
    fun stop()
}

object NoOpAuraPlayGateway : AuraPlayGateway {
    private val _paired = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val pairedDevices: StateFlow<List<AuraPlayDevice>> = _paired.asStateFlow()
    private val _discovered = MutableStateFlow<List<AuraPlayDevice>>(emptyList())
    override val discoveredDevices: StateFlow<List<AuraPlayDevice>> = _discovered.asStateFlow()
    private val _connected = MutableStateFlow<AuraPlayDevice?>(null)
    override val connectedDevice: StateFlow<AuraPlayDevice?> = _connected.asStateFlow()
    private val _remote = MutableStateFlow<AuraPlayRemoteState?>(null)
    override val remoteState: StateFlow<AuraPlayRemoteState?> = _remote.asStateFlow()
    private val _phase = MutableStateFlow(AuraPlayPhase.IDLE)
    override val phase: StateFlow<AuraPlayPhase> = _phase.asStateFlow()
    private val _status = MutableStateFlow<String?>(null)
    override val statusMessage: StateFlow<String?> = _status.asStateFlow()
    private val _sas = MutableStateFlow<PendingSasPrompt?>(null)
    override val pendingSas: StateFlow<PendingSasPrompt?> = _sas.asStateFlow()

    override fun start() = Unit
    override fun scan() = Unit
    override fun pairDevice(device: AuraPlayDevice, code: String) = Unit
    override fun confirmSas(matches: Boolean) = Unit
    override fun connectPaired(deviceId: String) = Unit
    override fun disconnectRemote(pauseRemote: Boolean) = Unit
    override fun forgetDevice(deviceId: String) = Unit
    override fun handoffQueue(tracks: List<TrackItem>, startIndex: Int, positionMs: Long) = Unit
    override fun play() = Unit
    override fun pause() = Unit
    override fun togglePlay() = Unit
    override fun next() = Unit
    override fun previous() = Unit
    override fun seekTo(positionMs: Long) = Unit
    override fun setShuffle(enabled: Boolean) = Unit
    override fun setRepeatMode(mode: RepeatMode) = Unit
    override fun removeFromQueue(index: Int) = Unit
    override fun stop() = Unit
}
