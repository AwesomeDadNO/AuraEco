package no.aura.launcher

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import javax.net.ssl.HttpsURLConnection

private val tomatoCache = android.util.LruCache<String, String>(100)

internal suspend fun tomatoRating(imdb: String?): String? {
    val key = BuildConfig.OMDB_API_KEY
    if (key.isBlank() || imdb == null || !imdb.matches(Regex("tt[0-9]{1,10}"))) return null
    tomatoCache.get(imdb)?.let { return it.ifEmpty { null } }
    return withContext(Dispatchers.IO) {
        val result = runCatching {
            val connection = URL("https://www.omdbapi.com/?i=$imdb&apikey=$key").openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 3500
                connection.readTimeout = 3500
                if (connection.responseCode != 200) return@runCatching null
                val body = connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
                if (body.optString("Response") != "True") return@runCatching null
                val scores = body.optJSONArray("Ratings")
                (0 until (scores?.length() ?: 0)).firstNotNullOfOrNull { index ->
                    scores?.optJSONObject(index)?.takeIf { it.optString("Source") == "Rotten Tomatoes" }
                        ?.optString("Value")?.takeIf { it.matches(Regex("(100|[0-9]{1,2})%")) }
                }.orEmpty()
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
        if (result != null) tomatoCache.put(imdb, result)
        result?.ifEmpty { null }
    }
}
