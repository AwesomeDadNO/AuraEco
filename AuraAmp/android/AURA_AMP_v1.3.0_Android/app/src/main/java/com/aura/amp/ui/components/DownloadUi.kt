package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.aura.amp.data.DownloadManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*

val DownloadedGreen = AuraStatusGreen

/**
 * Small per-song status: green check-arrow when downloaded, a progress ring while downloading, a faint ring
 * while queued, a red mark if it failed — nothing otherwise.
 */
@Composable
fun DownloadIndicator(trackId: String, modifier: Modifier = Modifier, size: Dp = 16.dp) {
    if (trackId.isBlank()) return
    val downloaded by DownloadManager.downloaded.collectAsState()
    val queue by DownloadManager.queue.collectAsState()
    val progress by DownloadManager.progress.collectAsState()
    val failed by DownloadManager.failed.collectAsState()
    when {
        trackId in downloaded -> Icon(
            Icons.Default.DownloadDone, contentDescription = tr("Downloaded"), tint = DownloadedGreen,
            modifier = modifier.size(size)
        )
        progress.containsKey(trackId) -> CircularProgressIndicator(
            progress = { progress[trackId] ?: 0f }, modifier = modifier.size(size - 2.dp),
            color = DownloadedGreen, trackColor = AuraBorderGlass, strokeWidth = 2.dp
        )
        trackId in queue -> CircularProgressIndicator(
            progress = { 0f }, modifier = modifier.size(size - 2.dp),
            color = DownloadedGreen, trackColor = AuraTextSecondary.copy(alpha = 0.5f), strokeWidth = 2.dp
        )
        trackId in failed -> Icon(
            Icons.Default.ErrorOutline, contentDescription = tr("Download failed"), tint = Color(0xFFE74C3C),
            modifier = modifier.size(size)
        )
    }
}

/** Returns a function that asks for the notification permission (Android 13+) so download progress is visible. */
@Composable
fun rememberNotificationPermissionRequest(): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return remember(launcher) {
        {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                try { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) } catch (_: Exception) {}
            }
        }
    }
}

/**
 * "Download" on/off switch for an album, playlist or Liked Songs. When on, every song is downloaded in the
 * background (and kept in step with the collection); off deletes songs nothing else needs.
 */
@Composable
fun OfflineSwitchCard(collectionKey: String, name: String, tracks: List<Track>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val requestNotifications = rememberNotificationPermissionRequest()
    val collections by DownloadManager.collections.collectAsState()
    val downloaded by DownloadManager.downloaded.collectAsState()
    val queue by DownloadManager.queue.collectAsState()
    val failed by DownloadManager.failed.collectAsState()
    LaunchedEffect(Unit) { DownloadManager.init(context) }

    val enabled = collections.containsKey(collectionKey)
    val ids = collections[collectionKey]?.trackIds ?: tracks.filter { !it.isAlbum }.map { it.id }
    val total = ids.size
    val done = ids.count { it in downloaded }
    val failedHere = ids.filter { it in failed }
    val pending = ids.count { it in queue }

    val (title, subtitle) = when {
        !enabled -> "Download" to "Save ${if (total == 1) tr("1 song") else "$total songs"} for offline listening"
        pending > 0 -> "Downloading…" to "$done of $total downloaded — keeps going in the background"
        failedHere.isNotEmpty() -> tr("Partly downloaded") to "$done of $total downloaded · ${failedHere.size} failed — tap to retry"
        else -> "Downloaded" to "${if (total == 1) tr("1 song") else "$total songs"} available offline"
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(18.dp))
            .clickable(enabled = enabled && failedHere.isNotEmpty() && pending == 0) {
                DownloadManager.retryFailed(context, failedHere)
            },
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = if (enabled && pending == 0 && failedHere.isEmpty()) Icons.Default.DownloadDone else Icons.Default.Download,
                    contentDescription = null,
                    tint = if (enabled) DownloadedGreen else AuraOrangeAccent
                )
                Column(Modifier.weight(1f)) {
                    Text(title, style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(subtitle, style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary), maxLines = 2)
                }
                Switch(
                    checked = enabled,
                    enabled = enabled || total > 0,
                    onCheckedChange = { on ->
                        if (on) requestNotifications()
                        DownloadManager.setCollectionOffline(context, collectionKey, name, tracks, on)
                    },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = Color.White, checkedTrackColor = DownloadedGreen,
                        uncheckedThumbColor = AuraTextSecondary, uncheckedTrackColor = AuraBorderGlass
                    )
                )
            }
            if (enabled && pending > 0 && total > 0) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { done.toFloat() / total },
                    modifier = Modifier.fillMaxWidth().height(4.dp),
                    color = DownloadedGreen, trackColor = AuraBorderGlass
                )
            }
        }
    }
}

/** Stable key for an album, independent of how the album page was opened. */
fun albumCollectionKey(artist: String, album: String): String = DownloadManager.albumKey(artist, album)

fun playlistCollectionKey(playlistId: String): String = DownloadManager.playlistKey(playlistId)

const val LIKED_COLLECTION_KEY = DownloadManager.LIKED_KEY
