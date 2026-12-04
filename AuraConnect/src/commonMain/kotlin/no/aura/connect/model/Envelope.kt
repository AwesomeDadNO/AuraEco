package no.aura.connect.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import no.aura.connect.util.currentTimeMillis
import no.aura.connect.util.generateMessageId

/**
 * Standard message envelope for all AuraConnect communication.
 * Every module (`sync`, `play`, `remote`, `backup`, `music`, `media`, or future modules)
 * communicates strictly using encrypted [Envelope]s over the single AuraConnect channel.
 */
@Serializable
data class Envelope(
    val id: String = generateMessageId(),
    val timestamp: Long = currentTimeMillis(),
    val senderId: String,
    val targetId: String,
    val module: String,
    val action: String,
    val payload: JsonElement = JsonNull,
    val replyTo: String? = null,
) {
    /** Decode [payload] into a strongly-typed serializable payload model. */
    inline fun <reified T> decodePayload(json: Json = AuraJson): T =
        json.decodeFromJsonElement(payload)

    /** Create a reply envelope addressed back to [senderId]. */
    fun reply(
        fromDeviceId: String,
        action: String = "${this.action}.reply",
        payload: JsonElement = JsonNull,
    ): Envelope = Envelope(
        senderId = fromDeviceId,
        targetId = this.senderId,
        module = this.module,
        action = action,
        payload = payload,
        replyTo = this.id,
    )

    companion object {
        /** Deliver to every connected peer (and relay through CORE if connected via hub). */
        const val TARGET_BROADCAST: String = "broadcast"

        /** Deliver to the connected CORE (AuraCore companion server) node. */
        const val TARGET_CORE: String = "core"

        /** System-level module for handshake (`hello`) and keepalive (`ping`/`pong`). */
        const val MODULE_SYSTEM: String = "system"

        /** Build an [Envelope] with a typed serializable payload. */
        inline fun <reified T> create(
            senderId: String,
            targetId: String,
            module: String,
            action: String,
            payload: T,
            replyTo: String? = null,
            json: Json = AuraJson,
        ): Envelope = Envelope(
            senderId = senderId,
            targetId = targetId,
            module = module,
            action = action,
            payload = json.encodeToJsonElement(payload),
            replyTo = replyTo,
        )
    }
}

/** Shared JSON serializer used across AuraConnect wire envelopes and module contracts. */
val AuraJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    isLenient = false
}
