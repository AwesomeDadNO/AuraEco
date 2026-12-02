package no.aura.cortex

/**
 * AuraRemote: any Aura device can be the remote control of another one — the phone (AuraAmp), a pad or the
 * desktop (AuraBox) controlling AuraBox on the TV. The TV registers [AuraRemoteTarget]; the others use
 * [AuraRemoteControl]. It is plain AuraConnect: keys and text are operations, checked against PLAYBACK_CONTROL
 * like the rest of AuraPlay, so a device paired as a controller can steer the TV and nothing else can.
 */
object AuraRemoteKey {
    const val UP = "UP"
    const val DOWN = "DOWN"
    const val LEFT = "LEFT"
    const val RIGHT = "RIGHT"
    const val OK = "OK"
    const val BACK = "BACK"
    const val HOME = "HOME"
    const val MENU = "MENU"
    const val PLAY_PAUSE = "PLAY_PAUSE"
    const val REWIND = "REWIND"
    const val FORWARD = "FORWARD"
    const val PREVIOUS = "PREVIOUS"
    const val NEXT = "NEXT"
    const val VOLUME_UP = "VOLUME_UP"
    const val VOLUME_DOWN = "VOLUME_DOWN"
    const val MUTE = "MUTE"
    const val SEARCH = "SEARCH"
    val ALL = setOf(UP, DOWN, LEFT, RIGHT, OK, BACK, HOME, MENU, PLAY_PAUSE, REWIND, FORWARD, PREVIOUS, NEXT,
        VOLUME_UP, VOLUME_DOWN, MUTE, SEARCH)
}

/**
 * Receiver side (AuraBox on the TV). [press] turns a key into the platform's own key press (on Android TV a
 * KeyEvent into the app on screen); [type] puts text into the focused field. Both run on AuraConnect's callback
 * thread: hop to the UI thread inside them. Return false when the key cannot be pressed right now.
 */
class AuraRemoteTarget(
    private val connect: AuraConnect,
    private val press: (key: String, hold: Boolean) -> Boolean,
    private val type: ((text: String) -> Boolean)? = null,
    /** What is on screen, for the remote's title ("Home", "Dune" …). */
    private val showing: () -> String? = { null },
    private val keys: Set<String> = AuraRemoteKey.ALL,
) {
    fun register() {
        connect.registerSimpleCommand(AuraConnectContract.REMOTE_KEY, Permission.PLAYBACK_CONTROL) { ctx ->
            val key = ctx.args["key"] as? String
            if (key == null || key !in keys) throw AuraConnectCommandException(CallError.BAD_REQUEST, "Unknown key")
            if (!press(key, ctx.args["hold"] == true)) throw AuraConnectCommandException(CallError.FAILED, "Not now")
            emptyMap()
        }
        connect.registerSimpleCommand(AuraConnectContract.REMOTE_TEXT, Permission.PLAYBACK_CONTROL) { ctx ->
            val text = (ctx.args["text"] as? String)?.take(MAX_TEXT)
                ?: throw AuraConnectCommandException(CallError.BAD_REQUEST, "No text")
            val typer = type ?: throw AuraConnectCommandException(CallError.UNKNOWN_OPERATION, "No typing here")
            if (!typer(text)) throw AuraConnectCommandException(CallError.FAILED, "No text field has focus")
            emptyMap()
        }
        connect.registerSimpleCommand(AuraConnectContract.REMOTE_HELLO, Permission.PLAYBACK_STATUS) { _ ->
            mapOf("keys" to keys.sorted(), "text" to (type != null), "showing" to showing(), "version" to VERSION)
        }
    }

    fun unregister() {
        connect.unregisterCommand(AuraConnectContract.REMOTE_KEY)
        connect.unregisterCommand(AuraConnectContract.REMOTE_TEXT)
        connect.unregisterCommand(AuraConnectContract.REMOTE_HELLO)
    }

    companion object {
        const val VERSION = 1
        const val MAX_TEXT = 500
    }
}

/**
 * Controller side: the remote shown on phones, pads and desktops. [targets] are the paired devices worth
 * offering (TVs first). Results arrive on AuraConnect's callback thread.
 */
class AuraRemoteControl(private val connect: AuraConnect) {
    data class Target(val deviceId: String, val name: String, val type: AuraConnect.DeviceType)
    data class Info(val keys: Set<String>, val text: Boolean, val showing: String?)

    /** Paired devices this one can steer (AuraBox on TVs, desktops and pads), TVs first. Whether this device may
     *  is the receiver's call: it answers NOT_ALLOWED if it did not grant PLAYBACK_CONTROL. */
    fun targets(): List<Target> = connect.pairedDevices()
        .filter { it.type == AuraConnect.DeviceType.TV || it.type == AuraConnect.DeviceType.DESKTOP || it.type == AuraConnect.DeviceType.TABLET }
        .sortedWith(compareBy({ it.type != AuraConnect.DeviceType.TV }, { it.name.lowercase() }))
        .map { Target(it.deviceId, it.name, it.type) }

    fun hello(deviceId: String, onResult: (Info?) -> Unit) =
        connect.call(deviceId, AuraConnectContract.REMOTE_HELLO) { r ->
            onResult(if (!r.ok) null else Info(
                (r.data["keys"] as? List<*>)?.filterIsInstance<String>()?.toSet() ?: AuraRemoteKey.ALL,
                r.data["text"] == true, r.data["showing"] as? String))
        }

    fun press(deviceId: String, key: String, hold: Boolean = false, onResult: (CommandResult) -> Unit = {}) {
        require(key in AuraRemoteKey.ALL) { "Unknown key $key" }
        connect.call(deviceId, AuraConnectContract.REMOTE_KEY, mapOf("key" to key, "hold" to hold), onResult)
    }

    fun type(deviceId: String, text: String, onResult: (CommandResult) -> Unit = {}) =
        connect.call(deviceId, AuraConnectContract.REMOTE_TEXT, mapOf("text" to text.take(AuraRemoteTarget.MAX_TEXT)), onResult)
}
