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
import com.aura.amp.data.PlaylistManager
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.data.UserPreferences
import com.aura.amp.repository.PlexManager
import com.aura.amp.repository.PlexUser
import com.aura.amp.repository.EmbyManager
import com.aura.amp.repository.EmbyUser
import com.aura.amp.repository.JellyfinManager
import com.aura.amp.repository.JellyfinUser
import com.aura.amp.ui.theme.*
import kotlinx.coroutines.launch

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

    // AMC (AuraMusic Companion) State
    var amcConnected by remember { mutableStateOf(UserPreferences.isAmcConnected(context)) }
    var amcServerUrl by remember { mutableStateOf(UserPreferences.getAmcServerUrl(context)) }
    var amcServerName by remember { mutableStateOf(UserPreferences.getAmcServerName(context)) }
    var amcUrlInput by remember { mutableStateOf(UserPreferences.getAmcServerUrl(context)) }
    var amcCodeInput by remember { mutableStateOf("") }
    var isDiscoveringAmc by remember { mutableStateOf(false) }
    var isPairingAmc by remember { mutableStateOf(false) }
    var amcDiscoveredServers by remember { mutableStateOf<List<com.aura.amp.repository.AmcServerInfo>>(emptyList()) }
    var amcStatusMsg by remember { mutableStateOf("") }
    var amcSummary by remember { mutableStateOf<com.aura.amp.repository.AmcLibrarySummary?>(null) }

    LaunchedEffect(amcConnected) {
        if (amcConnected) {
            val res = com.aura.amp.repository.AmcManager.fetchLibrarySummary(context)
            if (res.isSuccess) {
                amcSummary = res.getOrNull()
            }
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

        // Section 1: AuraMusic Engine
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "AuraMusic Engine",
                    style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "The complete engine for all your music under one roof. The player for the people!",
                    style = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, color = AuraTextSecondary)
                )
            }
        }

        // Section 2: AuraMusic Companion (AMC)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "AuraMusic Companion (AMC)",
                        style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    if (amcConnected) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = Color(0x222ECC71)
                        ) {
                            Text(
                                text = "🟢 Tilkoblet",
                                color = AuraStatusGreen,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }

                if (amcConnected) {
                    Text(
                        text = "Server: $amcServerName",
                        style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Text(
                        text = amcServerUrl,
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                    )

                    amcSummary?.let { summary ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(AuraSurfaceVariant)
                                .padding(12.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceAround
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${summary.tracks}", fontWeight = FontWeight.Bold, color = AuraOrangeAccent, fontSize = 16.sp)
                                    Text("Spor", fontSize = 11.sp, color = AuraTextSecondary)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${summary.albums}", fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 16.sp)
                                    Text("Album", fontSize = 11.sp, color = AuraTextSecondary)
                                }
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("${summary.artists}", fontWeight = FontWeight.Bold, color = AuraTextPrimary, fontSize = 16.sp)
                                    Text("Artister", fontSize = 11.sp, color = AuraTextSecondary)
                                }
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                scope.launch {
                                    val res = com.aura.amp.repository.AmcManager.fetchLibrarySummary(context)
                                    if (res.isSuccess) {
                                        amcSummary = res.getOrNull()
                                        amcStatusMsg = "Bibliotek oppdatert!"
                                    } else {
                                        amcStatusMsg = "Kunne ikke hente bibliotek."
                                    }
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
                                    com.aura.amp.repository.AmcManager.unpair(context)
                                    amcConnected = false
                                    amcServerUrl = ""
                                    amcServerName = ""
                                    amcSummary = null
                                    amcStatusMsg = "Koble fra AMC fullført."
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
                        text = "Koble til din egen AMC-musikkserver på lokalnettet med en 6-sifret paringskode fra admin-siden.",
                        style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary, lineHeight = 17.sp)
                    )

                    Button(
                        onClick = {
                            scope.launch {
                                isDiscoveringAmc = true
                                amcStatusMsg = "Søker etter AMC-servere på Wi-Fi..."
                                amcDiscoveredServers = com.aura.amp.repository.AmcManager.discoverServers(3000)
                                isDiscoveringAmc = false
                                if (amcDiscoveredServers.isEmpty()) {
                                    amcStatusMsg = "Ingen AMC-servere funnet på lokalnettet. Tast inn IP manuelt."
                                } else {
                                    amcStatusMsg = "Funnet ${amcDiscoveredServers.size} AMC server(e)."
                                    if (amcDiscoveredServers.size == 1) {
                                        amcUrlInput = amcDiscoveredServers.first().baseUrl
                                    }
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isDiscoveringAmc
                    ) {
                        Text(if (isDiscoveringAmc) "Søker på Wi-Fi..." else "✨ Søk etter AMC på Wi-Fi", fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }

                    if (amcDiscoveredServers.isNotEmpty()) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Oppdagede servere:", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                            amcDiscoveredServers.forEach { server ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(AuraSurfaceVariant)
                                        .clickable { amcUrlInput = server.baseUrl }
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
                        value = amcUrlInput,
                        onValueChange = { amcUrlInput = it },
                        label = { Text("Serveradresse (http://192.168.x.x:8484)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    OutlinedTextField(
                        value = amcCodeInput,
                        onValueChange = { amcCodeInput = it.take(6) },
                        label = { Text("6-sifret paringskode") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraPill
                        )
                    )

                    Button(
                        onClick = {
                            if (amcUrlInput.isBlank() || amcCodeInput.isBlank()) {
                                amcStatusMsg = "Vennligst oppgi både serveradresse og 6-sifret kode."
                                return@Button
                            }
                            scope.launch {
                                isPairingAmc = true
                                amcStatusMsg = "Kobler til AMC..."
                                val res = com.aura.amp.repository.AmcManager.claimCode(amcUrlInput, amcCodeInput)
                                isPairingAmc = false
                                if (res.isSuccess) {
                                    val pair = res.getOrThrow()
                                    UserPreferences.saveAmcConnection(context, pair.baseUrl, pair.token, pair.serverId, pair.serverName)
                                    amcConnected = true
                                    amcServerUrl = pair.baseUrl
                                    amcServerName = pair.serverName
                                    amcStatusMsg = "Tilkoblet AMC!"
                                } else {
                                    amcStatusMsg = res.exceptionOrNull()?.message ?: "Paring feilet."
                                }
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isPairingAmc
                    ) {
                        Text(if (isPairingAmc) "Kobler til..." else "🔗 Koble til AMC", fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                }

                if (amcStatusMsg.isNotBlank()) {
                    Text(
                        text = amcStatusMsg,
                        style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.Medium)
                    )
                }
            }
        }

        // Section 3: Plex Media Server (AuraOS PIN Flow)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "3. Plex Media Server • AuraOS PIN Flow",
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

        // Section 4: Eclipse / Deezer ARL Integration
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "4. Secondary Source • Eclipse / Deezer ARL",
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

        // Section 5: Audio Quality (Streaming & Download)
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard)
        ) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "5. Audio Quality (Streaming & Download)",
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
        // Section 6: Streaming services (Spotify, Apple Music, YouTube Music) — catalog + Deezer matching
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
