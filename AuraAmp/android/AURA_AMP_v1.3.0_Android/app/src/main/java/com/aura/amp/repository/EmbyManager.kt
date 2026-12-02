package com.aura.amp.repository

import com.aura.amp.i18n.tr

import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class EmbyUser(val id: String, val name: String, val hasPassword: Boolean)
data class EmbyConnectionResult(val token: String, val userId: String, val userName: String, val serverId: String)

/** Emby-only account and library requests. The caller keeps this state separate from other media servers. */
object EmbyManager {
    private const val CLIENT = "AuraAmp"
    private const val VERSION = "2.0.0"

    suspend fun fetchUsers(baseUrl: String): List<EmbyUser> = withContext(Dispatchers.IO) {
        val json = request(baseUrl, "/Users/Public") ?: return@withContext emptyList()
        val array = when (json) {
            is JSONArray -> json
            is JSONObject -> json.optJSONArray("Items") ?: JSONArray()
            else -> JSONArray()
        }
        (0 until array.length()).mapNotNull { i ->
            val user = array.optJSONObject(i) ?: return@mapNotNull null
            user.optString("Id").takeIf { it.isNotBlank() }?.let {
                EmbyUser(it, user.optString("Name", "Emby user"), user.optBoolean("HasPassword", true))
            }
        }
    }

    suspend fun authenticate(baseUrl: String, username: String, password: String): EmbyConnectionResult? = withContext(Dispatchers.IO) {
        if (username.isBlank()) return@withContext null
        val header = authHeader()
        val response = request(baseUrl, "/Users/AuthenticateByName", method = "POST", header = header,
            body = JSONObject().put("Username", username.trim()).put("Pw", password)) as? JSONObject ?: return@withContext null
        val user = response.optJSONObject("User") ?: return@withContext null
        val token = response.optString("AccessToken").takeIf { it.isNotBlank() } ?: return@withContext null
        EmbyConnectionResult(token, user.optString("Id"), user.optString("Name", username.trim()), response.optString("ServerId"))
    }

    suspend fun fetchMusic(baseUrl: String, userId: String, token: String): List<Track> = withContext(Dispatchers.IO) {
        if (userId.isBlank() || token.isBlank()) return@withContext emptyList()
        val all = mutableListOf<Track>()
        val views = request(baseUrl, "/Users/${enc(userId)}/Views", token = token) as? JSONObject
            ?: return@withContext emptyList()
        val viewItems = views.optJSONArray("Items") ?: JSONArray()
        for (i in 0 until viewItems.length()) {
            val viewId = viewItems.optJSONObject(i)?.optString("Id").orEmpty()
            if (viewId.isBlank()) continue
            var start = 0
            while (true) {
                val path = "/Users/${enc(userId)}/Items?ParentId=${enc(viewId)}&Recursive=true&IncludeItemTypes=Audio&Fields=MediaSources,Album,Artists&StartIndex=$start&Limit=500"
                val response = request(baseUrl, path, token = token) as? JSONObject ?: break
                val items = response.optJSONArray("Items") ?: break
                if (items.length() == 0) break
                for (j in 0 until items.length()) parseTrack(baseUrl, userId, token, items.optJSONObject(j))?.let(all::add)
                start += items.length()
                if (start >= response.optInt("TotalRecordCount", start) || items.length() < 500) break
            }
        }
        all.distinctBy { it.id }
    }

    private fun parseTrack(base: String, userId: String, token: String, item: JSONObject?): Track? {
        item ?: return null
        val id = item.optString("Id").takeIf { it.isNotBlank() } ?: return null
        val name = item.optString("Name").ifBlank { "Untitled audio" }
        val tokenQuery = "api_key=${enc(token)}"
        val artists = item.optJSONArray("Artists")
        val artist = artists?.optString(0)?.takeIf { it.isNotBlank() } ?: item.optString("AlbumArtist", "Emby")
        val stream = "${apiBase(base)}/Audio/${enc(id)}/stream?Static=true&UserId=${enc(userId)}&$tokenQuery"
        val image = "${apiBase(base)}/Items/${enc(id)}/Images/Primary?maxWidth=480&$tokenQuery"
        return Track(
            id = "emby:$id", title = name, artist = artist,
            album = item.optString("Album", ""), coverUrl = image, streamUrl = stream,
            origin = "emby", durationSeconds = item.optLong("RunTimeTicks", 0L).div(10_000_000L).toInt(),
        )
    }

    private fun request(
        baseUrl: String,
        path: String,
        token: String = "",
        method: String = "GET",
        header: String = authHeader(token),
        body: JSONObject? = null,
    ): Any? {
        return try {
            val connection = (URL(apiBase(baseUrl) + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", header)
                if (body != null) { doOutput = true; outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) } }
            }
            if (connection.responseCode !in 200..299) null else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            }
        } catch (_: Exception) { null }
    }

    private fun apiBase(value: String): String {
        val cleaned = value.trim().trimEnd('/')
        return if (cleaned.endsWith("/emby", ignoreCase = true)) cleaned else "$cleaned/emby"
    }

    private fun authHeader(token: String = ""): String = "Emby Client=\"$CLIENT\", Device=\"Android\", DeviceId=\"auraamp-android\", Version=\"$VERSION\"" +
        if (token.isBlank()) "" else ", Token=\"$token\""

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
