package com.aura.amp.repository

import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class PlexPinResponse(
    val id: Long,
    val code: String
)

data class PlexUser(
    val id: String,
    val name: String,
    val isHomeUser: Boolean = false
)

object PlexManager {
    private const val CLIENT_ID = "aura_amp_v2_mobile_client"

    suspend fun generatePin(): PlexPinResponse? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://plex.tv/pins.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-Plex-Product", "AURA AMP")
            conn.setRequestProperty("X-Plex-Client-Identifier", CLIENT_ID)
            conn.connectTimeout = 8000
            conn.readTimeout = 8000

            if (conn.responseCode in 200..299) {
                val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(jsonStr)
                val pinObj = root.optJSONObject("pin") ?: root
                val id = pinObj.optLong("id", 0)
                val code = pinObj.optString("code", "")
                if (id > 0 && code.isNotBlank()) {
                    return@withContext PlexPinResponse(id, code.uppercase())
                }
            }
        } catch (_: Exception) {}
        null
    }

    suspend fun pollPin(pinId: Long): String? = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://plex.tv/pins/$pinId.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-Plex-Client-Identifier", CLIENT_ID)
            conn.connectTimeout = 8000
            conn.readTimeout = 8000

            if (conn.responseCode in 200..299) {
                val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                val root = JSONObject(jsonStr)
                val pinObj = root.optJSONObject("pin") ?: root
                val token = pinObj.optString("auth_token", "").ifBlank { pinObj.optString("authToken", "") }
                if (token.isNotBlank() && token != "null") {
                    return@withContext token
                }
            }
        } catch (_: Exception) {}
        null
    }

    suspend fun fetchUsers(token: String): List<PlexUser> = withContext(Dispatchers.IO) {
        val users = mutableListOf<PlexUser>()
        try {
            val url = URL("https://plex.tv/api/v2/home/users")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("X-Plex-Token", token)
            conn.setRequestProperty("X-Plex-Client-Identifier", CLIENT_ID)

            if (conn.responseCode == 200) {
                val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONArray(jsonStr)
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    users.add(
                        PlexUser(
                            id = obj.optString("id", "$i"),
                            name = obj.optString("title", obj.optString("name", "Profile")),
                            isHomeUser = true
                        )
                    )
                }
            }
        } catch (_: Exception) {}

        if (users.isEmpty()) {
            try {
                val url = URL("https://plex.tv/api/v2/user")
                val conn = url.openConnection() as HttpURLConnection
                conn.requestMethod = "GET"
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty("X-Plex-Token", token)
                conn.setRequestProperty("X-Plex-Client-Identifier", CLIENT_ID)

                if (conn.responseCode == 200) {
                    val jsonStr = conn.inputStream.bufferedReader().use { it.readText() }
                    val json = JSONObject(jsonStr)
                    users.add(
                        PlexUser(
                            id = json.optString("id", "main"),
                            name = json.optString("username", json.optString("title", "Plex Account")),
                            isHomeUser = false
                        )
                    )
                }
            } catch (_: Exception) {}
        }
        users
    }

    suspend fun fetchPlexTracks(token: String): List<Track> = withContext(Dispatchers.IO) {
        val tracks = mutableListOf<Track>()
        try {
            val resUrl = URL("https://plex.tv/api/v2/resources?includeHttps=1&X-Plex-Token=$token&X-Plex-Client-Identifier=$CLIENT_ID")
            val resConn = resUrl.openConnection() as HttpURLConnection
            resConn.requestMethod = "GET"
            resConn.setRequestProperty("Accept", "application/json")

            if (resConn.responseCode == 200) {
                val jsonStr = resConn.inputStream.bufferedReader().use { it.readText() }
                val arr = JSONArray(jsonStr)
                for (i in 0 until arr.length()) {
                    val server = arr.getJSONObject(i)
                    if (server.optString("provides").contains("server")) {
                        val serverName = server.optString("name", "Plex Server")
                        val connections = server.optJSONArray("connections")
                        var baseUri = ""
                        if (connections != null) {
                            for (c in 0 until connections.length()) {
                                val connObj = connections.getJSONObject(c)
                                val uri = connObj.optString("uri", "")
                                if (uri.isNotBlank()) {
                                    baseUri = uri.trimEnd('/')
                                    break
                                }
                            }
                        }

                        if (baseUri.isNotBlank()) {
                            try {
                                val catalogUrl = URL("$baseUri/library/all?type=10&X-Plex-Token=$token")
                                val catalogConn = catalogUrl.openConnection() as HttpURLConnection
                                catalogConn.requestMethod = "GET"
                                catalogConn.setRequestProperty("Accept", "application/json")

                                if (catalogConn.responseCode == 200) {
                                    val catJsonStr = catalogConn.inputStream.bufferedReader().use { it.readText() }
                                    val catJson = JSONObject(catJsonStr)
                                    val mc = catJson.optJSONObject("MediaContainer")
                                    val metadata = mc?.optJSONArray("Metadata")
                                    if (metadata != null) {
                                        for (m in 0 until metadata.length()) {
                                            val el = metadata.getJSONObject(m)
                                            val media = el.optJSONArray("Media")?.optJSONObject(0)
                                            val part = media?.optJSONArray("Part")?.optJSONObject(0)
                                            val key = part?.optString("key", "") ?: ""
                                            val thumb = el.optString("thumb", "")

                                            val streamUrl = if (key.isNotBlank()) "$baseUri$key?X-Plex-Token=$token" else ""
                                            val coverUrl = if (thumb.isNotBlank()) "$baseUri$thumb?X-Plex-Token=$token" else ""

                                            tracks.add(
                                                Track(
                                                    id = "plex:${el.optString("ratingKey", "px_$m")}",
                                                    title = el.optString("title", "Untitled Track"),
                                                    artist = el.optString("grandparentTitle", el.optString("originalTitle", serverName)),
                                                    album = el.optString("parentTitle", serverName),
                                                    coverUrl = coverUrl,
                                                    streamUrl = streamUrl,
                                                    origin = "plex",
                                                    durationSeconds = el.optInt("duration", 0) / 1000
                                                )
                                            )
                                        }
                                    }
                                }
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        tracks.distinctBy { it.id }
    }
}
