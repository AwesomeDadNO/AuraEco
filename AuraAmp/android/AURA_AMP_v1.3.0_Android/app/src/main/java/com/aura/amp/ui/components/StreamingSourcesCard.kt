package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import android.content.Intent
import com.aura.amp.ui.theme.*
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.AppleMusicAuthActivity
import com.aura.amp.repository.SpotifyAuthManager
import com.aura.amp.repository.sources.AppleMusicSource
import com.aura.amp.repository.sources.MusicSource
import com.aura.amp.repository.sources.MusicSources
import com.aura.amp.repository.sources.SourceImporter
import com.aura.amp.repository.sources.SourcePlaylist
import com.aura.amp.repository.sources.SourceResult
import com.aura.amp.repository.sources.SpotifySource
import com.aura.amp.repository.sources.YouTubeMusicSource
import com.aura.amp.ui.theme.AuraCard
import com.aura.amp.ui.theme.AuraOrangeAccent
import com.aura.amp.ui.theme.AuraTextSecondary
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.launch

/**
 * Settings card for Spotify, Apple Music and YouTube Music. Each service supplies playlists / liked songs; the songs
 * are matched to Deezer and saved as local AuraAmp playlists, so they play like every other track.
 */
@Composable
fun StreamingSourcesCard() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Bumped whenever a connection changes so isConnected() is re-read.
    var refresh by remember { mutableIntStateOf(0) }
    val spotifyConnected by SpotifyAuthManager.connected.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var result by remember { mutableStateOf("") }

    val appleLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { refresh++ }
    val youtubeLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        val ok = try {
            Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(res.data).accessToken != null
        } catch (_: Exception) { false }
        YouTubeMusicSource.markConnected(context, ok)
        if (!ok) result = "YouTube sign-in was cancelled or failed"
        refresh++
    }

    fun connect(source: MusicSource) {
        when (source) {
            SpotifySource -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(SpotifyAuthManager.getAuthUrl(context))))
            AppleMusicSource -> appleLauncher.launch(Intent(context, AppleMusicAuthActivity::class.java))
            YouTubeMusicSource -> Identity.getAuthorizationClient(context)
                .authorize(YouTubeMusicSource.authorizationRequest())
                .addOnSuccessListener { auth ->
                    val pending = auth.pendingIntent
                    if (auth.hasResolution() && pending != null) {
                        youtubeLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                    } else {
                        YouTubeMusicSource.markConnected(context, auth.accessToken != null); refresh++
                    }
                }
                .addOnFailureListener { e -> result = "YouTube sign-in failed: ${e.message ?: tr("unknown error")}" }
        }
    }

    fun runImport(label: String, block: suspend ((Int, Int) -> Unit) -> SourceImporter.Outcome) {
        if (busy) return
        busy = true; result = ""; progress = "Reading $label…"
        scope.launch {
            val outcome = block { done, total -> progress = "Matching $label to Deezer: $done / $total" }
            result = describe(outcome)
            progress = ""; busy = false
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard),
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr("6. Streaming services"), style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text(
                "Bring your playlists and liked songs from Spotify, Apple Music and YouTube Music. " +
                    tr("Each song is matched to Deezer and plays like any other track (full length with ARL)."),
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary),
            )

            LinkImportRow(enabled = !busy) { link ->
                runImport("playlist") { onProgress -> SourceImporter.importLink(context, link, onProgress) }
            }

            if (progress.isNotBlank()) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = AuraOrangeAccent)
                Text(progress, style = TextStyle(fontSize = 12.sp, color = AuraTextPrimary))
            }
            if (result.isNotBlank()) Text(result, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))

            MusicSources.all.forEach { source ->
                key(source.key, refresh, spotifyConnected) {
                    SourceSection(
                        source = source,
                        connected = source.isConnected(context),
                        busy = busy,
                        onConnect = { connect(source) },
                        onDisconnect = { source.disconnect(context); refresh++ },
                        onImport = { id, name ->
                            runImport(name) { onProgress -> SourceImporter.importPlaylist(context, source, id, name, onProgress) }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun LinkImportRow(enabled: Boolean, onImport: (String) -> Unit) {
    var link by remember { mutableStateOf("") }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = link, onValueChange = { link = it }, modifier = Modifier.weight(1f), singleLine = true,
            label = { Text(tr("Playlist link")) }, placeholder = { Text(tr("open.spotify.com/… · music.apple.com/… · youtube.com/…")) },
        )
        Button(
            onClick = { onImport(link.trim()); link = "" },
            enabled = enabled && link.isNotBlank(),
            colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
            shape = RoundedCornerShape(10.dp),
        ) { Text(tr("Import"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent) }
    }
}

@Composable
private fun SourceSection(
    source: MusicSource,
    connected: Boolean,
    busy: Boolean,
    onConnect: () -> Unit,
    onDisconnect: () -> Unit,
    onImport: (id: String, name: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playlists by remember { mutableStateOf<List<SourcePlaylist>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(connected) {
        playlists = emptyList(); error = ""
        if (!connected) return@LaunchedEffect
        loading = true
        when (val r = source.playlists(context)) {
            is SourceResult.Ok -> playlists = r.value
            is SourceResult.Err -> error = r.reason
        }
        loading = false
    }

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(AuraSurfaceVariant).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(source.displayName, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(
                    when {
                        !source.isConfigured() -> tr("Not set up in this build")
                        connected -> "Connected"
                        else -> tr("Not connected")
                    },
                    style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                )
            }
            if (source.isConfigured()) {
                if (connected) {
                    TextButton(onClick = onDisconnect, enabled = !busy) { Text(tr("Disconnect"), color = AuraTextSecondary, fontSize = 12.sp) }
                } else {
                    Button(
                        onClick = onConnect,
                        colors = ButtonDefaults.buttonColors(containerColor = brandColor(source)),
                        shape = RoundedCornerShape(10.dp),
                    ) { Text(tr("Connect"), fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary) }
                }
            }
        }

        if (connected) {
            ImportRow(source.likedLabel, "", enabled = !busy) { onImport(SourceImporter.LIKED_ID, source.likedLabel) }
            when {
                loading -> Text(tr("Loading playlists…"), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                error.isNotBlank() -> Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(error, modifier = Modifier.weight(1f), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                    TextButton(onClick = {
                        scope.launch {
                            loading = true; error = ""
                            when (val r = source.playlists(context)) {
                                is SourceResult.Ok -> playlists = r.value
                                is SourceResult.Err -> error = r.reason
                            }
                            loading = false
                        }
                    }) { Text(tr("Retry"), color = AuraOrangeAccent, fontSize = 12.sp) }
                }
                playlists.isEmpty() -> Text(tr("No playlists found"), style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            }
            playlists.forEach { pl ->
                ImportRow(
                    title = pl.name,
                    subtitle = pl.note.ifBlank { if (pl.trackCount > 0) "${pl.trackCount} songs" else "" },
                    enabled = !busy && pl.importable,
                ) { onImport(pl.id, pl.name) }
            }
        }
    }
}

@Composable
private fun ImportRow(title: String, subtitle: String, enabled: Boolean, onImport: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary), maxLines = 1)
            if (subtitle.isNotBlank()) Text(subtitle, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 2)
        }
        Button(
            onClick = onImport, enabled = enabled,
            colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
            shape = RoundedCornerShape(10.dp),
        ) { Text(tr("Import"), fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent) }
    }
}

private fun brandColor(source: MusicSource) = when (source) {
    SpotifySource -> Color(0xFF1DB954)
    AppleMusicSource -> Color(0xFFFA2D48)
    else -> Color(0xFFFF0033)
}

private fun describe(outcome: SourceImporter.Outcome): String = when (outcome) {
    is SourceImporter.Outcome.Failed -> tr("Import failed: %s", outcome.reason)
    is SourceImporter.Outcome.Done -> buildString {
        append("Saved \"${outcome.playlistName}\": ${outcome.imported} of ${outcome.total} songs matched on Deezer.")
        if (outcome.unmatched.isNotEmpty()) {
            append(" Not found: ")
            append(outcome.unmatched.take(5).joinToString("; ") { "${it.artist} – ${it.title}" })
            if (outcome.unmatched.size > 5) append(" and ${outcome.unmatched.size - 5} more")
            append('.')
        }
    }
}
