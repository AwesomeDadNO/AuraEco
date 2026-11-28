package no.aura.box

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import no.aura.box.ui.Pill
import no.aura.os.v2.tmdb.Json
import no.aura.os.v2.tmdb.list
import no.aura.os.v2.tmdb.obj
import no.aura.os.v2.tmdb.str
import kotlin.time.Clock
import kotlin.time.Instant

internal const val EuroLeagueId = -2024L
private const val EuroSecret = "sport.euro.football-data"

internal class EuroFixtures(private val platform: AuraPlatform) {
    private var token by mutableStateOf(platform.store.getSecret(EuroSecret))
    private var lastAt = 0L
    private var previous: List<FootballMatch>? = null
    val configured get() = !token.isNullOrBlank()

    fun saveKey(value: String): Boolean {
        val key = value.trim()
        if (key.length > 256 || key.any { !it.isLetterOrDigit() && it !in "._-" }) return false
        platform.store.putSecret(EuroSecret, key.ifBlank { null })
        token = key.ifBlank { null }
        lastAt = 0
        previous = null
        return true
    }

    suspend fun matches(): List<FootballMatch>? {
        val key = token ?: return emptyList()
        val now = Clock.System.now().epochSeconds
        if (now - lastAt < 900) return previous
        lastAt = now
        val body = Net.text("https://api.football-data.org/v4/competitions/EC/matches", mapOf("X-Auth-Token" to key))
        if (token != key) return null
        val root = body?.let { Json.parse(it).obj() } ?: return previous
        val rows = root["matches"] as? List<*> ?: return previous
        return rows.mapNotNull { row -> row.obj()?.let(::parseEuroFixture) }
            .filter { it.startsAtEpochSeconds >= now - 30 * 86400 }
            .also { previous = it }
    }
}

internal fun parseEuroFixture(row: Map<String, Any?>): FootballMatch? {
    val id = (row["id"] as? Number)?.toLong()?.takeIf { it > 0 } ?: return null
    val kickoff = row.str("utcDate")?.let { runCatching { Instant.parse(it) }.getOrNull() } ?: return null
    val state = row.str("status") ?: return null
    if (state !in setOf("SCHEDULED", "TIMED", "IN_PLAY", "PAUSED", "FINISHED")) return null
    val home = row["homeTeam"].obj() ?: return null
    val away = row["awayTeam"].obj() ?: return null
    val local = kickoff.toLocalDateTime(TimeZone.currentSystemDefault())
    val score = row["score"].obj()?.get("fullTime").obj()
    val a = (score?.get("home") as? Number)?.toInt()
    val b = (score?.get("away") as? Number)?.toInt()
    return FootballMatch(
        id = -id, league = "UEFA EURO", leagueId = EuroLeagueId, source = FootballSource.Euro,
        home = home.str("name") ?: return null, away = away.str("name") ?: return null,
        score = if (a != null && b != null) "$a – $b" else "–",
        status = when (state) {
            "IN_PLAY" -> t("Live")
            "PAUSED" -> t("Half-time")
            "FINISHED" -> t("Full time")
            else -> local.hour.toString().padStart(2, '0') + ":" + local.minute.toString().padStart(2, '0')
        },
        live = state == "IN_PLAY" || state == "PAUSED", finished = state == "FINISHED",
        homeLogo = home.str("crest")?.takeIf { it.startsWith("https://crests.football-data.org/") },
        awayLogo = away.str("crest")?.takeIf { it.startsWith("https://crests.football-data.org/") },
        startsAtEpochSeconds = kickoff.epochSeconds, day = local.date.toString(),
    )
}

@Composable
internal fun EuroApiKeySetting(source: EuroFixtures) {
    var key by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(t("UEFA EURO uses football-data.org. Add your own key for fixtures and scores."), color = Color.LightGray, fontSize = 13.sp)
        OutlinedTextField(key, { key = it.take(256) }, Modifier.widthIn(max = 360.dp).fillMaxWidth(),
            label = { Text(t("football-data.org API key")) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation())
        Pill(t("Save")) { invalid = !source.saveKey(key); if (!invalid) key = "" }
        if (source.configured) Pill(t("Remove key")) { source.saveKey(""); key = ""; invalid = false }
        if (invalid) Text(t("Invalid API key format."), color = Color(0xFFFF822B), fontSize = 13.sp)
    }
}

