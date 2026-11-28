package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import no.aura.box.ui.Orange
import no.aura.box.ui.SurfaceColor

val LocalSportsBanner = staticCompositionLocalOf<(@Composable () -> Unit)?> { null }

@Composable
internal fun SportsLiveBanner(sports: Sports, visible: Boolean, modifier: Modifier = Modifier) {
    val enabled = visible && sports.alertsEnabled && sports.configured
    LaunchedEffect(enabled, sports.providerRevision) {
        while (enabled) { sports.refresh(); delay(60_000) }
    }
    var banner by remember { mutableStateOf<FootballMatch?>(null) }
    val previous = remember(sports, enabled, sports.providerRevision) { mutableMapOf<Long, FootballMatch>() }
    val fixtures = sports.matches
    LaunchedEffect(enabled, fixtures, previous) {
        if (!enabled) { banner = null; return@LaunchedEffect }
        val current = fixtures ?: return@LaunchedEffect
        val update = current.firstOrNull { game ->
            if (!sports.shouldAlert(game)) return@firstOrNull false
            val old = previous[game.id] ?: return@firstOrNull false
            (game.live && !old.live && !old.finished) ||
                ((game.live || game.finished) && game.score != old.score) || (game.finished && old.live)
        }
        previous.clear()
        current.forEach { previous[it.id] = it }
        if (update != null) banner = update
    }
    LaunchedEffect(banner) {
        if (banner != null) { delay(20_000); banner = null }
    }
    banner?.takeIf { enabled && sports.shouldAlert(it) }?.let { game ->
        Column(modifier.widthIn(max = 330.dp).background(SurfaceColor.copy(alpha = .92f), RoundedCornerShape(16.dp))
            .padding(horizontal = 16.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            horizontalAlignment = Alignment.End) {
            Text("${game.league} · ${game.status}", color = Orange, fontSize = 12.sp, maxLines = 1)
            Text("${game.home}  ${game.score}  ${game.away}", color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
