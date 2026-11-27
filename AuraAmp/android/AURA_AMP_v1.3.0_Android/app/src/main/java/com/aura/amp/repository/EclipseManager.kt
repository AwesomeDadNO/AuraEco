package com.aura.amp.repository

import android.content.Context
import com.aura.amp.data.UserPreferences
import com.aura.amp.ui.model.Track
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

object EclipseManager {

    fun getManifestUrl(context: Context): String {
        val arlToken = UserPreferences.getDeezerArlToken(context)
        if (arlToken.isBlank()) return ""
        return "https://eclipse.ultramax.vip/$arlToken/manifest.json"
    }

    /**
     * Validates Deezer ARL Token against Eclipse manifest endpoint.
     */
    suspend fun validateArlToken(arlToken: String): Boolean = withContext(Dispatchers.IO) {
        if (arlToken.isBlank()) return@withContext false
        try {
            val url = URL("https://eclipse.ultramax.vip/$arlToken/manifest.json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            return@withContext conn.responseCode == 200
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Resolves FULL MP3 Audio Stream URL using Eclipse Deezer ARL by mapping track to real Deezer ID.
     */
    suspend fun resolveFullStreamUrl(context: Context, track: Track, fallbackUrl: String): String = withContext(Dispatchers.IO) {
        val arlToken = UserPreferences.getDeezerArlToken(context)
        if (arlToken.isBlank()) {
            return@withContext fallbackUrl
        }

        var deezerId = track.id.removePrefix("deezer:")
        // If track ID is not purely numeric (e.g. iTunes ID), search Deezer to get real numeric track ID
        if (!deezerId.all { it.isDigit() }) {
            try {
                val query = "${track.artist} ${track.title}".trim()
                val searchUrl = "https://api.deezer.com/search?q=${java.net.URLEncoder.encode(query, "UTF-8")}"
                val jsonStr = URL(searchUrl).readText()
                val json = JSONObject(jsonStr)
                val data = json.optJSONArray("data")
                if (data != null && data.length() > 0) {
                    deezerId = data.getJSONObject(0).optString("id", track.id)
                }
            } catch (_: Exception) {}
        }

        try {
            val urlStr = "https://eclipse.ultramax.vip/$arlToken/stream/$deezerId"
            val conn = URL(urlStr).openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.connectTimeout = 5000
            conn.readTimeout = 5000
            conn.setRequestProperty("User-Agent", "AURA-AMP/2.0")

            if (conn.responseCode in 200..299) {
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                if (body.startsWith("{")) {
                    val json = JSONObject(body)
                    val streamUrl = json.optString("url", "")
                    if (streamUrl.isNotBlank()) {
                        return@withContext streamUrl
                    }
                }
            }
        } catch (_: Exception) {}

        fallbackUrl
    }
}
