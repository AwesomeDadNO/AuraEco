package no.aura.amp.desktop.ui.components

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val timeFmt = DateTimeFormatter.ofPattern("HH:mm")
private val dateFmt = DateTimeFormatter.ofPattern("EEE d. MMM", Locale.forLanguageTag("nb-NO"))

internal actual fun currentClockDisplay(): Pair<String, String> {
    val now = LocalDateTime.now()
    return now.format(timeFmt) to now.format(dateFmt)
}
