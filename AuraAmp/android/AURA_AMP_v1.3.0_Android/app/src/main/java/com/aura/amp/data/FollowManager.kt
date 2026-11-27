package com.aura.amp.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class FollowedArtist(val name: String, val cover: String = "", val id: String = "")

object FollowManager {
    private const val PREF_FOLLOWED = "aura_followed_artists"
    private val _followedArtists = MutableStateFlow<List<FollowedArtist>>(emptyList())
    val followedArtists: StateFlow<List<FollowedArtist>> = _followedArtists.asStateFlow()

    fun init(context: Context) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val str = prefs.getString(PREF_FOLLOWED, "[]") ?: "[]"
        try {
            val arr = JSONArray(str)
            val list = mutableListOf<FollowedArtist>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(FollowedArtist(obj.optString("name"), obj.optString("cover"), obj.optString("id")))
            }
            _followedArtists.value = list
        } catch (_: Exception) {}
    }

    fun isFollowing(name: String, id: String = ""): Boolean {
        return if (id.isNotBlank()) _followedArtists.value.any { it.id == id }
        else _followedArtists.value.any { it.id.isBlank() && it.name.equals(name, ignoreCase = true) }
    }

    fun toggleFollow(context: Context, name: String, cover: String = "", id: String = ""): Boolean {
        val current = _followedArtists.value.toMutableList()
        val index = if (id.isNotBlank()) current.indexOfFirst { it.id == id }
        else current.indexOfFirst { it.id.isBlank() && it.name.equals(name, ignoreCase = true) }
        val isNowFollowing: Boolean

        if (index >= 0) {
            current.removeAt(index)
            isNowFollowing = false
        } else {
            current.add(0, FollowedArtist(name, cover, id))
            isNowFollowing = true
        }

        _followedArtists.value = current
        save(context, current)
        return isNowFollowing
    }

    private fun save(context: Context, list: List<FollowedArtist>) {
        val prefs = context.getSharedPreferences("aura_data", Context.MODE_PRIVATE)
        val arr = JSONArray()
        list.forEach { a ->
            arr.put(JSONObject().put("name", a.name).put("cover", a.cover).put("id", a.id))
        }
        prefs.edit().putString(PREF_FOLLOWED, arr.toString()).apply()
    }
}
