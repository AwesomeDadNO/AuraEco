package no.aura.connect.pairing

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A fresh token and one-time Guard offer for the recipient app. The sponsor's credentials never travel. */
@Serializable
data class SiblingRegistration(val profile: SharedCoreProfile, val token: String, val guardOffer: JsonObject) {
    companion object {
        fun fromCore(profile: SharedCoreProfile, app: AuraApp, id: String, response: String): SiblingRegistration? = runCatching {
            val data = Json.parseToJsonElement(response).jsonObject
            fun value(key: String) = data[key]?.jsonPrimitive?.contentOrNull
            if (value("application") != app.application || value("device_id") != id || value("tag") != profile.tailnetTag) return null
            val token = value("token")?.takeIf { it.matches(Regex("ac_[A-Za-z0-9_-]{13,253}")) } ?: return null
            SiblingRegistration(profile, token, data["guard_offer"]?.jsonObject ?: return null)
        }.getOrNull()
    }
}
