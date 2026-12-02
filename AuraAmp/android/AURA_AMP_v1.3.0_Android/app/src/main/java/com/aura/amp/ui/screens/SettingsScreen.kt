package com.aura.amp.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.AuraConnectManager
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.repository.AmcManager
import com.aura.amp.repository.AmcServerInfo
import com.aura.amp.repository.AmcLibrarySummary
import com.aura.amp.repository.AuraSyncManager
import com.aura.amp.repository.PlexManager
import com.aura.amp.repository.PlexUser
import com.aura.amp.repository.EmbyManager
import com.aura.amp.repository.EmbyUser
import com.aura.amp.repository.JellyfinManager
import com.aura.amp.repository.JellyfinUser
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SettingsScreen() {
    val context = LocalContext.current
    val clipboardManager = LocalClipboardManager.current
    val scrollState = rememberScrollState()
    val scope = rememberCoroutineScope()
    var importingLocalFiles by remember { mutableStateOf(false) }
    var localImportStatus by remember { mutableStateOf("") }
    val localAudioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch {
            importingLocalFiles = true
            val summary = LocalAudioManager.importFiles(context, uris)
            importingLocalFiles = false
            localImportStatus = when {
                summary.imported > 0 && summary.skipped > 0 -> "${summary.imported} imported, ${summary.skipped} skipped"
                summary.imported > 0 -> "${summary.imported} local ${if (summary.imported == 1) "file" else "files"} imported"
                else -> "No supported audio files were imported"
            }
        }
    }

    // Plex State
    var plexPinId by remember { mutableLongStateOf(0L) }
    var plexPinCode by remember { mutableStateOf<String?>(null) }
    var plexUsers by remember { mutableStateOf<List<PlexUser>>(emptyList()) }
    var selectedPlexUser by remember { mutableStateOf(UserPreferences.getPlexUserName(context)) }
    var isGeneratingPin by remember { mutableStateOf(false) }
    var isVerifyingPin by remember { mutableStateOf(false) }

    // AuraCore & Embedded Modules State
    var auraCoreConnected by remember { mutableStateOf(UserPreferences.isAuraCoreConnected(context)) }
    var auraCoreServerUrl by remember { mutableStateOf(UserPreferences.getAuraCoreServerUrl(context)) }
    var auraCoreServerName by remember { mutableStateOf(UserPreferences.getAuraCoreServerName(context)) }
    var auraCoreVersion by remember { mutableStateOf(UserPreferences.getAuraCoreVersion(context)) }
    var auraCoreUrlInput by remember { mutableStateOf(UserPreferences.getAuraCoreServerUrl(context).ifBlank { "http://192.168.10.239:8989" }) }
    var auraCoreCodeInput by remember { mutableStateOf("") }
    var isDiscoveringAuraCore by remember { mutableStateOf(false) }
    var isPairingAuraCore by remember { mutableStateOf(false) }
    var isSyncingAuraCore by remember { mutableStateOf(false) }
    var auraCoreDiscoveredServers by remember { mutableStateOf<List<AmcServerInfo>>(emptyList()) }
    var auraCoreStatusMsg by remember { mutableStateOf("") }
    var amcSummary by remember { mutableStateOf<AmcLibrarySummary?>(null) }
    val syncStatus by AuraSyncManager.syncStatus.collectAsState()
    val likedTracks by PlaylistManager.likedTracks.collectAsState()
    val userPlaylists by PlaylistManager.userPlaylists.collectAsState()

    LaunchedEffect(auraCoreConnected) {
        if (auraCoreConnected) {
            val res = AmcManager.fetchLibrarySummary(context)
            if (res.isSuccess) {
                amcSummary = res.getOrNull()
            }
            AuraSyncManager.pullAndMerge(context)
        }
    }

    // Eclipse Deezer ARL State
    var deezerArlInput by remember { mutableStateOf(UserPreferences.getDeezerArlToken(context)) }
    var deezerArlSaved by remember { mutableStateOf(UserPreferences.getDeezerArlToken(context).isNotBlank()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(scrollState)
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row {
            Text("App ", style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text("Settings", style = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent))
        }

        AppearanceCard(context)

        // Section 1: AuraCore Hub & Engines
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        Text(
                            text = "AuraCore Hub",
                            style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = "Systemets kjerne for musikk, synkronisering og TV",
                            style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                        )
                    }
                    if (auraCoreConnected) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0x222ECC71)
                        ) {
                            Text(
                                text = "🟢 Aktiv (${auraCoreVersion})",
                                color = AuraStatusGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                            )
                        }
                    }
                }

                if (auraCoreConnected) {
                    // Server info badge
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(
                                    text = auraCoreServerName.ifBlank { "AuraCore Server" },
                                    style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                                )
                                Text(
                                    text = auraCoreServerUrl,
                                    style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                                )
                            }
                            Text(
                                text = "AuraCore 1.0.7-alpha",
                                style = TextStyle(fontSize = 10.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Bold)
                            )
                        }
                    }

                    // Active Modules in AuraCore
                    Text(
                        text = "Aktive AuraCore Moduler:",
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )

                    // Module 1: AuraMusic Engine (AMC)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("🎵", fontSize = 16.sp)
                                    Text(
                                        "AuraMusic Engine (AMC)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = AuraTextPrimary
                                    )
                                }
                                Surface(shape = RoundedCornerShape(99.dp), color = Color(0x222ECC71)) {
                                    Text("Aktiv", color = AuraStatusGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }

                            amcSummary?.let { summary ->
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceAround
                                ) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("${summary.tracks}", fontWeight = FontWeight.Bold, color = AuraOrangeAccent, fontSize = 15.sp)
                                        Text("Spor", fontSize = 10.sp, color = AuraTextSecondary)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("${summary.albums}", fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 15.sp)
                                        Text("Album", fontSize = 10.sp, color = AuraTextSecondary)
                                    }
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text("${summary.artists}", fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 15.sp)
                                        Text("Artister", fontSize = 10.sp, color = AuraTextSecondary)
                                    }
                                }
                            } ?: run {
                                Text("Lokal streaming og nedlasting aktivert", fontSize = 11.sp, color = AuraTextSecondary)
                            }
                        }
                    }

                    // Module 2: AuraSync
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("🔄", fontSize = 16.sp)
                                    Text(
                                        "AuraSync (Profil & Data)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = AuraTextPrimary
                                    )
                                }
                                Surface(shape = RoundedCornerShape(99.dp), color = Color(0x222ECC71)) {
                                    Text("Aktiv", color = AuraStatusGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                            Text(
                                text = "${likedTracks.size} likte låter • ${userPlaylists.size} spillelister synkronisert med AuraCore",
                                fontSize = 11.sp,
                                color = AuraTextSecondary
                            )
                            if (syncStatus.lastSyncedAt > 0L) {
                                val timeStr = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(syncStatus.lastSyncedAt))
                                Text(
                                    text = "Sist synkronisert: $timeStr",
                                    fontSize = 10.sp,
                                    color = AuraOrangeAccent
                                )
                            }
                            Button(
                                onClick = {
                                    scope.launch {
                                        isSyncingAuraCore = true
                                        auraCoreStatusMsg = "Synkroniserer med AuraSync..."
                                        val res = AuraSyncManager.pullAndMerge(context)
                                        isSyncingAuraCore = false
                                        auraCoreStatusMsg = if (res.isSuccess) "AuraSync fullført!" else "Synk feilet: ${res.exceptionOrNull()?.message}"
                                    }
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !isSyncingAuraCore
                            ) {
                                Text(if (isSyncingAuraCore) "Synkroniserer..." else "Synkroniser nå ↻", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            }
                        }
                    }

                    // Module 2b: photo backup to the profile on AuraCore
                    com.aura.amp.ui.components.PhotoBackupCard()

                    // Module 3: AuraRemote (ARC / AuraConnect)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text("📺", fontSize = 16.sp)
                                    Text(
                                        "AuraRemote (ARC)",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = AuraTextPrimary
                                    )
                                }
                                Surface(shape = RoundedCornerShape(99.dp), color = Color(0x223498DB)) {
                                    Text("Klar", color = Color(0xFF3498DB), fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                                }
                            }
                            Text(
                                text = "Styr musikkavspilling og kontroller AuraBox på TV via AuraCore.",
                                fontSize = 11.sp,
                                color = AuraTextSecondary
                            )
                            Button(
                                onClick = { AuraConnectManager.openRemote() },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Åpne TV-fjernkontroll 📱", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            }
                        }
                    }

                    // Module 4: AuraStreams Engine
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(AuraSurfaceVariant)
                            .padding(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text("⚡", fontSize = 16.sp)
                                Column {
                                    Text(
                                        "AuraStreams Engine",
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 13.sp,
                                        color = AuraTextPrimary
                                    )
                                    Text(
                                        "Sky- og Debrid-strømming integrert i kjernen",
                                        fontSize = 11.sp,
                                        color = AuraTextSecondary
                                    )
                                }
                            }
                            Surface(shape = RoundedCornerShape(99.dp), color = Color(0x222ECC71)) {
                                Text("Aktiv", color = AuraStatusGreen, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                    }

                    // Main Action Buttons
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = AmcManager.fetchLibrarySummary(context)
                                    if (res.isSuccess) {
                                        amcSummary = res.getOrNull()
                                    }
                                    AuraSyncManager.pullAndMerge(context)
                                    auraCoreStatusMsg = "AuraCore oppdatert!"
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = AuraPill),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Oppdater ↻", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    AmcManager.unpair(context)
                                    auraCoreConnected = false
                                    auraCoreServerUrl = ""
                                    auraCoreServerName = ""
                                    amcSummary = null
                                    auraCoreStatusMsg = "Koblet fra AuraCore."
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE74C3C)),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Koble fra ×", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Text(
                        text = "Koble til din egen AuraCore-server på lokalnettet (f.eks. port 8989). Dette gir deg automatisk tilgang til AuraMusic Engine, AuraSync (profil-synkronisering) og AuraRemote TV-kontroll.",
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary, lineHeight = 17.sp)
                    )

                    Button(
                        onClick = {
                            scope.launch {
                                isDiscoveringAuraCore = true
                                auraCoreStatusMsg = "Søker etter AuraCore på Wi-Fi (UDP 47132)..."
                                auraCoreDiscoveredServers = AmcManager.discoverServers(3000)
                                isDiscoveringAuraCore = false
                                if (auraCoreDiscoveredServers.isEmpty()) {
                                    auraCoreStatusMsg = "Ingen AuraCore-servere funnet automatisk. Tast inn IP manuelt (f.eks. http://192.168.10.x:8989)."
                                } else {
                                    auraCoreStatusMsg = "Fant ${auraCoreDiscoveredServers.size} AuraCore-server(e)."
                                    if (auraCoreDiscoveredServers.size == 1) {
                                        auraCoreUrlInput = auraCoreDiscoveredServers.first().baseUrl
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isDiscoveringAuraCore
                    ) {
                        Text(if (isDiscoveringAuraCore) "Søker på Wi-Fi..." else "✨ Søk etter AuraCore på Wi-Fi", fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }

                    if (auraCoreDiscoveredServers.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Funnet på nettverket:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            auraCoreDiscoveredServers.forEach { server ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(AuraSurfaceVariant)
                                        .clickable { auraCoreUrlInput = server.baseUrl }
                                        .padding(10.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column {
                                        Text(server.serverName, fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 13.sp)
                                        Text(server.baseUrl, fontSize = 11.sp, color = AuraTextSecondary)
                                    }
                                    Text("Bruk →", color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = auraCoreUrlInput,
                        onValueChange = { auraCoreUrlInput = it },
                        label = { Text("Serveradresse (http://192.168.x.x:8989)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    OutlinedTextField(
                        value = auraCoreCodeInput,
                        onValueChange = { auraCoreCodeInput = it.take(6) },
                        label = { Text("6-sifret paringskode fra AuraCore") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    Button(
                        onClick = {
                            if (auraCoreUrlInput.isBlank() || auraCoreCodeInput.isBlank()) {
                                auraCoreStatusMsg = "Vennligst oppgi både serveradresse og 6-sifret kode."
                                return@Button
                            }
                            scope.launch {
                                isPairingAuraCore = true
                                auraCoreStatusMsg = "Kobler til AuraCore..."
                                val res = AmcManager.claimCode(auraCoreUrlInput, auraCoreCodeInput)
                                isPairingAuraCore = false
                                if (res.isSuccess) {
                                    val pair = res.getOrThrow()
                                    UserPreferences.saveAuraCoreConnection(context, pair.baseUrl, pair.token, pair.serverId, pair.serverName,
                                        plainUrl = pair.plainUrl, pin = pair.pin)
                                    auraCoreConnected = true
                                    auraCoreServerUrl = pair.baseUrl
                                    auraCoreServerName = pair.serverName
                                    auraCoreStatusMsg = "Tilkoblet AuraCore!"

                                    // Run initial library & sync pull
                                    val sumRes = AmcManager.fetchLibrarySummary(context)
                                    if (sumRes.isSuccess) amcSummary = sumRes.getOrNull()
                                    AuraSyncManager.pullAndMerge(context)
                                } else {
                                    auraCoreStatusMsg = res.exceptionOrNull()?.message ?: "Paring feilet."
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isPairingAuraCore
                    ) {
                        Text(if (isPairingAuraCore) "Kobler til..." else "🔗 Koble til AuraCore", fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                }

                if (auraCoreStatusMsg.isNotBlank()) {
                    Text(
                        text = auraCoreStatusMsg,
                        style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Medium)
                    )
                }
            }
        }

        // Section 2: Plex Media Server (AuraOS PIN Flow)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "2. Plex Media Server • AuraOS PIN Flow",
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "Connect via Plex OAuth PIN. Generate PIN, claim at plex.tv/link, and choose user profile.",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                Button(
                    onClick = {
                        scope.launch {
                            isGeneratingPin = true
                            val pinResp = PlexManager.generatePin()
                            if (pinResp != null) {
                                plexPinId = pinResp.id
                                plexPinCode = pinResp.code
                            }
                            isGeneratingPin = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE5A00D)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !isGeneratingPin
                ) {
                    Text(if (isGeneratingPin) "Generating PIN..." else "✨ Generate PIN", fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                }

                // In-Page PIN Box
                if (plexPinCode != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, AuraOrangeAccent, RoundedCornerShape(16.dp))
                            .background(AuraSurfaceVariant)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text("YOUR PLEX PIN CODE:", style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary))
                        Text(
                            text = plexPinCode!!,
                            style = TextStyle(fontSize = 42.sp, fontWeight = FontWeight.Black, color = AuraOrangeAccent)
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(plexPinCode!!))
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("📋 Copy", color = AuraOnAccent, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }

                            Button(
                                onClick = {
                                    clipboardManager.setText(AnnotatedString(plexPinCode!!))
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://plex.tv/link"))
                                    context.startActivity(intent)
                                },
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF2C303E)),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text("🔗 Connect ↗", color = AuraTextPrimary, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    isVerifyingPin = true
                                    val authToken = PlexManager.pollPin(plexPinId)
                                    if (authToken != null) {
                                        UserPreferences.setPlexAuthToken(context, authToken)
                                        val users = PlexManager.fetchUsers(authToken)
                                        plexUsers = users
                                        if (users.isNotEmpty()) {
                                            selectedPlexUser = users[0].name
                                            UserPreferences.setPlexUserName(context, users[0].name)
                                        }
                                    }
                                    isVerifyingPin = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF27AE60)),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !isVerifyingPin
                        ) {
                            Text(if (isVerifyingPin) "Verifying..." else "✓ Verify Connection", color = AuraTextPrimary, fontWeight = FontWeight.Bold)
                        }

                        if (plexUsers.isNotEmpty()) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Text("Select Plex User Profile:", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                                plexUsers.forEach { u ->
                                    Button(
                                        onClick = {
                                            selectedPlexUser = u.name
                                            UserPreferences.setPlexUserName(context, u.name)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = if (selectedPlexUser == u.name) AuraOrangeAccent else AuraPill),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(u.name, color = (if (selectedPlexUser == u.name) AuraOnAccent else AuraTextPrimary))
                                    }
                                }
                            }
                        }

                        if (selectedPlexUser.isNotBlank()) {
                            Text(
                                text = "🟢 Connected Plex User: $selectedPlexUser",
                                style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraStatusGreen)
                            )
                        }
                    }
                }
            }
        }

        Text("Music Sources", style = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
        EmbySettingsCard(context)
        JellyfinSettingsCard(context)
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Local Files", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text("Import music stored on this device. Select multiple MP3, WAV or M4A files at once.",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                Button(onClick = { localAudioPicker.launch(arrayOf("audio/*")) }, enabled = !importingLocalFiles,
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent), modifier = Modifier.fillMaxWidth()) {
                    Text(if (importingLocalFiles) "Importing…" else "Choose files from device", color = AuraOnAccent, fontWeight = FontWeight.Bold)
                }
                if (localImportStatus.isNotBlank()) Text(localImportStatus, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            }
        }

        // Section 3: Eclipse / Deezer ARL Integration
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "3. Secondary Source • Eclipse / Deezer ARL",
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "Enter your Deezer ARL token to construct your Eclipse manifest endpoint.",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                OutlinedTextField(
                    value = deezerArlInput,
                    onValueChange = { deezerArlInput = it },
                    label = { Text("Deezer ARL Token", color = AuraTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = AuraOrangeAccent,
                        unfocusedBorderColor = AuraFieldBorder
                    )
                )

                Button(
                    onClick = {
                        val token = deezerArlInput.trim()
                        UserPreferences.setDeezerArlToken(context, token)
                        deezerArlSaved = token.isNotBlank()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("＋ Save Deezer ARL Token", fontWeight = FontWeight.Bold, color = AuraOnAccent)
                }

                if (deezerArlSaved) {
                    Text(
                        text = "🟢 Connected • Eclipse (Deezer ARL)",
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraStatusGreen)
                    )
                }
            }
        }

        // Section 4: Audio Quality (Streaming & Download)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "4. Audio Quality (Streaming & Download)",
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "Select preferred streaming and offline download quality.",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                val qualities = listOf("Standard (128 kbps)", "High (320 kbps)", "Lossless FLAC (Highest Possible)")
                var selectedQuality by remember { mutableStateOf("Lossless FLAC (Highest Possible)") }

                qualities.forEach { q ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { selectedQuality = q }
                            .padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(q, style = TextStyle(fontSize = 14.sp, color = AuraTextPrimary))
                        RadioButton(
                            selected = selectedQuality == q,
                            onClick = { selectedQuality = q },
                            colors = RadioButtonDefaults.colors(selectedColor = AuraOrangeAccent)
                        )
                    }
                }
            }
        }
        // Section 5: Streaming services (Spotify, Apple Music, YouTube Music) — catalog + Deezer matching
        com.aura.amp.ui.components.StreamingSourcesCard()

    }
}

/** Palette switch: the new slate look, or the original "Classic" colours (nothing else changes). */
@Composable
private fun AppearanceCard(context: android.content.Context) {
    val current = AuraPalette.id
    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Appearance", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text("Switch colours any time — only the look changes, every feature stays.",
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                listOf(AuraPaletteId.SLATE to "Slate (new)", AuraPaletteId.CLASSIC to "Classic").forEach { (id, label) ->
                    val selected = current == id
                    val swatch = if (id == AuraPaletteId.CLASSIC) AuraPalette.CLASSIC else AuraPalette.SLATE
                    Row(
                        modifier = Modifier.weight(1f).clip(RoundedCornerShape(14.dp))
                            .background(if (selected) AuraOrangeAccent.copy(alpha = 0.18f) else AuraPill)
                            .border(1.dp, if (selected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(14.dp))
                            .clickable { AuraPalette.select(context, id) }
                            .padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.size(28.dp).clip(RoundedCornerShape(8.dp))
                            .background(androidx.compose.ui.graphics.Brush.linearGradient(listOf(swatch.diagonalStart, swatch.diagonalEnd))))
                        Text(label, style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                    }
                }
            }
        }
    }
}

@Composable
private fun EmbySettingsCard(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(UserPreferences.getEmbyServerUrl(context)) }
    var username by remember { mutableStateOf(UserPreferences.getEmbyUserName(context)) }
    var password by remember { mutableStateOf("") }
    var selectedUserId by remember { mutableStateOf(UserPreferences.getEmbyUserId(context)) }
    var users by remember { mutableStateOf<List<EmbyUser>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(UserPreferences.isEmbyConnected(context)) }
    var status by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Emby Media Server", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text("Connect to your Emby server and browse the music available to your account.",
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Server address") }, placeholder = { Text("https://emby.example.com") }, singleLine = true)
            OutlinedTextField(value = username, onValueChange = { username = it; selectedUserId = "" }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Username") }, singleLine = true)
            if (users.isNotEmpty()) {
                Text("Available Emby users", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                users.forEach { user ->
                    TextButton(onClick = { username = user.name; selectedUserId = user.id }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (selectedUserId == user.id) "✓ ${user.name}" else user.name,
                            color = if (selectedUserId == user.id) AuraOrangeAccent else Color.White)
                    }
                }
            }
            OutlinedTextField(value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button(onClick = {
                scope.launch {
                    busy = true
                    selectedUserId = ""
                    users = EmbyManager.fetchUsers(serverUrl)
                    status = if (users.isEmpty()) "No public users found; enter the account name to sign in." else "Choose a user, then enter its password."
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraPill)) {
                Text(if (busy) "Loading users…" else "Load available users", color = AuraTextPrimary)
            }
            Button(onClick = {
                scope.launch {
                    busy = true
                    val result = EmbyManager.authenticate(serverUrl, username, password)
                    if (result != null && (selectedUserId.isBlank() || result.userId == selectedUserId)) {
                        UserPreferences.saveEmbyConnection(context, serverUrl, result.token, result.userId, result.userName)
                        username = result.userName
                        selectedUserId = result.userId
                        password = ""
                        connected = true
                        status = "Connected as ${result.userName}."
                    } else {
                        connected = false
                        status = if (result == null) "Could not sign in. Check the server address, username and password."
                            else "That login returned a different user than the selected Emby profile."
                    }
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent)) {
                Text(if (busy) "Connecting…" else "Connect Emby", color = AuraOnAccent, fontWeight = FontWeight.Bold)
            }
            if (connected) Text("Connected • ${UserPreferences.getEmbyUserName(context)}", color = AuraStatusGreen)
            if (status.isNotBlank()) Text(status, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            if (connected) TextButton(onClick = {
                UserPreferences.clearEmbyConnection(context)
                connected = false
                users = emptyList()
                status = "Emby disconnected."
            }) { Text("Disconnect Emby", color = AuraTextSecondary) }
        }
    }
}

@Composable
private fun JellyfinSettingsCard(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var serverUrl by remember { mutableStateOf(UserPreferences.getJellyfinServerUrl(context)) }
    var username by remember { mutableStateOf(UserPreferences.getJellyfinUserName(context)) }
    var password by remember { mutableStateOf("") }
    var selectedUserId by remember { mutableStateOf(UserPreferences.getJellyfinUserId(context)) }
    var users by remember { mutableStateOf<List<JellyfinUser>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(UserPreferences.isJellyfinConnected(context)) }
    var status by remember { mutableStateOf("") }

    Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Jellyfin Media Server", style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
            Text("Connect to your Jellyfin server and browse the music available to your account.",
                style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            OutlinedTextField(value = serverUrl, onValueChange = { serverUrl = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Server address") }, placeholder = { Text("https://jellyfin.example.com") }, singleLine = true)
            OutlinedTextField(value = username, onValueChange = { username = it; selectedUserId = "" }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Username") }, singleLine = true)
            if (users.isNotEmpty()) {
                Text("Available Jellyfin users", style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
                users.forEach { user ->
                    TextButton(onClick = { username = user.name; selectedUserId = user.id }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (selectedUserId == user.id) "✓ ${user.name}" else user.name,
                            color = if (selectedUserId == user.id) AuraOrangeAccent else Color.White)
                    }
                }
            }
            OutlinedTextField(value = password, onValueChange = { password = it }, modifier = Modifier.fillMaxWidth(),
                label = { Text("Password") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
            Button(onClick = {
                scope.launch {
                    busy = true
                    selectedUserId = ""
                    users = JellyfinManager.fetchUsers(serverUrl)
                    status = if (users.isEmpty()) "No public users found; enter the account name to sign in." else "Choose a user, then enter its password."
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraPill)) {
                Text(if (busy) "Loading users…" else "Load available users", color = AuraTextPrimary)
            }
            Button(onClick = {
                scope.launch {
                    busy = true
                    val result = JellyfinManager.authenticate(serverUrl, username, password)
                    if (result != null && (selectedUserId.isBlank() || result.userId == selectedUserId)) {
                        UserPreferences.saveJellyfinConnection(context, serverUrl, result.token, result.userId, result.userName)
                        username = result.userName
                        selectedUserId = result.userId
                        password = ""
                        connected = true
                        status = "Connected as ${result.userName}."
                    } else {
                        connected = false
                        status = if (result == null) "Could not sign in. Check the server address, username and password."
                            else "That login returned a different user than the selected Jellyfin profile."
                    }
                    busy = false
                }
            }, enabled = !busy && serverUrl.isNotBlank() && username.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent)) {
                Text(if (busy) "Connecting…" else "Connect Jellyfin", color = AuraOnAccent, fontWeight = FontWeight.Bold)
            }
            if (connected) Text("Connected • ${UserPreferences.getJellyfinUserName(context)}", color = AuraStatusGreen)
            if (status.isNotBlank()) Text(status, style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary))
            if (connected) TextButton(onClick = {
                UserPreferences.clearJellyfinConnection(context)
                connected = false
                users = emptyList()
                status = "Jellyfin disconnected."
            }) { Text("Disconnect Jellyfin", color = AuraTextSecondary) }
        }
    }
}
