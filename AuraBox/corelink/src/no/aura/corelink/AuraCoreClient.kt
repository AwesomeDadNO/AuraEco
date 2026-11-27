package no.aura.corelink

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.aura.cortex.AuraGuard
import no.aura.cortex.CortexJson
import no.aura.os.v2.mediaserver.JsonOut
import no.aura.os.v2.mediaserver.MediaHttp
import no.aura.os.v2.mediaserver.MediaRequest
import no.aura.os.v2.mediaserver.ServerAddress

internal typealias CoreJson = Map<String, Any?>

internal data class CoreServer(val id: String, val name: String, val address: String)

internal sealed interface CoreResult {
    data class Ok(val data: CoreJson) : CoreResult
    data class Error(val status: Int, val description: String) : CoreResult
}

internal interface CoreEventStream {
    suspend fun read(url: String, headers: Map<String, String>, onEvent: suspend (CoreJson) -> Unit): Int
}

internal fun parseCoreJson(text: String?): CoreJson? =
    text?.let { runCatching { CortexJson.decodeObject(it) }.getOrNull() }

private fun String.encoded(): String = encodeToByteArray().joinToString("") { byte ->
    val c = byte.toInt() and 255
    if (c in 65..90 || c in 97..122 || c in 48..57 || c == 45 || c == 46 || c == 95 || c == 126)
        c.toChar().toString()
    else "%" + c.toString(16).uppercase().padStart(2, '0')
}

