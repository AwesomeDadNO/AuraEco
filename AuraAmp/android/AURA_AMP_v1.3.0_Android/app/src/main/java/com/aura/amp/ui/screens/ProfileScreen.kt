package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.LibraryMusic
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
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.ListeningStatsManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.ui.components.ProfileSetupDialog
import com.aura.amp.ui.theme.*
import java.text.NumberFormat

@Composable
fun ProfileScreen(
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var userName by remember { mutableStateOf(UserPreferences.getUserName(context).ifBlank { "Salman Ahmad" }) }
    var userAvatar by remember { mutableStateOf(UserPreferences.getUserAvatar(context)) }
    var showEditDialog by remember { mutableStateOf(false) }

    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    val listeningStats by ListeningStatsManager.snapshot.collectAsState()
    LaunchedEffect(Unit) { ListeningStatsManager.refresh(context) }

    if (showEditDialog) {
        ProfileSetupDialog(
            onDismiss = { showEditDialog = false },
            onProfileSaved = { newName, newAvatar ->
                userName = newName
                userAvatar = newAvatar
            }
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(rememberScrollState())
            .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 190.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(AuraCard)
                    .border(1.dp, AuraBorderGlass, CircleShape)
                    .clickable { onClose() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = tr("Back"),
                    tint = AuraTextPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
            Spacer(modifier = Modifier.width(16.dp))
            Text(tr("User Profile"), style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Large Profile Avatar & Username Card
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
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(90.dp)
                        .clip(CircleShape)
                        .background(AuraOrangeAccent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(userAvatar, fontSize = 48.sp)
                }

                Text(
                    text = userName,
                    style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )

                Button(
                    onClick = { showEditDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraSurfaceVariant),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Icon(Icons.Default.Edit, contentDescription = tr("Edit"), tint = AuraTextPrimary, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(tr("Edit Profile"), color = AuraTextPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }

        Text(
            tr("Your stats"),
            modifier = Modifier.fillMaxWidth(),
            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            ListeningStatCard(
                modifier = Modifier.weight(1f),
                title = tr("Total played"),
                minutes = listeningStats.totalMinutes,
            )
            ListeningStatCard(
                modifier = Modifier.weight(1f),
                title = tr("This week"),
                minutes = listeningStats.thisWeekMinutes,
            )
        }

        // Account Stats Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Card(
                modifier = Modifier
                    .weight(1f)
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = AuraCard)
            ) {
                Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = AuraOrangeAccent)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("${likedTracks.size}", style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(tr("Liked Songs"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                }
            }

            Card(
                modifier = Modifier
                    .weight(1f)
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = AuraCard)
            ) {
                Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.LibraryMusic, contentDescription = null, tint = AuraOrangeAccent)
                    Spacer(modifier = Modifier.height(4.dp))
                    Text("${userPlaylists.size}", style = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text(tr("Playlists"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                }
            }
        }

        // System App Info Card
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(tr("App Information"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text("AURA AMP v2.0 • 100% Jetpack Compose Native", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                Text("Branch: feat/aura-amp-v2", style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold))
            }
        }
    }
}

@Composable
private fun ListeningStatCard(modifier: Modifier, title: String, minutes: Long) {
    Card(
        modifier = modifier.border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard),
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            Text(
                NumberFormat.getIntegerInstance().format(minutes),
                style = TextStyle(fontSize = 27.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
            )
            Text(tr("minutes"), style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
        }
    }
}
