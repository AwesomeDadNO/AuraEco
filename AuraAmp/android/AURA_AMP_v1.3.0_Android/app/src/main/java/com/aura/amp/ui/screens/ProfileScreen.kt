package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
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
import com.aura.amp.data.FollowManager
import com.aura.amp.data.ListeningStatsManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.player.AuraEqualizerManager
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.ui.components.EqualizerSheet
import com.aura.amp.ui.components.ProfileSetupDialog
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ProfileScreen(
    onClose: () -> Unit,
    onOpenAbout: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var userName by remember { mutableStateOf(UserPreferences.getUserName(context).ifBlank { "Aura User" }) }
    var userAvatar by remember { mutableStateOf(UserPreferences.getUserAvatar(context)) }
    var showEditDialog by remember { mutableStateOf(false) }

    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()
    val followedArtists by FollowManager.followedArtists.collectAsState()
    val listeningStats by ListeningStatsManager.snapshot.collectAsState()

    val isAuraCoreConnected = remember { UserPreferences.isAuraCoreConnected(context) }
    val auraCoreServerName = remember { UserPreferences.getAuraCoreServerName(context).ifBlank { "AuraCore" } }
    val syncStatus by AuraSyncManager.syncStatus.collectAsState()
    val auraProfiles by AuraSyncManager.profiles.collectAsState()
    val activeAuraProfile by AuraSyncManager.activeProfile.collectAsState()
    val amcLibraryTracks by AmcManager.libraryTracks.collectAsState()
    val eqState by AuraEqualizerManager.state.collectAsState()
    var showEqualizer by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var syncNotice by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        AuraEqualizerManager.init(context)
        ListeningStatsManager.refresh(context)
        if (UserPreferences.isAuraCoreConnected(context)) {
            AuraSyncManager.pullAndMerge(context)
        }
    }

    if (showEqualizer) {
        EqualizerSheet(onDismiss = { showEqualizer = false })
    }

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

        Spacer(modifier = Modifier.height(6.dp))

        // Large Profile Avatar & Username Card (local phone user is never overwritten by AuraCore)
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

                if (isAuraCoreConnected) {
                    val linkedName = activeAuraProfile?.name
                        ?: syncStatus.activeProfileName.ifBlank { UserPreferences.getAuraCoreProfileName(context) }
                            .ifBlank { syncStatus.activeProfileId }
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = Color(0x222ECC71)
                    ) {
                        Text(
                            text = "🔄 AuraCore • $linkedName",
                            color = AuraStatusGreen,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                        )
                    }
                }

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

        // Equalizer Quick Access Card
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(22.dp))
                .clickable { showEqualizer = true },
            shape = RoundedCornerShape(22.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(18.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(AuraOrangeAccent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Equalizer",
                            tint = AuraOrangeAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Equalizer & Lydprofil",
                            style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = if (eqState.enabled) {
                                "Aktiv: ${eqState.activePresetName} • ${eqState.customPresets.size} egne presets"
                            } else {
                                "Av • Trykk for å tilpasse lyd og presets"
                            },
                            style = TextStyle(fontSize = 11.sp, color = if (eqState.enabled) AuraOrangeAccent else AuraTextSecondary)
                        )
                    }
                }

                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = if (eqState.enabled) AuraOrangeAccent.copy(alpha = 0.2f) else AuraSurfaceVariant
                ) {
                    Text(
                        text = if (eqState.enabled) "PÅ" else "Åpne",
                        color = if (eqState.enabled) AuraOrangeAccent else AuraTextPrimary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                    )
                }
            }
        }

        // AuraCore & AuraSync Unified Profile Card
        if (isAuraCoreConnected) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(22.dp)),
                shape = RoundedCornerShape(22.dp),
                colors = CardDefaults.cardColors(containerColor = AuraCard)
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "AuraCore & AuraSync",
                                style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            )
                            Text(
                                text = auraCoreServerName,
                                style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                            )
                        }
                        Surface(shape = RoundedCornerShape(99.dp), color = Color(0x222ECC71)) {
                            Text(
                                text = if (syncStatus.active) tr("Active") else tr("Ready"),
                                color = AuraStatusGreen,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }

                    val activeName = activeAuraProfile?.name
                        ?: syncStatus.activeProfileName.ifBlank { UserPreferences.getAuraCoreProfileName(context) }
                            .ifBlank { syncStatus.activeProfileId }

                    Text(
                        text = "Synkroniserer mot profil: $activeName (${syncStatus.activeProfileId})",
                        style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = AuraTextPrimary)
                    )
                    Text(
                        text = "${likedTracks.size} likte • ${userPlaylists.size} spillelister • ${followedArtists.size} fulgte • ${amcLibraryTracks.size} spor på AuraCore",
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                    )

                    if (syncStatus.profileMatchNote.isNotBlank()) {
                        Text(
                            text = syncStatus.profileMatchNote,
                            style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent, lineHeight = 15.sp)
                        )
                    }

                    if (auraProfiles.size > 1) {
                        Text(
                            text = "AuraCore-profiler (beholder din lokale bruker på telefonen):",
                            style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                        )
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(auraProfiles) { profile ->
                                val isSelected = profile.profileId == syncStatus.activeProfileId
                                Surface(
                                    shape = RoundedCornerShape(14.dp),
                                    color = when {
                                        isSelected -> AuraOrangeAccent
                                        profile.granted -> AuraSurfaceVariant
                                        else -> Color(0x22FFFFFF)
                                    },
                                    modifier = Modifier.clickable(enabled = profile.granted && !isSyncing) {
                                        scope.launch {
                                            isSyncing = true
                                            syncNotice = "Bytter AuraCore-profil til ${profile.name} …"
                                            val res = AuraSyncManager.selectAuraCoreProfile(context, profile.profileId)
                                            isSyncing = false
                                            syncNotice = if (res.isSuccess) {
                                                "Synkronisert med ${profile.name}"
                                            } else {
                                                res.exceptionOrNull()?.message ?: "Kunne ikke bytte profil"
                                            }
                                        }
                                    }
                                ) {
                                    Text(
                                        text = buildString {
                                            if (profile.avatar.isNotBlank()) append("${profile.avatar} ")
                                            append(profile.name)
                                            if (!profile.granted) append(" 🔒")
                                        },
                                        color = if (isSelected) AuraOnAccent else if (profile.granted) AuraTextPrimary else AuraTextSecondary,
                                        fontSize = 12.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                    }

                    if (syncStatus.lastSyncedAt > 0L) {
                        val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(syncStatus.lastSyncedAt))
                        Text(
                            text = tr("Last synced: %s", timeStr),
                            style = TextStyle(fontSize = 10.sp, color = AuraOrangeAccent)
                        )
                    }

                    if (syncNotice.isNotBlank()) {
                        Text(
                            text = syncNotice,
                            style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent)
                        )
                    }

                    Button(
                        onClick = {
                            scope.launch {
                                isSyncing = true
                                syncNotice = tr("Syncing with AuraSync …")
                                val res = AuraSyncManager.pullAndMerge(context, force = true)
                                isSyncing = false
                                syncNotice = if (res.isSuccess) tr("AuraSync done!") else tr("Sync failed: %s", res.exceptionOrNull()?.message)
                            }
                        },
                        enabled = !isSyncing,
                        colors = ButtonDefaults.buttonColors(containerColor = AuraSurfaceVariant),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = if (isSyncing) "Synkroniserer..." else tr("Sync now ↻"),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = AuraTextPrimary
                        )
                    }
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
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp))
                .clickable { onOpenAbout() },
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(tr("App Information"), style = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    Text("AURA AMP v${com.aura.amp.BuildConfig.VERSION_NAME} • Jetpack Compose Native", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                    Text("About & Lossless FLAC-info →", style = TextStyle(fontSize = 11.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold))
                }
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(AuraOrangeAccent.copy(alpha = 0.14f))
                        .border(1.dp, AuraOrangeAccent.copy(alpha = 0.7f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "?",
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent)
                    )
                }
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
