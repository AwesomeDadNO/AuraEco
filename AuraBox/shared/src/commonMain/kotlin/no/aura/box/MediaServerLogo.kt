package no.aura.box

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.painter.Painter
import no.aura.box.resources.Res
import no.aura.box.resources.server_emby
import no.aura.box.resources.server_jellyfin
import no.aura.box.resources.server_plex
import org.jetbrains.compose.resources.painterResource

@Composable
fun mediaServerLogo(name: String?): Painter? = when (name) {
    "Plex" -> painterResource(Res.drawable.server_plex)
    "Emby" -> painterResource(Res.drawable.server_emby)
    "Jellyfin" -> painterResource(Res.drawable.server_jellyfin)
    else -> null
}
