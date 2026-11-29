package no.aura.box.jvm

internal class AuraIptvProfileSettings(private val prefs: JvmPrefs) {
    fun load(): PluginSettings {
        val currentType = prefs.getString("auraiptv.type") ?: "m3u"
        val m3uUrl = prefs.getString("auraiptv.m3u_url")
        val xtreamServer = prefs.getString("auraiptv.xtream_server")
        val xtreamUser = prefs.getString("auraiptv.xtream_user")
        val xtreamPassSet = prefs.getString("auraiptv.xtream_pass") != null
        val hdhrIp = prefs.getString("auraiptv.hdhomerun_ip")
        val epgUrl = prefs.getString("auraiptv.epg_url")

        val connectionFields = listOf(
            PluginField("iptv.type", "select", "Spillelistetype", "Velg format for din IPTV-tjeneste eller TV-tuner", null, currentType, true,
                listOf(
                    "m3u" to "M3U / M3U8 spilleliste-URL",
                    "xtream" to "Xtream Codes API",
                    "hdhomerun" to "HDHomeRun i lokalnettet"
                )
            ),
            PluginField("iptv.m3u_url", "text", "M3U / M3U8 URL", "Full HTTPS-lenke til spillelisten din", "https://example.com/playlist.m3u8", m3uUrl, !m3uUrl.isNullOrBlank(), emptyList()),
            PluginField("iptv.xtream_server", "text", "Xtream Server URL", "F.eks. http://iptvserver.com:8080", "http://server:port", xtreamServer, !xtreamServer.isNullOrBlank(), emptyList()),
            PluginField("iptv.xtream_user", "text", "Xtream Brukernavn", null, "Brukernavn", xtreamUser, !xtreamUser.isNullOrBlank(), emptyList()),
            PluginField("iptv.xtream_pass", "secret", "Xtream Passord", null, "Passord", null, xtreamPassSet, emptyList()),
            PluginField("iptv.hdhomerun_ip", "text", "HDHomeRun IP-adresse", "Lokal IP-adresse til din HDHomeRun tuner", "192.168.1.50", hdhrIp, !hdhrIp.isNullOrBlank(), emptyList()),
        )

        val epgFields = listOf(
            PluginField("iptv.epg_url", "text", "XMLTV EPG URL", "Valgfri lenke til programguide (EPG) i XMLTV / .xml format", "https://example.com/epg.xml", epgUrl, !epgUrl.isNullOrBlank(), emptyList())
        )

        val isConfigured = when (currentType) {
            "m3u" -> !m3uUrl.isNullOrBlank()
            "xtream" -> !xtreamServer.isNullOrBlank() && !xtreamUser.isNullOrBlank()
            "hdhomerun" -> !hdhrIp.isNullOrBlank()
            else -> false
        }

        return PluginSettings(
            sections = listOf(
                PluginSection("connection", "Tilkobling (Spilleliste)", "BYO-spilleliste. AuraBox leveres helt uten forhåndslastede kanaler.", connectionFields),
                PluginSection("epg", "Programguide (EPG)", "Elektronisk programguide som viser hva som går på TV nå og neste program.", epgFields),
            ),
            notice = if (!isConfigured) "Legg inn din spilleliste eller TV-tuner for å aktivere direktesendt TV." else null
        )
    }

    fun save(values: Map<String, Any?>): PluginSettings {
        values.forEach { (key, value) ->
            when (key) {
                "iptv.type" -> (value as? String)?.let { prefs.putString("auraiptv.type", it) }
                "iptv.m3u_url" -> {
                    val url = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.m3u_url", url)
                }
                "iptv.xtream_server" -> {
                    val srv = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.xtream_server", srv)
                }
                "iptv.xtream_user" -> {
                    val u = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.xtream_user", u)
                }
                "iptv.xtream_pass" -> {
                    val p = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.xtream_pass", p)
                }
                "iptv.hdhomerun_ip" -> {
                    val ip = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.hdhomerun_ip", ip)
                }
                "iptv.epg_url" -> {
                    val e = (value as? String)?.trim()?.takeIf { it.isNotEmpty() }
                    prefs.putString("auraiptv.epg_url", e)
                }
            }
        }
        return load()
    }
}
