package no.aura.connect.modules.remote

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.serialization.Serializable
import no.aura.connect.model.Envelope
import no.aura.connect.registry.AuraModule
import no.aura.connect.registry.AuraModuleContext

@Serializable
enum class RemoteKey {
    UP,
    DOWN,
    LEFT,
    RIGHT,
    OK,
    BACK,
    HOME,
    MENU,
    SEARCH,
    PLAY_PAUSE,
    REWIND,
    FORWARD,
    PREVIOUS,
    NEXT,
    VOLUME_UP,
    VOLUME_DOWN,
    MUTE,
}

@Serializable
data class RemoteKeyCommand(
    val key: RemoteKey,
    val longPress: Boolean = false,
)

@Serializable
data class RemoteTextCommand(
    val text: String,
    val submit: Boolean = false,
)

sealed interface RemoteInputEvent {
    val senderId: String

    data class Key(
        override val senderId: String,
        val command: RemoteKeyCommand,
    ) : RemoteInputEvent

    data class Text(
        override val senderId: String,
        val command: RemoteTextCommand,
    ) : RemoteInputEvent
}

/**
 * AuraRemote module (`remote.*`):
 * D-pad navigation keys and keyboard text input between Aura devices (e.g. phone → TV).
 */
class AuraRemoteModule(
    private val onInput: (suspend (RemoteInputEvent) -> Unit)? = null,
) : AuraModule {

    override val id: String = MODULE_ID
    override val capabilities: Set<String> = setOf("remote.dpad", "remote.text")

    private var ctx: AuraModuleContext? = null

    private val _incomingEvents = MutableSharedFlow<RemoteInputEvent>(extraBufferCapacity = 64)
    val incomingEvents: SharedFlow<RemoteInputEvent> = _incomingEvents.asSharedFlow()

    override fun onAttach(context: AuraModuleContext) {
        ctx = context
    }

    override fun onDetach() {
        ctx = null
    }

    suspend fun sendKey(targetId: String, key: RemoteKey, longPress: Boolean = false): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_KEY,
                payload = RemoteKeyCommand(key = key, longPress = longPress),
            )
        )
    }

    suspend fun sendText(targetId: String, text: String, submit: Boolean = false): Boolean {
        val context = ctx ?: return false
        return context.send(
            Envelope.create(
                senderId = context.localDevice.id,
                targetId = targetId,
                module = MODULE_ID,
                action = ACTION_TEXT,
                payload = RemoteTextCommand(text = text, submit = submit),
            )
        )
    }

    override suspend fun handle(envelope: Envelope): Envelope? {
        when (envelope.action) {
            ACTION_KEY -> {
                val cmd = runCatching { envelope.decodePayload<RemoteKeyCommand>() }.getOrNull() ?: return null
                val ev = RemoteInputEvent.Key(envelope.senderId, cmd)
                _incomingEvents.emit(ev)
                onInput?.invoke(ev)
            }

            ACTION_TEXT -> {
                val cmd = runCatching { envelope.decodePayload<RemoteTextCommand>() }.getOrNull() ?: return null
                val ev = RemoteInputEvent.Text(envelope.senderId, cmd)
                _incomingEvents.emit(ev)
                onInput?.invoke(ev)
            }
        }
        return null
    }

    companion object {
        const val MODULE_ID: String = "remote"
        const val ACTION_KEY: String = "key"
        const val ACTION_TEXT: String = "text"
    }
}
