package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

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
import com.aura.amp.data.AuraNotificationManager
import com.aura.amp.ui.theme.*

data class AuraNotification(
    val id: String,
    val title: String,
    val message: String,
    val time: String,
    val iconEmoji: String = "🔔"
)

@Composable
fun NotificationsSheet(
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val notifications by AuraNotificationManager.notifications.collectAsState()

    LaunchedEffect(Unit) {
        AuraNotificationManager.init(context)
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
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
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
                            style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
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

                if (notifications.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(140.dp),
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
                        modifier = Modifier.heightIn(max = 360.dp)
                    ) {
                        items(notifications, key = { it.id }) { item ->
                            NotificationRowItem(item = item)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NotificationRowItem(item: AuraNotification) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(AuraSurfaceVariant)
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
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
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