internal class AuraCoreClient(
    private val http: MediaHttp,
    private val events: CoreEventStream,
    private val vault: AuraGuard.SecureStorage,
    private val deviceId: () -> String,
    private val deviceName: String,
    private val deviceType: String,
) {
    private class Pairing(val server: CoreServer, val address: ServerAddress, val token: String)
    private var pairing by mutableStateOf(loadPairing())
    val server: CoreServer? get() = pairing?.server
    fun isOurDevice(id: Any?) = id == deviceId()

    private fun address(raw: String): ServerAddress? =
        (ServerAddress.parse(raw, lanHttpApproved = true) as? ServerAddress.Parse.Ok)?.address

    private fun loadPairing(): Pairing? {
        val data = parseCoreJson(vault.get("pairing")) ?: return null
        val base = address(data["address"] as? String ?: return null) ?: return null
        val token = (data["token"] as? String)?.takeIf(::validToken) ?: return null
        val id = (data["server_id"] as? String)?.takeIf { it.isNotBlank() } ?: return null
        return Pairing(CoreServer(id, (data["server_name"] as? String).orEmpty(), base.base), base, token)
    }

    private fun validToken(token: String) = token.length in 16..256 && token.startsWith("ac_") &&
        token.all { it.isLetterOrDigit() || it == '-' || it == '_' }

    suspend fun pair(rawAddress: String, code: String): CoreResult {
        val base = address(rawAddress) ?: return CoreResult.Error(0, "Skriv inn en gyldig AuraCore-adresse. Bruk HTTPS utenfor hjemmenettet.")
        if (!Regex("[0-9]{6}").matches(code)) return CoreResult.Error(0, "Koden må ha seks sifre.")
        val info = request(base, "GET", "/link/info")
        if (info !is CoreResult.Ok) return info
        val id = info.data["server_id"] as? String
        if (info.data["type"] != "CORE" || (info.data["api"] as? Number)?.toInt() != 1 || id.isNullOrBlank()) {
            return CoreResult.Error(0, "Adressen svarte ikke som en kompatibel AuraCore-server.")
        }
        val name = (info.data["server_name"] as? String)?.takeIf { it.isNotBlank() } ?: "AuraCore"
        val claim = request(base, "POST", "/link/claim", body = mapOf(
            "code" to code, "device_id" to deviceId(), "name" to deviceName, "type" to deviceType))
        if (claim !is CoreResult.Ok) return claim
        val token = (claim.data["token"] as? String)?.takeIf(::validToken)
        val claimServer = claim.data["server"] as? Map<*, *>
        if (token == null || claimServer?.get("server_id") != id || claimServer?.get("type") != "CORE")
            return CoreResult.Error(0, "AuraCore returnerte en ugyldig paringsbekreftelse.")
        val next = Pairing(CoreServer(id, name, base.base), base, token)
        val check = request(base, "GET", "/link/me", token)
        if (check !is CoreResult.Ok) return check
        val record = JsonOut.obj("server_id" to id, "server_name" to name, "address" to base.base, "token" to token)
        val saved = runCatching { vault.put("pairing", record); vault.get("pairing") == record }.getOrDefault(false)
        if (!saved) {
            return CoreResult.Error(0, "Kunne ikke lagre AuraCore-tilkoblingen.")
        }
        pairing = next
        return check
    }

    fun forget(): Boolean {
        if (!runCatching { vault.remove("pairing"); vault.get("pairing") == null }.getOrDefault(false)) return false
        pairing = null
        return true
    }

    suspend fun identity() = authenticated("GET", "/link/me")
    suspend fun sync(sinceMs: Long) = authenticated("GET", "/sync?since=${sinceMs.coerceAtLeast(0)}")
    suspend fun progress(mediaId: String, status: String, positionMs: Long, durationMs: Long, updatedAtMs: Long) =
        authenticated("POST", "/sync/progress", mapOf("media_id" to mediaId, "status" to status,
            "position_ms" to positionMs, "duration_ms" to durationMs, "updated_at" to updatedAtMs))

    suspend fun profiles() = authenticated("GET", "/profiles")
    suspend fun createProfile(profile: CoreJson) = authenticated("POST", "/profiles", profile)
    suspend fun saveProfile(id: String, profile: CoreJson) = authenticated("PUT", "/profiles/${id.encoded()}", profile)
    suspend fun streamPreferences(id: String) = authenticated("GET", "/profiles/${id.encoded()}/aiostreams")
    suspend fun saveStreamPreferences(id: String, preferences: CoreJson) =
        authenticated("PUT", "/profiles/${id.encoded()}/aiostreams", preferences)
    suspend fun tmdbRules(id: String) = authenticated("GET", "/profiles/${id.encoded()}/tmdb_rules")
    suspend fun saveTmdbRules(id: String, rules: CoreJson) =
        authenticated("PUT", "/profiles/${id.encoded()}/tmdb_rules", rules)

    suspend fun streamingProfile() = authenticated("GET", "/aiostreams/profile")
    suspend fun streamingConfig() = authenticated("GET", "/aiostreams/config")
    suspend fun resolve(mediaId: String, profileId: String? = null, imdbId: String? = null,
        preferredAudio: String? = null, preferredSubtitles: String? = null): CoreResult {
        val query = listOf("media_id" to mediaId, "profile_id" to profileId, "imdb_id" to imdbId,
            "preferred_audio" to preferredAudio, "preferred_subtitles" to preferredSubtitles)
            .mapNotNull { (name, value) -> value?.let { "$name=${it.encoded()}" } }.joinToString("&")
        return authenticated("GET", "/aiostreams/resolve?$query")
    }

    suspend fun publishRemoteState(state: CoreJson) = authenticated("POST", "/remote/state", state)
    suspend fun sendRemoteCommand(command: CoreJson) = authenticated("POST", "/remote/command", command)
    suspend fun remoteEvents(onEvent: suspend (CoreJson) -> Unit): Int {
        val current = pairing ?: return 401
        return events.read(current.address.url("/api/v1/remote/stream"),
            mapOf("Authorization" to "Bearer ${current.token}", "Accept" to "text/event-stream"), onEvent)
    }

    private suspend fun authenticated(method: String, path: String, body: CoreJson? = null): CoreResult {
        val current = pairing ?: return CoreResult.Error(401, "Koble til AuraCore først.")
        return request(current.address, method, path, current.token, body)
    }

    private suspend fun request(address: ServerAddress, method: String, path: String, token: String? = null,
        body: CoreJson? = null): CoreResult {
        val headers = if (token == null) emptyMap() else mapOf("Authorization" to "Bearer $token")
        val reply = http.send(MediaRequest(method, address.url("/api/v1$path"), headers, body?.let(JsonOut::write)))
        if (reply.code !in 200..299) return CoreResult.Error(reply.code, when (reply.code) {
            0 -> "Kunne ikke nå AuraCore."
            400 -> if (path == "/link/claim") "Koden er feil eller utløpt." else "AuraCore avviste forespørselen."
            401 -> "AuraCore-tilkoblingen er utløpt eller fjernet. Par på nytt."
            403 -> "AuraCore avviste tilgangen."
            else -> "AuraCore svarte med HTTP ${reply.code}."
        })
        return parseCoreJson(reply.body)?.let(CoreResult::Ok)
            ?: CoreResult.Error(reply.code, "AuraCore returnerte et ugyldig svar.")
    }
}

internal class CorePlayable(val label: String, val quality: String, val url: String) {
    override fun toString() = "CorePlayable(url=redacted)"
}

internal fun coreMediaId(titleKey: String, season: Int?, episode: Int?): String? = when {
    titleKey.startsWith("tmdb:movie:") -> titleKey
    titleKey.startsWith("tmdb:tv:") && season != null && season > 0 && episode != null && episode > 0 ->
        "$titleKey:s${season}e$episode"
    else -> null
}

internal fun CoreResult.directStreams(): List<CorePlayable> =
    ((this as? CoreResult.Ok)?.data?.get("streams") as? List<*>).orEmpty().mapNotNull { item ->
        val stream = item as? Map<*, *> ?: return@mapNotNull null
        if ((stream["request_headers"] as? Map<*, *>)?.isNotEmpty() == true) return@mapNotNull null
        val url = (stream["url"] as? String)?.takeIf { it.startsWith("https://") && it.none(Char::isWhitespace) }
            ?: return@mapNotNull null
        if (ServerAddress.parse(url.substringBefore('?').substringBefore('#')) !is ServerAddress.Parse.Ok) return@mapNotNull null
        CorePlayable((stream["title"] as? String).orEmpty().take(100).ifBlank { "AuraCore" },
            (stream["quality"] as? String).orEmpty().take(24), url)
    }.distinctBy { it.url }
