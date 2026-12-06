package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.UserPreferences
import kotlinx.coroutines.runBlocking
import no.aura.connect.guard.AndroidAuraGuardKey
import no.aura.connect.guard.AuraGuardEndpoint
import no.aura.connect.guard.AuraGuardProcess
import no.aura.connect.guard.AuraGuardRenewal
import no.aura.connect.guard.writeAuraGuardMediaResponse
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.util.concurrent.Semaphore

internal object MobileAuraGuard {
    private val slots = Semaphore(12)
    private val renewal = AuraGuardRenewal()
    private fun preferences(context: Context) = context.getSharedPreferences("auraguard_certificates", Context.MODE_PRIVATE)
    private fun key(context: Context) = "v1/${UserPreferences.getAmcServerId(context)}/${UserPreferences.getAuraCorePin(context)}"

    private fun endpoint(context: Context) = AuraGuardEndpoint(
        AuraGuardProcess(File(context.applicationInfo.nativeLibraryDir, "libauraguard_client.so")),
        { pin -> AndroidAuraGuardKey.open(context, pin).publicKeySpki() },
        { pin, digest -> AndroidAuraGuardKey.open(context, pin).signSha256Digest(digest) },
    )

    fun available(context: Context) = UserPreferences.getAuraCorePin(context).isNotBlank()
    fun active(context: Context) = preferences(context).contains(key(context))

    suspend fun activate(context: Context, offer: String): Boolean {
        if (!available(context) || offer.length > 12_000) return false
        val base = UserPreferences.getAmcServerUrl(context)
        val token = UserPreferences.getAmcAccessToken(context)
        val slot = key(context)
        val data = runCatching { objectMap(JSONObject(offer)) }.getOrNull() ?: return false
        val identity = endpoint(context).enroll(base, token, data) ?: return false
        if (key(context) != slot || UserPreferences.getAmcAccessToken(context) != token) return false
        return preferences(context).edit().putString(slot, JSONObject(identity).toString()).commit()
    }

    fun forget(context: Context) {
        preferences(context).edit().remove(key(context)).apply()
    }

    private fun identity(context: Context): Map<String, Any?>? =
        preferences(context).getString(key(context), null)?.let { runCatching { objectMap(JSONObject(it)) }.getOrNull() }

    private suspend fun currentIdentity(
        context: Context, endpoint: AuraGuardEndpoint, base: String, token: String,
    ): Map<String, Any?>? {
        val slot = key(context)
        fun load(): Map<String, Any?>? =
            if (slot == key(context) && token == UserPreferences.getAmcAccessToken(context)) identity(context) else null
        return renewal.current(endpoint, base, token, slot, ::load) { old, revised ->
            load() == old && preferences(context).edit().putString(slot, JSONObject(revised).toString()).commit()
        }
    }

    suspend fun read(context: Context, base: String, path: String, token: String): String? {
        val result = request(context, base, token, "GET", path) ?: return null
        return result.second.takeIf { result.first in 200..299 }
    }

    suspend fun request(
        context: Context, base: String, token: String, method: String, path: String,
        profile: String? = null, body: String? = null,
    ): Pair<Int, String>? {
        val result = exchange(context, base, token, mapOf(
            "Operation" to "request", "Method" to method, "Path" to path, "Body" to body,
            "Headers" to buildMap {
                put("Content-Type", listOf("application/json"))
                if (!profile.isNullOrBlank()) put("X-Profile-ID", listOf(profile))
            },
        )) ?: return null
        val status = (result["status"] as? Number)?.toInt() ?: return null
        return status to (result["body"] as? String).orEmpty()
    }

    suspend fun events(context: Context, base: String, token: String, path: String, profile: String, onEvent: suspend () -> Unit) {
        exchange(context, base, token, mapOf("Operation" to "events", "Path" to path, "Headers" to mapOf("X-Profile-ID" to listOf(profile)))) { onEvent() }
    }

    private suspend fun exchange(
        context: Context, base: String, token: String, command: Map<String, Any?>,
        onEvent: (suspend (Map<String, Any?>) -> Unit)? = null,
    ): Map<String, Any?>? {
        if (base != UserPreferences.getAmcServerUrl(context).trimEnd('/') ||
            token != UserPreferences.getAmcAccessToken(context)) return null
        val engine = endpoint(context)
        val stored = currentIdentity(context, engine, base, token) ?: return null
        val port = AuraGuardEndpoint.port(stored["Port"]) ?: return null
        val result = engine.exchange(base, port, stored + command + ("Token" to token), onEvent)
        return result.takeIf { token == UserPreferences.getAmcAccessToken(context) }
    }

    fun media(context: Context, relative: String): String {
        val app = context.applicationContext
        val base = UserPreferences.getAmcServerUrl(app)
        val token = UserPreferences.getAmcAccessToken(app)
        val slot = key(app)
        val path = runCatching { URI(relative) }.getOrNull() ?: return ""
        if (path.rawAuthority != null || path.isAbsolute || path.rawFragment != null ||
            !path.rawPath.matches(Regex("/api/(?:v1/)?library/(?:stream|cover)/[A-Za-z0-9_-]{1,128}")) ||
            path.rawQuery?.split('&')?.any { it.startsWith("ag=") } != true) return ""
        return DeezerHiFiProxy.proxyGuardedStream { method, range, output ->
            if (!slots.tryAcquire()) return@proxyGuardedStream false
            try {
                if (token != UserPreferences.getAmcAccessToken(app) || slot != key(app)) return@proxyGuardedStream false
                val engine = endpoint(app)
                val stored = runBlocking { currentIdentity(app, engine, base, token) }
                    ?: return@proxyGuardedStream false
                val port = AuraGuardEndpoint.port(stored["Port"]) ?: return@proxyGuardedStream false
                val headers = range?.takeIf { it.length <= 80 && it.matches(Regex("bytes=[0-9]*-[0-9]*")) }
                    ?.let { mapOf("Range" to listOf(it)) }.orEmpty()
                var started = false
                runBlocking {
                    engine.exchange(base, port, stored + mapOf(
                        "Operation" to "media", "Token" to token, "Method" to method, "Path" to relative, "Headers" to headers,
                    ), onMedia = { reply, input ->
                        started = true
                        writeAuraGuardMediaResponse(reply, method, input, output)
                    })
                }
                started
            } finally { slots.release() }
        }.orEmpty()
    }

    private fun objectMap(json: JSONObject): Map<String, Any?> =
        json.keys().asSequence().associateWith { decode(json.get(it)) }

    private fun decode(value: Any?): Any? = when (value) {
        JSONObject.NULL -> null
        is JSONObject -> objectMap(value)
        is JSONArray -> List(value.length()) { decode(value.get(it)) }
        else -> value
    }
}
