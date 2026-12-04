package no.aura.cortex

/**
 * AuraPlay for films and series: a phone, pad or desktop asks AuraBox on the TV to play a title. Only what the title
 * is travels (its catalogue key, season, episode and where to start) — never a link or a token. The TV finds its
 * own best source, the same way as when it is chosen on the TV, so its own profile rules (age limits) still apply.
 */
data class AuraVideoRequest(
    /** The catalogue key, `tmdb:movie:<id>` or `tmdb:tv:<id>`. */
    val titleKey: String,
    val title: String,
    val season: Int? = null,
    val episode: Int? = null,
    val positionMs: Long = 0,
) {
    init {
        require(KEY.matches(titleKey)) { "Not a title key" }
        require((season == null) == (episode == null)) { "Season and episode go together" }
    }

    fun toWire(): Map<String, Any?> = mapOf("titleKey" to titleKey, "title" to title.take(MAX_TITLE),
        "season" to season, "episode" to episode, "positionMs" to positionMs.coerceAtLeast(0))

    companion object {
        const val MAX_TITLE = 300
        private val KEY = Regex("^tmdb:(movie|tv):[1-9][0-9]{0,9}$")

        /** The request in [args], or null when it is not one this version understands. */
        fun fromWire(args: Map<String, Any?>): AuraVideoRequest? = runCatching {
            fun int(name: String) = (args[name] as? Number)?.toInt()
            val season = int("season")?.takeIf { it in 0..999 }
            val episode = int("episode")?.takeIf { it in 1..9999 }
            AuraVideoRequest((args["titleKey"] as? String).orEmpty(), (args["title"] as? String).orEmpty().take(MAX_TITLE),
                season.takeIf { episode != null }, episode.takeIf { season != null },
                ((args["positionMs"] as? Number)?.toLong() ?: 0L).coerceIn(0L, 48L * 3_600_000L))
        }.getOrNull()
    }
}

/** Receiver side (AuraBox on the TV). [play] runs on AuraConnect's callback thread: hop to the UI thread inside it. */
class AuraVideoTarget(private val connect: AuraConnect, private val play: (AuraVideoRequest) -> Boolean) {
    fun register() {
        connect.registerCommand(AuraConnectContract.VIDEO_PLAY, Permission.PLAYBACK_CONTROL) { ctx, respond ->
            val request = AuraVideoRequest.fromWire(ctx.args)
            respond(when {
                request == null -> CommandResult.fail(CallError.BAD_REQUEST, "Not a title this TV understands")
                !play(request) -> CommandResult.fail(CallError.FAILED, "The TV cannot play it now")
                else -> CommandResult.ok(emptyMap())
            })
        }
    }

    fun unregister() = connect.unregisterCommand(AuraConnectContract.VIDEO_PLAY)
}

/** Controller side: "Play on TV" on a title. The result arrives on AuraConnect's callback thread. */
class AuraVideoControl(private val connect: AuraConnect) {
    fun enqueue(deviceId: String, request: AuraVideoRequest, onResult: (CommandResult) -> Unit = {}) =
        connect.call(deviceId, AuraConnectContract.VIDEO_QUEUE_ADD, request.toWire(), onResult)

    fun play(deviceId: String, request: AuraVideoRequest, onResult: (CommandResult) -> Unit = {}) =
        connect.call(deviceId, AuraConnectContract.VIDEO_PLAY, request.toWire(), onResult)
}
