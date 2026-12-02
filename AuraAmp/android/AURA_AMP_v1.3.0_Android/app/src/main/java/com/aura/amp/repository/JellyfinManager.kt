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

data class JellyfinUser(val id: String, val name: String, val hasPassword: Boolean)
data class JellyfinConnectionResult(val token: String, val userId: String, val userName: String)

/** Jellyfin-specific login and library client. It does not share server state or API logic with Emby. */
object JellyfinManager {
    private const val CLIENT = "AuraAmp"
    private const val DEVICE = "Android"
    private const val DEVICE_ID = "auraamp-android"
    private const val VERSION = "2.0.0"

    suspend fun fetchUsers(baseUrl: String): List<JellyfinUser> = withContext(Dispatchers.IO) {
        val response = request(baseUrl, "/Users/Public") as? JSONArray ?: return@withContext emptyList()
        (0 until response.length()).mapNotNull { index ->
            val user = response.optJSONObject(index) ?: return@mapNotNull null
            user.optString("Id").takeIf { it.isNotBlank() }?.let {
                JellyfinUser(it, user.optString("Name", "Jellyfin user"), user.optBoolean("HasPassword", true))
            }
        }
    }

    suspend fun authenticate(baseUrl: String, username: String, password: String): JellyfinConnectionResult? = withContext(Dispatchers.IO) {
        if (username.isBlank()) return@withContext null
        val response = request(baseUrl, "/Users/AuthenticateByName", method = "POST", body =
            JSONObject().put("Username", username.trim()).put("Pw", password)) as? JSONObject ?: return@withContext null
        val user = response.optJSONObject("User") ?: return@withContext null
        val token = response.optString("AccessToken").takeIf { it.isNotBlank() } ?: return@withContext null
        JellyfinConnectionResult(token, user.optString("Id"), user.optString("Name", username.trim()))
    }

    suspend fun fetchMusic(baseUrl: String, userId: String, token: String): List<Track> = withContext(Dispatchers.IO) {
        if (userId.isBlank() || token.isBlank()) return@withContext emptyList()
        val rootViews = request(baseUrl, "/Users/${enc(userId)}/Views", token = token) as? JSONObject
            ?: return@withContext emptyList()
        val views = rootViews.optJSONArray("Items") ?: JSONArray()
        val tracks = mutableListOf<Track>()
        for (index in 0 until views.length()) {
            val viewId = views.optJSONObject(index)?.optString("Id").orEmpty()
            if (viewId.isBlank()) continue
            var startIndex = 0
            while (true) {
                val path = "/Users/${enc(userId)}/Items?ParentId=${enc(viewId)}&Recursive=true&IncludeItemTypes=Audio&Fields=MediaSources,Album,Artists&StartIndex=$startIndex&Limit=500"
                val page = request(baseUrl, path, token = token) as? JSONObject ?: break
                val items = page.optJSONArray("Items") ?: break
                if (items.length() == 0) break
                for (itemIndex in 0 until items.length()) {
                    parseTrack(baseUrl, userId, token, items.optJSONObject(itemIndex))?.let(tracks::add)
                }
                startIndex += items.length()
                if (startIndex >= page.optInt("TotalRecordCount", startIndex) || items.length() < 500) break
            }
        }
        tracks.distinctBy { it.id }
    }

    private fun parseTrack(baseUrl: String, userId: String, token: String, item: JSONObject?): Track? {
        item ?: return null
        val itemId = item.optString("Id").takeIf { it.isNotBlank() } ?: return null
        val tokenQuery = "api_key=${enc(token)}"
        val artist = item.optJSONArray("Artists")?.optString(0)?.takeIf { it.isNotBlank() }
            ?: item.optString("AlbumArtist", "Jellyfin")
        val stream = "${base(baseUrl)}/Audio/${enc(itemId)}/stream?Static=true&UserId=${enc(userId)}&$tokenQuery"
        val artwork = "${base(baseUrl)}/Items/${enc(itemId)}/Images/Primary?maxWidth=480&$tokenQuery"
        return Track(
            id = "jellyfin:$itemId", title = item.optString("Name").ifBlank { "Untitled audio" },
            artist = artist, album = item.optString("Album", ""), coverUrl = artwork,
            streamUrl = stream, origin = "jellyfin",
            durationSeconds = (item.optLong("RunTimeTicks", 0L) / 10_000_000L).toInt(),
        )
    }

    private fun request(
        baseUrl: String,
        path: String,
        token: String = "",
        method: String = "GET",
        body: JSONObject? = null,
    ): Any? {
        return try {
            val connection = (URL(base(baseUrl) + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 10_000
                readTimeout = 15_000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Content-Type", "application/json")
                setRequestProperty("Authorization", authHeader(token))
                if (body != null) { doOutput = true; outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) } }
            }
            if (connection.responseCode !in 200..299) null else {
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                if (text.trimStart().startsWith("[")) JSONArray(text) else JSONObject(text)
            }
        } catch (_: Exception) { null }
    }

    private fun base(value: String) = value.trim().trimEnd('/')
    private fun authHeader(token: String): String = "MediaBrowser Client=\"$CLIENT\", Device=\"$DEVICE\", DeviceId=\"$DEVICE_ID\", Version=\"$VERSION\"" +
        if (token.isBlank()) "" else ", Token=\"$token\""
    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
