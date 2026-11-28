package no.aura.os.v2.simkl

import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** AUTH V2 RFC 8628 device grant. Device code and verifier stay in-memory only. */
data class SimklPin(
    val userCode: String,
    val verificationUrl: String,
    val expiresAtMs: Long,
    val intervalSeconds: Long,
    val deviceCode: String,
    val codeVerifier: String,
) {
    override fun toString(): String = "SimklPin(userCode=$userCode, deviceCode=<redacted>, codeVerifier=<redacted>)"
}

sealed interface SimklPinStatus {
    object Pending : SimklPinStatus
    object SlowDown : SimklPinStatus
    data class Approved(val token: String) : SimklPinStatus { // encrypted by caller: JSON access/refresh bundle
        override fun toString(): String = "Approved(token=<redacted>)"
    }
    data class Failed(val reason: String) : SimklPinStatus
}

private class HttpReply(val status: Int, body: Any?) {
    val json = body as? JSONObject ?: JSONObject()
    val array = body as? JSONArray
}

internal data class SimklSnapshot(
    val activities: JSONObject = JSONObject(),
    val library: JSONObject = JSONObject(),
    val playback: JSONArray = JSONArray(),
)

/**
 * Real Simkl AUTH V2 (NOT the legacy /oauth/pin path).
 * The public V2 TV client ID has no secret; user tokens are persisted by SimklProfileTokens,
 * encrypted per AuraOS profile. Read-only media:read is intentional.
 */
class SimklV2Client(private val clientId: String) {
    val configured: Boolean get() = clientId.matches(Regex("[A-Za-z0-9_-]{16,128}"))

