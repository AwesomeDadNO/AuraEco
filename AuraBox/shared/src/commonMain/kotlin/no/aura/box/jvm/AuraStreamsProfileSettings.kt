package no.aura.box.jvm

import no.aura.box.t
import no.aura.compat.Http
import no.aura.compat.HttpExchange
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.obj
import no.aura.os.v2.ultramax.UltraCode

private suspend fun checkTorBox(token: String): HttpExchange =
    Http.send("GET", "https://api.torbox.app/v1/api/user/me",
        headers = mapOf("Authorization" to "Bearer $token"), connectTimeoutMs = 4_000,
        readTimeoutMs = 5_000, maxBody = 64_000)

internal class AuraStreamsProfileSettings(
    private val prefs: JvmPrefs,
    private val validateTorBox: suspend (String) -> HttpExchange = ::checkTorBox,
) {
    fun load(): PluginSettings {
        val debridKeys = listOf("torbox", "realdebrid", "alldebrid", "premiumize")
        val hasAnyKey = debridKeys.any { prefs.getString("aurastreams.key.$it") != null }

        val debridFields = listOf(
            PluginField("key.torbox", "secret", "TorBox", t("Use the API key from your TorBox account."), "API-nøkkel", null, prefs.getString("aurastreams.key.torbox") != null, emptyList()),
            PluginField("key.realdebrid", "secret", "RealDebrid", null, "API-nøkkel", null, prefs.getString("aurastreams.key.realdebrid") != null, emptyList()),
            PluginField("key.alldebrid", "secret", "AllDebrid", null, "API-nøkkel", null, prefs.getString("aurastreams.key.alldebrid") != null, emptyList()),
            PluginField("key.premiumize", "secret", "Premiumize", null, "API-nøkkel", null, prefs.getString("aurastreams.key.premiumize") != null, emptyList()),
        )

        val sourceFields = listOf(
            PluginField("source.torrentio", "toggle", "Torrentio", "Offentlig torrent-indekser", null, prefs.getBoolean("aurastreams.source.torrentio", true), true, emptyList()),
            PluginField("source.comet", "toggle", "Comet", "Hurtig torrent-indekser", null, prefs.getBoolean("aurastreams.source.comet", true), true, emptyList()),
            PluginField("source.mediafusion", "toggle", "MediaFusion", "Ekstra kilder", null, prefs.getBoolean("aurastreams.source.mediafusion", false), true, emptyList()),
        )

        val resultFields = listOf(
            PluginField("cachedOnly", "toggle", "Bare klare til avspilling (cached)", "Viser kilder som starter umiddelbart", null, prefs.getBoolean("aurastreams.cachedOnly", true), true, emptyList()),
            PluginField("samsungFix", "toggle", "Samsung TV fargetilpasning", "Prioriterer HDR10 fremfor DV profil 5 for å unngå grå letterbox", null, prefs.getBoolean("aurastreams.samsungFix", true), true, emptyList()),
            PluginField("maxResolution", "select", "Høyeste oppløsning", null, null, prefs.getString("aurastreams.maxResolution") ?: "2160p", true,
                listOf("any" to "Alle", "2160p" to "4K UHD", "1080p" to "1080p FHD", "720p" to "720p HD")
            )
        )

        return PluginSettings(
            sections = listOf(
                PluginSection("debrid", "Debrid-tjenester", "Skriv inn API-nøkkelen for tjenestene du bruker. Nøklene følger denne profilen via AuraSync.", debridFields),
                PluginSection("sources", "Kilder", "Tilleggene AuraStreams spør i parallell for hver tittel.", sourceFields),
                PluginSection("results", "Bilde & Sortering", "Optimalisering for din TV-skjerm.", resultFields),
            ),
            notice = if (!hasAnyKey) "Legg til minst én debrid-tjeneste for å få spillbare strømmer." else null
        )
    }

    suspend fun save(values: Map<String, Any?>): Pair<PluginSettings?, String?> {
        val changes = linkedMapOf<String, String?>()
        for ((key, value) in values) {
            when (key) {
                "key.torbox", "key.realdebrid", "key.alldebrid", "key.premiumize" -> {
                    val token = (value as? String)?.trim()?.takeIf(String::isNotEmpty)
                    if (value != null && (token == null || token.length > 300 ||
                            token.any { it.isWhitespace() || it.isISOControl() })) {
                        return null to t("Enter a valid API key.")
                    }
                    if (key == "key.torbox" && token != null && UltraCode.parse(token) != null) {
                        return null to t("Enter the provider API key. The UltraMax code belongs in the UltraMax tab.")
                    }
                    changes["aurastreams.$key"] = token
                }
                "source.torrentio", "source.comet", "source.mediafusion", "cachedOnly", "samsungFix" -> {
                    val enabled = value as? Boolean ?: return null to t("Could not save the plugin settings.")
                    changes["aurastreams.$key"] = enabled.toString()
                }
                "maxResolution" -> {
                    val resolution = (value as? String)?.takeIf { it in setOf("any", "2160p", "1080p", "720p") }
                        ?: return null to t("Could not save the plugin settings.")
                    changes["aurastreams.$key"] = resolution
                }
                else -> return null to t("Could not save the plugin settings.")
            }
        }
        changes["aurastreams.key.torbox"]?.let { token ->
            val response = validateTorBox(token)
            if (response.code == 401 || response.code == 403) return null to t("TorBox rejected the API key.")
            val accepted = runCatching { Json.parse(response.body).obj()?.get("success") == true }.getOrDefault(false)
            if (response.code != 200 || !accepted) return null to t("Could not verify the TorBox API key. Try again.")
        }
        for ((key, value) in changes) {
            if (!prefs.putString(key, value) || prefs.getString(key) != value) {
                return null to t("Could not save the plugin settings.")
            }
        }
        return load() to null
    }
}
