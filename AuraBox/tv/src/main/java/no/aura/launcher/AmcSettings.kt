package no.aura.launcher

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun AmcConnectionSettings(amc: AmcConnection) {
    val scope = rememberCoroutineScope()
    Text(amc.serverName ?: "Koble til AuraCore under Innstillinger → Tilkoblinger.", color = Color.LightGray)
    if (amc.connected) Pill("Oppdater bibliotek") { scope.launch { amc.refresh(); amc.refreshMusicState() } }
    amc.message?.let { Text(it, color = Color.LightGray) }
}
