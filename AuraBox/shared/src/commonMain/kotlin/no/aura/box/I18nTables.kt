package no.aura.box

/** Filled in by the translation tables (see I18nTables*.kt): English text → [nb, de, fr, es, pt, nl, da, sv, pl, ru, uk, ja, ko, zh]. */
internal object I18nTables {
    val rows: Map<String, Array<String>> by lazy { buildMap { I18nParts.all.forEach { putAll(it) } } }
}

internal object I18nParts {
    val all: List<Map<String, Array<String>>> get() = listOf(I18nPart1, I18nPart2, I18nPart3, I18nPart4, I18nReleaseAlerts)
}

private val I18nReleaseAlerts = mapOf(
    "Play from %s" to arrayOf("Spill av fra %s"),
    "Profile" to arrayOf("Profil"),
    "Connections" to arrayOf("Tilkoblinger"),
    "Modules" to arrayOf("Moduler"),
    "Home app" to arrayOf("Hjemapp"),
    "Users" to arrayOf("Brukere"),
    "Favorite apps" to arrayOf("Favorittapper"),
    "Edit favorite apps" to arrayOf("Rediger favorittapper"),
    "Notifications" to arrayOf("Varsler"),
    "No new releases" to arrayOf("Ingen nye utgivelser"),
    "Mark all as read" to arrayOf("Merk alle som lest"),
    "Movie released" to arrayOf("Filmen er ute"),
    "New episode" to arrayOf("Ny episode"),
    "New single" to arrayOf("Ny singel"),
    "New EP" to arrayOf("Ny EP"),
    "New album" to arrayOf("Nytt album"),
    "Coming soon" to arrayOf("Kommer snart"),
    "No upcoming releases" to arrayOf("Ingen kommende utgivelser"),
    "Followed artists" to arrayOf("Artister du følger"),
    "Fullscreen player" to arrayOf("Fullskjermspiller"),
    "Exit fullscreen" to arrayOf("Avslutt fullskjerm"),
    "Screensaver settings" to arrayOf("Skjermsparerinnstillinger"),
    "Auto start" to arrayOf("Start automatisk"),
    "Shuffle screensaver" to arrayOf("Bytt skjermsparer"),
    "Manual" to arrayOf("Manuelt"),
    "Choose" to arrayOf("Velg"),
    "Screensaver mode" to arrayOf("Skjermsparermodus"),
    "Exit screensaver mode" to arrayOf("Avslutt skjermsparermodus"),
    "Lyrics" to arrayOf("Sangtekst"),
    "Loading lyrics …" to arrayOf("Henter sangtekst …"),
    "Lyrics unavailable" to arrayOf("Sangtekst er utilgjengelig"),
)