    suspend fun begin(): SimklPin? {
        if (!configured) return null
        // Simkl AUTH V2 requires S256 PKCE even for RFC 8628 TV device flows.
        // The verifier stays in memory; only its SHA-256 challenge travels in the device request.
        val verifier = Base64.encodeToString(
            ByteArray(48).also { SecureRandom().nextBytes(it) },
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val challenge = Base64.encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)),
            Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val result = post("/oauth2/device", JSONObject().put("client_id", clientId)
            .put("scope", "media:read")
            .put("code_challenge", challenge)
            .put("code_challenge_method", "S256")) ?: return null
        if (result.status != 200) return null
        val j = result.json
        val code = j.optString("user_code")
        val device = j.optString("device_code")
        val verification = j.optString("verification_uri").ifBlank { "https://simkl.com/pin" }
        if (!code.matches(Regex("[A-Za-z0-9-]{6,12}")) || device.isBlank() ||
            !verification.startsWith("https://simkl.com/")) return null
        return SimklPin(code, verification,
            System.currentTimeMillis() + j.optLong("expires_in", 900).coerceIn(60, 900) * 1000L,
            j.optLong("interval", 5).coerceIn(5, 60), device, verifier)
    }

    suspend fun check(pin: SimklPin): SimklPinStatus {
        if (!configured || System.currentTimeMillis() >= pin.expiresAtMs)
            return SimklPinStatus.Failed("Pairing code expired. Request a new PIN.")
        val reply = post("/oauth2/token", JSONObject()
            .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .put("client_id", clientId)
            .put("device_code", pin.deviceCode)
            .put("code_verifier", pin.codeVerifier))
            ?: return SimklPinStatus.Failed("Could not contact Simkl.")
        val j = reply.json
        if (reply.status == 200) {
            return if (validTokens(j)) SimklPinStatus.Approved(tokenBundle(j))
                else SimklPinStatus.Failed("Simkl did not return both V2 tokens.")
        }
        return when (j.optString("error")) {
            "authorization_pending" -> SimklPinStatus.Pending
            "slow_down" -> SimklPinStatus.SlowDown
            "expired_token", "access_denied" -> SimklPinStatus.Failed("Pairing was denied or expired. Request a new PIN.")
            "invalid_client", "unauthorized_client" -> SimklPinStatus.Failed("The Simkl client is not registered for AUTH V2 TV/device access.")
            else -> SimklPinStatus.Failed("Simkl could not complete pairing (HTTP ${reply.status}).")
        }
    }

    internal suspend fun sync(
        bundle: String,
        previous: SimklSnapshot,
        saveCredentials: suspend (String) -> Boolean,
    ): SimklSnapshot? {
        var active = runCatching { JSONObject(bundle) }.getOrNull() ?: return null
        if (active.optLong("expires_at") <= System.currentTimeMillis() + 86_400_000L) {
            val refresh = active.optString("refresh_token")
            if (refresh.isBlank()) return null
            val response = post("/oauth2/token", JSONObject()
                .put("grant_type", "refresh_token").put("client_id", clientId).put("refresh_token", refresh))
            if (response?.status != 200 || !validTokens(response.json)) return null
            val updated = tokenBundle(response.json)
            if (!saveCredentials(updated)) return null
            active = JSONObject(updated)
        }
        val token = active.optString("access_token").takeIf { it.startsWith("simkl_at_") } ?: return null
        val activities = get("/sync/activities", token)?.takeIf { it.status == 200 }?.json ?: return null
        val priorDate = previous.activities.optString("all")
        val currentDate = activities.optString("all")
        if (currentDate.isBlank()) return null
        val library = JSONObject(previous.library.toString())
        val groups = listOf("movies" to "movies", "shows" to "tv_shows", "anime" to "anime")
        val removal = groups.any { (_, kind) ->
            val old = previous.activities.optJSONObject(kind)?.optString("removed_from_list")
            val now = activities.optJSONObject(kind)?.optString("removed_from_list")
            !now.isNullOrBlank() && old != now
        }

        if (priorDate.isBlank() || priorDate != currentDate) {
            val full = priorDate.isBlank() || removal
            val response = if (full) null else {
                get("/sync/all-items?date_from=${enc(priorDate)}&next_watch_info=yes", token)
                    ?.takeIf { it.status == 200 }?.json ?: return null
            }
            for ((type, activityKey) in groups) {
                val groupFull = priorDate.isBlank() || (
                    removal && previous.activities.optJSONObject(activityKey)?.optString("removed_from_list") !=
                        activities.optJSONObject(activityKey)?.optString("removed_from_list"))
                val list = when {
                    groupFull -> get("/sync/all-items/$type?next_watch_info=yes", token)
                        ?.takeIf { it.status == 200 }?.json ?: return null
                    full -> get("/sync/all-items/$type?date_from=${enc(priorDate)}&next_watch_info=yes", token)
                        ?.takeIf { it.status == 200 }?.json ?: return null
                    else -> response ?: return null
                }
                val rows = list.optJSONArray(type) ?: JSONArray()
                val bucket = if (groupFull) JSONObject() else library.optJSONObject(type) ?: JSONObject()
                val mediaKey = when (type) { "movies" -> "movie"; "anime" -> "anime"; else -> "show" }
                for (i in 0 until rows.length()) {
                    val row = rows.optJSONObject(i) ?: continue
                    val media = row.optJSONObject(mediaKey) ?: continue
                    val id = media.optJSONObject("ids")?.optString("simkl")?.takeIf { it.isNotBlank() } ?: continue
                    val status = row.optString("status")
                    if (status == "plantowatch" || status == "watching") bucket.put(id, row)
                    else bucket.remove(id)
                }
                library.put(type, bucket)
            }
        }
        val playback = get("/sync/playback?limit=35", token)
            ?.takeIf { it.status == 200 }?.array ?: return null
        return SimklSnapshot(activities, library, playback)
    }

    /** Add a TMDB title to Simkl's Plan to Watch list using the user's writable AUTH V2 token. */
    internal suspend fun addToPlanToWatch(
        bundle: String,
        ref: no.aura.os.v2.tmdb.TitleRef,
        saveCredentials: suspend (String) -> Boolean,
    ): Boolean {
        val token = writeToken(bundle, saveCredentials) ?: return false
        val key = if (ref.type == no.aura.os.v2.tmdb.MediaType.MOVIE) "movies" else "shows"
        val item = JSONObject().put("to", "plantowatch").put("ids", JSONObject().put("tmdb", ref.id))
        val response = request("POST", "/sync/add-to-list", JSONObject().put(key, JSONArray().put(item)), token)
        return response?.status?.let { it in 200..299 } == true
    }

    internal suspend fun reportPlayback(
        bundle: String, ref: no.aura.os.v2.tmdb.TitleRef, season: Int?, episode: Int?, fraction: Float,
        saveCredentials: suspend (String) -> Boolean,
    ): Boolean {
        val token = writeToken(bundle, saveCredentials) ?: return false
        val ids = JSONObject().put("tmdb", ref.id)
        val media = JSONObject().put("ids", ids)
        val body = JSONObject().put("progress", kotlin.math.round(fraction.coerceIn(0f, 1f) * 10_000) / 100.0)
        if (ref.type == no.aura.os.v2.tmdb.MediaType.MOVIE) {
            body.put("movie", media)
        } else {
            if (season == null || episode == null || season <= 0 || episode <= 0) return false
            body.put("show", media).put("episode", JSONObject().put("season", season).put("number", episode))
        }
        val response = request("POST", "/scrobble/stop", body, token)
        return response?.status?.let { it in 200..299 || it == 409 } == true
    }

    private suspend fun writeToken(bundle: String, saveCredentials: suspend (String) -> Boolean): String? {
        if (!configured) return null
        var active = runCatching { JSONObject(bundle) }.getOrNull() ?: return null
        if ("media:write" !in active.optString("scope").split(' ')) return null
        if (active.optLong("expires_at") <= System.currentTimeMillis() + 86_400_000L) {
            val refresh = active.optString("refresh_token")
            if (refresh.isBlank()) return null
            val response = post("/oauth2/token", JSONObject()
                .put("grant_type", "refresh_token").put("client_id", clientId).put("refresh_token", refresh))
            if (response?.status != 200 || !validTokens(response.json)) return null
            val updated = tokenBundle(response.json)
            if (!saveCredentials(updated)) return null
            active = JSONObject(updated)
        }
        return active.optString("access_token").takeIf { it.startsWith("simkl_at_") }
    }

    /** Proactively revoke the user's access token at Simkl when disconnecting. */
    suspend fun revoke(storedBundle: String): Boolean {
        val bundle = runCatching { JSONObject(storedBundle) }.getOrNull() ?: return false
        val token = bundle.optString("access_token")
        if (token.isBlank()) return false
        return post("/oauth2/revoke", JSONObject().put("client_id", clientId).put("token", token))
            ?.status?.let { it in 200..299 } == true
    }

    private fun validTokens(j: JSONObject): Boolean =
        j.optString("access_token").startsWith("simkl_at_") &&
            j.optString("refresh_token").startsWith("simkl_rt_") &&
            j.optLong("expires_in") > 0

    private fun tokenBundle(j: JSONObject): String = JSONObject()
        .put("access_token", j.getString("access_token"))
        .put("refresh_token", j.getString("refresh_token"))
        .put("expires_at", System.currentTimeMillis() + j.optLong("expires_in") * 1000L)
        .put("scope", j.optString("scope")).toString()

    private suspend fun get(path: String, token: String) = request("GET", path, null, token)
    private suspend fun post(path: String, body: JSONObject) = request("POST", path, body, null)

    private suspend fun request(method: String, path: String, body: JSONObject?, token: String?): HttpReply? =
        withContext(Dispatchers.IO) {
            val sep = if ('?' in path) '&' else '?'
            val url = URL("https://api.simkl.com$path" + sep + "client_id=" + enc(clientId) +
                "&app-name=AuraOS&app-version=0.1")
            val c = runCatching { url.openConnection() as HttpURLConnection }.getOrNull() ?: return@withContext null
            try {
                c.requestMethod = method
                c.connectTimeout = 6_000
                c.readTimeout = 12_000
                c.instanceFollowRedirects = false
                c.setRequestProperty("Accept", "application/json")
                c.setRequestProperty("User-Agent", "AuraOS/0.1")
                c.setRequestProperty("simkl-api-key", clientId)
                if (token != null) c.setRequestProperty("Authorization", "Bearer $token")
                if (body != null) {
                    c.doOutput = true
                    c.setRequestProperty("Content-Type", if (token == null) "application/x-www-form-urlencoded" else "application/json")
                    val encoded = if (token != null) body.toString() else buildString {
                        for (key in body.keys()) {
                            if (isNotEmpty()) append('&')
                            append(enc(key)).append('=').append(enc(body.getString(key)))
                        }
                    }
                    c.outputStream.use { it.write(encoded.toByteArray(Charsets.UTF_8)) }
                }
                val code = c.responseCode
                val stream = if (code in 200..299) c.inputStream else c.errorStream ?: return@withContext HttpReply(code, JSONObject())
                val out = ByteArrayOutputStream()
                stream.use { src ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        val n = src.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > 4 * 1024 * 1024) return@withContext null
                        out.write(buffer, 0, n)
                    }
                }
                HttpReply(code, runCatching { JSONTokener(out.toString("UTF-8")).nextValue() }.getOrNull())
            } catch (_: Exception) { null } finally { c.disconnect() }
        }

    private fun enc(text: String) = URLEncoder.encode(text, "UTF-8")
}
