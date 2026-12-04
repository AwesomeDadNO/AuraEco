package com.aura.amp.ui.components

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.Refresh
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
import androidx.compose.ui.window.Dialog
import com.aura.amp.data.ArtistNavigator
import com.aura.amp.data.AuraNotificationManager
import com.aura.amp.data.DetailNavigator
import com.aura.amp.data.FollowManager
import com.aura.amp.i18n.tr
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch

data class AuraNotification(
    val id: String,
    val title: String,
    val message: String,
    val time: String,
    val iconEmoji: String = "🔔",
    val artistName: String = "",
    val albumId: String = "",
    val coverUrl: String = "",
)

@Composable
fun NotificationsSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val notifications by AuraNotificationManager.notifications.collectAsState()
    val followedArtists by FollowManager.followedArtists.collectAsState()
    var permissionGranted by remember { mutableStateOf(AuraNotificationManager.hasNotificationPermission(context)) }
    var checkingReleases by remember { mutableStateOf(false) }
    var checkNotice by remember { mutableStateOf("") }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        permissionGranted = granted && AuraNotificationManager.hasNotificationPermission(context)
        if (!permissionGranted) {
            // If system blocked the prompt, take the user directly to Android notification settings for AuraAmp
            try {
                val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                }
                context.startActivity(intent)
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(Unit) {
        AuraNotificationManager.init(context)
        AuraNotificationManager.markAllRead()
        permissionGranted = AuraNotificationManager.hasNotificationPermission(context)
    }

    Dialog(onDismissRequest = { onDismiss() }) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(28.dp)),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Default.Notifications, contentDescription = tr("Notifications"), tint = AuraOrangeAccent)
                        Text(
                            text = tr("Notifications & updates"),
                            style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                    }

                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (notifications.isNotEmpty()) {
                            TextButton(onClick = { AuraNotificationManager.clearAll(context) }) {
                                Text(tr("Clear"), fontSize = 12.sp, color = AuraTextSecondary)
                            }
                        }
                        IconButton(onClick = { onDismiss() }) {
                            Icon(Icons.Default.Close, contentDescription = tr("Close"), tint = AuraTextSecondary)
                        }
                    }
                }

                // Phone Notification Permission Banner
                if (!permissionGranted) {
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AuraOrangeAccent.copy(alpha = 0.6f), RoundedCornerShape(16.dp)),
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = AuraOrangeAccent.copy(alpha = 0.14f))
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.NotificationsOff, contentDescription = null, tint = AuraOrangeAccent, modifier = Modifier.size(18.dp))
                                Text(
                                    text = "Telefonvarsler er skrudd av",
                                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                                )
                            }
                            Text(
                                text = "Gi tillatelse til varsler for å få beskjed på telefonen når artister du følger slipper ny musikk.",
                                style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                            )
                            Button(
                                onClick = {
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        try {
                                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                            }
                                            context.startActivity(intent)
                                        } catch (_: Exception) {}
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.NotificationsActive, contentDescription = null, tint = AuraOnAccent, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Aktiver telefonvarsler", color = AuraOnAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }

                // Followed Artists Release Check Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(AuraSurfaceVariant)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Overvåker ${followedArtists.size} fulgte artister",
                            style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary)
                        )
                        if (checkNotice.isNotBlank()) {
                            Text(checkNotice, style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent))
                        }
                    }
                    TextButton(
                        enabled = !checkingReleases && followedArtists.isNotEmpty(),
                        onClick = {
                            scope.launch {
                                checkingReleases = true
                                checkNotice = "Sjekker utgivelser…"
                                val found = AuraNotificationManager.checkFollowedArtistsNewReleases(context, force = true)
                                checkingReleases = false
                                checkNotice = if (found > 0) "$found nye utgivelser funnet!" else "Ingen nye utgivelser akkurat nå"
                            }
                        }
                    ) {
                        if (checkingReleases) {
                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp, color = AuraOrangeAccent)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = AuraOrangeAccent, modifier = Modifier.size(15.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Sjekk nå", color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (notifications.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(120.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            tr("No new notifications right now."),
                            style = TextStyle(fontSize = 13.sp, color = AuraTextSecondary)
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.heightIn(max = 340.dp)
                    ) {
                        items(notifications, key = { it.id }) { item ->
                            NotificationRowItem(
                                item = item,
                                onClick = {
                                    if (item.albumId.isNotBlank()) {
                                        onDismiss()
                                        DetailNavigator.openAlbum(
                                            Track(
                                                id = item.albumId,
                                                title = item.title,
                                                artist = item.artistName,
                                                coverUrl = item.coverUrl,
                                                origin = "deezer",
                                                isAlbum = true,
                                            )
                                        )
                                    } else if (item.artistName.isNotBlank()) {
                                        onDismiss()
                                        ArtistNavigator.open(item.artistName, item.coverUrl)
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NotificationRowItem(
    item: AuraNotification,
    onClick: () -> Unit = {},
) {
    val actionable = item.albumId.isNotBlank() || item.artistName.isNotBlank()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AuraSurfaceVariant)
            .clickable(enabled = actionable) { onClick() }
            .padding(12.dp)
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF2C2F3D)),
                contentAlignment = Alignment.Center
            ) {
                Text(item.iconEmoji, fontSize = 18.sp)
            }

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = item.title,
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = item.time,
                        style = TextStyle(fontSize = 10.sp, color = AuraTextSecondary)
                    )
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.message,
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )
            }
        }
    }
}
