package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.AuraCoreConnectionInfo
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.EclipseStatus
import no.aura.amp.desktop.core.MediaServerKind
import no.aura.amp.desktop.core.MediaServerStatus
import no.aura.amp.desktop.core.PendingSasPrompt
import no.aura.amp.desktop.core.PlexPinState
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Mode C – Sources, Servers & Audio Output hub:
 *  1. Deezer & Eclipse (ARL token for full-length Deezer/iTunes playback)
 *  2. AuraMusic Library (AuraCore TLS-pinned HTTPS)
 *  3. Media Servers (Plex PIN, Jellyfin, Emby)
 *  4. Local FLAC/MP3/WAV/M4A playback (libVLC) + TV/Desktop preview mode
 *  5. Audio Outputs & AuraPlay v2 receivers
 */
@Composable
fun ServerDeviceScreen(
    devices: List<OutputDevice>,
    onSelectOutput: (String) -> Unit,
    contentFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    auraCoreInfo: AuraCoreConnectionInfo = AuraCoreConnectionInfo(),
    discoveredCoreServers: List<DiscoveredCoreServer> = emptyList(),
    isBusyCore: Boolean = false,
    coreFeedback: String? = null,
    onDiscoverCore: () -> Unit = {},
    onPairCore: (baseUrl: String, code: String) -> Unit = { _, _ -> },
    onSyncCore: () -> Unit = {},
    onUnpairCore: () -> Unit = {},
    eclipseStatus: EclipseStatus = EclipseStatus(),
    eclipseFeedback: String? = null,
    isBusyEclipse: Boolean = false,
    onSaveDeezerArl: (String) -> Unit = {},
    onClearDeezerArl: () -> Unit = {},
    plexStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.PLEX),
    jellyfinStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.JELLYFIN),
    embyStatus: MediaServerStatus = MediaServerStatus(MediaServerKind.EMBY),
    plexPin: PlexPinState? = null,
    mediaServerFeedback: String? = null,
    isBusyMediaServer: Boolean = false,
    onStartPlexPin: () -> Unit = {},
    onPollPlexPin: (Long) -> Unit = {},
    onConnectJellyfin: (url: String, user: String, pass: String) -> Unit = { _, _, _ -> },
    onConnectEmby: (url: String, user: String, pass: String) -> Unit = { _, _, _ -> },
    onDisconnectMediaServer: (MediaServerKind) -> Unit = {},
    discoveredAuraPlay: List<AuraPlayDevice> = emptyList(),
    auraPlayStatus: String? = null,
    auraPlayReceiverReady: Boolean = false,
    isAuraPlayConnected: Boolean = false,
    pendingSas: PendingSasPrompt? = null,
    onScanAuraPlay: () -> Unit = {},
    onPairAuraPlay: (AuraPlayDevice, String) -> Unit = { _, _ -> },
    onPairManualAuraPlay: (hostPort: String, code: String) -> Unit = { _, _ -> },
    onSendPlaylistsToTv: () -> Unit = {},
    onSendArlToTv: () -> Unit = {},
    onConfirmSas: (Boolean) -> Unit = {},
    auraPlayPairingCode: String? = null,
    auraPlayLocalEndpoint: String? = null,
    onOpenAuraPlayPairing: () -> Unit = {},
    onCloseAuraPlayPairing: () -> Unit = {},
    localTracksCount: Int = 0,
    isVlcAvailable: Boolean = true,
    isTvMode: Boolean = false,
    onToggleTvMode: () -> Unit = {},
    onOpenLocalFiles: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var serverUrlInput by remember(auraCoreInfo.baseUrl) {
        mutableStateOf(auraCoreInfo.plainUrl.ifBlank { auraCoreInfo.baseUrl.ifBlank { "http://192.168.1.10:8989" } })
    }
    var pairingCodeInput by remember { mutableStateOf("") }
    var arlInput by remember { mutableStateOf("") }
    var manualTvHost by remember { mutableStateOf("192.168.1.50:47131") }
    var manualTvPin by remember { mutableStateOf("") }

    var selectedMediaTab by remember { mutableStateOf(MediaServerKind.PLEX) }
    var jfUrl by remember { mutableStateOf(jellyfinStatus.serverUrl.ifBlank { "http://192.168.1.10:8096" }) }
    var jfUser by remember { mutableStateOf(jellyfinStatus.userName) }
    var jfPass by remember { mutableStateOf("") }
    var embyUrl by remember { mutableStateOf(embyStatus.serverUrl.ifBlank { "http://192.168.1.10:8096" }) }
    var embyUser by remember { mutableStateOf(embyStatus.userName) }
    var embyPass by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = if (isTvMode) 16.dp else 24.dp,
                end = if (isTvMode) 20.dp else 34.dp,
                top = if (isTvMode) 12.dp else 20.dp,
            ),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(if (isTvMode) 10.dp else 12.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "INNSTILLINGER • KILDER, MEDIESERVERE & LYDUTGANG",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.1.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = if (auraCoreInfo.connected && auraCoreInfo.serverName.isNotBlank()) {
                            "Settings • ${auraCoreInfo.serverName}"
                        } else {
                            "Settings"
                        },
                        color = AuraColors.TextPrimary,
                        fontSize = if (isTvMode) 32.sp else 42.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.0).sp,
                    )
                    Spacer(Modifier.height(5.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(9.dp)
                                .clip(CircleShape)
                                .background(if (auraCoreInfo.connected || eclipseStatus.connected) AuraColors.StatusOnline else AuraColors.Accent)
                        )
                        Icon(
                            imageVector = if (auraCoreInfo.tlsPinned) Icons.Rounded.Lock else Icons.Rounded.Dns,
                            contentDescription = null,
                            tint = AuraColors.Accent,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = buildString {
                                append(
                                    when {
                                        isTvMode -> "Media3 ExoPlayer aktiv"
                                        isVlcAvailable -> "libVLC aktiv"
                                        else -> "libVLC ikke funnet"
                                    }
                                )
                                append("  •  ")
                                append(if (eclipseStatus.connected) "Deezer Eclipse tilkoblet" else "Deezer 30s forhåndsvisning")
                                if (auraCoreInfo.connected) {
                                    append("  •  AuraMusicEngine (${auraCoreInfo.tracksCount} spor)")
                                }
                                if (auraPlayReceiverReady) {
                                    append("  •  AuraPlay mottaker klar")
                                }
                            },
                            color = AuraColors.TextSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }

                // TV / Desktop preview toggle (shown on Desktop only)
                if (!isTvMode) {
                    SecondaryActionChip(
                        label = "Desktop-modus (Cmd+T)",
                        icon = Icons.Rounded.DesktopWindows,
                        isTvMode = false,
                        onClick = onToggleTvMode,
                    )
                }
            }
        }

        // ---- 0. AuraPlay Receiver (Koble til telefon / fjernkontroll) ----
        item(key = "auraplay_receiver_card") {
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(
                        width = if (auraPlayPairingCode != null) 1.5.dp else 1.dp,
                        color = if (auraPlayPairingCode != null) AuraColors.AccentBorder else AuraColors.Hairline,
                        shape = shape,
                    )
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CastConnected,
                            contentDescription = null,
                            tint = AuraColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                        Column {
                            Text(
                                text = "AURAPLAY MOTTAKER • KOBLE TIL TELEFON / FJERNKONTROLL",
                                color = AuraColors.Accent,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 0.9.sp,
                            )
                            Text(
                                text = when {
                                    !auraPlayLocalEndpoint.isNullOrBlank() -> "Klar for tilkobling på $auraPlayLocalEndpoint"
                                    auraPlayReceiverReady -> "AuraPlay v2-mottaker aktiv på lokalnettet"
                                    else -> "Starter AuraPlay v2-mottaker…"
                                },
                                color = AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!auraPlayPairingCode.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.Black.copy(alpha = 0.38f))
                                    .border(1.5.dp, AuraColors.Accent, RoundedCornerShape(8.dp))
                                    .padding(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = auraPlayPairingCode,
                                    color = Color.White,
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Black,
                                    letterSpacing = 3.sp,
                                )
                            }
                            SecondaryActionChip(
                                label = "Ny kode",
                                isTvMode = isTvMode,
                                onClick = onOpenAuraPlayPairing,
                                modifier = Modifier
                                    .focusRequester(contentFocusRequester)
                                    .focusProperties {
                                        up = topCardsFocusRequester
                                        left = railFocusRequester
                                    },
                            )
                        } else {
                            AccentChipButton(
                                label = "Vis paringskode",
                                isTvMode = isTvMode,
                                onClick = onOpenAuraPlayPairing,
                                modifier = Modifier
                                    .focusRequester(contentFocusRequester)
                                    .focusProperties {
                                        up = topCardsFocusRequester
                                        left = railFocusRequester
                                    },
                            )
                        }
                    }
                }
                Text(
                    text = if (!auraPlayLocalEndpoint.isNullOrBlank()) {
                        "Åpne AuraAmp på mobilen → AuraPlay → trykk på denne enheten (eller legg inn $auraPlayLocalEndpoint manuelt med koden over). Støtter full kø-styring, legg i kø og fjernkontroll."
                    } else {
                        "Åpne AuraAmp på mobilen → AuraPlay på samme Wi-Fi for å koble til og styre kø og avspilling."
                    },
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        // ---- 1. Deezer & Eclipse (ARL) ----
        item(key = "deezer_eclipse_card") {
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, if (eclipseStatus.connected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Rounded.Key, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(18.dp))
                        Column {
                            Text(
                                text = "DEEZER KONTO VIA ECLIPSE (ARL)",
                                color = AuraColors.TextSecondary,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.9.sp,
                            )
                            Text(
                                text = eclipseStatus.statusMessage,
                                color = AuraColors.TextPrimary,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                    if (eclipseStatus.connected) {
                        SecondaryActionChip(
                            label = "Fjern ARL",
                            isTvMode = isTvMode,
                            onClick = onClearDeezerArl,
                            modifier = Modifier.focusProperties { left = railFocusRequester },
                        )
                    }
                }

                if (!eclipseStatus.connected) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactField(
                            value = arlInput,
                            onValueChange = { arlInput = it },
                            placeholder = "Lim inn Deezer ARL-token for full lengde via Eclipse…",
                            onFocusChanged = onTextInputFocusChanged,
                            isSecret = true,
                            isTvMode = isTvMode,
                            modifier = Modifier
                                .weight(1f)
                                .focusProperties { left = railFocusRequester },
                        )
                        AccentChipButton(
                            label = if (isBusyEclipse) "Validerer…" else "Koble til Eclipse",
                            isTvMode = isTvMode,
                            onClick = { onSaveDeezerArl(arlInput) },
                        )
                    }
                }

                if (!eclipseFeedback.isNullOrBlank()) {
                    Text(text = eclipseFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 2. AuraMusic Library (AuraCore TLS-pinned HTTPS) ----
        item(key = "auracore_card") {
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, if (auraCoreInfo.connected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "AURAMUSIC LIBRARY • AURACORE (TLS-PINNED HTTPS)",
                            color = AuraColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = if (auraCoreInfo.connected) {
                                "${auraCoreInfo.baseUrl}  •  ${auraCoreInfo.tracksCount} spor${if (auraCoreInfo.tlsPinned) " • TLS-pinned" else ""}"
                            } else {
                                "Par med 6-sifret kode fra AuraCore for eget FLAC-bibliotek"
                            },
                            color = AuraColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!auraCoreInfo.connected) {
                            SecondaryActionChip(
                                label = if (isBusyCore) "Søker…" else "Søk på LAN",
                                isTvMode = isTvMode,
                                onClick = onDiscoverCore,
                            )
                        } else {
                            SecondaryActionChip(
                                label = if (isBusyCore) "Synkroniserer…" else "Synkroniser",
                                isTvMode = isTvMode,
                                onClick = onSyncCore,
                            )
                            SecondaryActionChip(label = "Koble fra", isTvMode = isTvMode, onClick = onUnpairCore)
                        }
                    }
                }

                if (!auraCoreInfo.connected) {
                    if (discoveredCoreServers.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Funnet:", color = AuraColors.TextSecondary, fontSize = 12.sp)
                            discoveredCoreServers.forEach { srv ->
                                SecondaryActionChip(
                                    label = "${srv.serverName} (${srv.baseUrl.removePrefix("http://")})",
                                    isTvMode = isTvMode,
                                    onClick = { serverUrlInput = srv.baseUrl },
                                )
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CompactField(
                            value = serverUrlInput,
                            onValueChange = { serverUrlInput = it },
                            placeholder = "http://192.168.1.10:8989",
                            onFocusChanged = onTextInputFocusChanged,
                            isTvMode = isTvMode,
                            modifier = Modifier
                                .weight(0.54f)
                                .focusProperties { left = railFocusRequester },
                        )
                        CompactField(
                            value = pairingCodeInput,
                            onValueChange = { pairingCodeInput = it.filter { ch -> ch.isDigit() }.take(6) },
                            placeholder = "6-sifret kode",
                            onFocusChanged = onTextInputFocusChanged,
                            isTvMode = isTvMode,
                            modifier = Modifier.weight(0.24f),
                        )
                        AccentChipButton(
                            label = if (isBusyCore) "Kobler til…" else "Par & koble til",
                            isTvMode = isTvMode,
                            onClick = { onPairCore(serverUrlInput, pairingCodeInput) },
                        )
                    }
                }

                if (!coreFeedback.isNullOrBlank()) {
                    Text(text = coreFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 3. Media Servers (Plex / Jellyfin / Emby) ----
        item(key = "media_servers_card") {
            val shape = RoundedCornerShape(10.dp)
            val currentStatus = when (selectedMediaTab) {
                MediaServerKind.PLEX -> plexStatus
                MediaServerKind.JELLYFIN -> jellyfinStatus
                MediaServerKind.EMBY -> embyStatus
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, if (currentStatus.connected) AuraColors.AccentBorder else AuraColors.Hairline, shape)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column {
                        Text(
                            text = "MEDIESERVERE (PLEX • JELLYFIN • EMBY)",
                            color = AuraColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                        )
                        Text(
                            text = currentStatus.statusMessage,
                            color = AuraColors.TextPrimary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        MediaServerKind.entries.forEach { kind ->
                            val isSelected = kind == selectedMediaTab
                            val connected = when (kind) {
                                MediaServerKind.PLEX -> plexStatus.connected
                                MediaServerKind.JELLYFIN -> jellyfinStatus.connected
                                MediaServerKind.EMBY -> embyStatus.connected
                            }
                            val tabShape = RoundedCornerShape(8.dp)
                            Row(
                                modifier = Modifier
                                    .auraTvFocusable(
                                        isTvMode = isTvMode,
                                        shape = tabShape,
                                        focusScale = 1.04f,
                                        onClick = { selectedMediaTab = kind },
                                    )
                                    .background(if (isSelected) AuraColors.AccentTint else AuraColors.CardSurfaceSubtle)
                                    .border(1.dp, if (isSelected) AuraColors.Accent else AuraColors.Hairline, tabShape)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (connected) {
                                    Box(Modifier.size(6.dp).clip(CircleShape).background(AuraColors.StatusOnline))
                                }
                                Text(
                                    text = kind.label,
                                    color = if (isSelected) AuraColors.Accent else AuraColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }

                when (selectedMediaTab) {
                    MediaServerKind.PLEX -> {
                        if (plexStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("Plex er tilkoblet med ${plexStatus.tracksCount} lydspor.", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = "Koble fra Plex", isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.PLEX) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = if (plexPin != null) "Gå til plex.tv/link og skriv inn koden: ${plexPin.code}" else "Logg inn med Plex PIN-kode for å hente musikkbiblioteket ditt.",
                                    color = if (plexPin != null) AuraColors.Accent else AuraColors.TextSecondary,
                                    fontSize = 13.sp,
                                    fontWeight = if (plexPin != null) FontWeight.Bold else FontWeight.Normal,
                                    modifier = Modifier.weight(1f),
                                )
                                if (plexPin == null) {
                                    AccentChipButton(
                                        label = if (isBusyMediaServer) "Henter…" else "Generer Plex PIN",
                                        isTvMode = isTvMode,
                                        onClick = onStartPlexPin,
                                        modifier = Modifier.focusProperties { left = railFocusRequester },
                                    )
                                } else {
                                    AccentChipButton(
                                        label = "Fullfør innlogging",
                                        isTvMode = isTvMode,
                                        onClick = { onPollPlexPin(plexPin.pinId) },
                                        modifier = Modifier.focusProperties { left = railFocusRequester },
                                    )
                                }
                            }
                        }
                    }

                    MediaServerKind.JELLYFIN -> {
                        if (jellyfinStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${jellyfinStatus.serverUrl} (${jellyfinStatus.tracksCount} spor)", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = "Koble fra Jellyfin", isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.JELLYFIN) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CompactField(jfUrl, { jfUrl = it }, "http://192.168.1.10:8096", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.42f).focusProperties { left = railFocusRequester })
                                CompactField(jfUser, { jfUser = it }, "Brukernavn", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.24f))
                                CompactField(jfPass, { jfPass = it }, "Passord", onTextInputFocusChanged, isSecret = true, isTvMode = isTvMode, modifier = Modifier.weight(0.20f))
                                AccentChipButton(label = if (isBusyMediaServer) "…" else "Koble til", isTvMode = isTvMode, onClick = { onConnectJellyfin(jfUrl, jfUser, jfPass) })
                            }
                        }
                    }

                    MediaServerKind.EMBY -> {
                        if (embyStatus.connected) {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text("${embyStatus.serverUrl} (${embyStatus.tracksCount} spor)", color = AuraColors.TextSecondary, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                SecondaryActionChip(label = "Koble fra Emby", isTvMode = isTvMode, onClick = { onDisconnectMediaServer(MediaServerKind.EMBY) })
                            }
                        } else {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                CompactField(embyUrl, { embyUrl = it }, "http://192.168.1.10:8096", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.42f).focusProperties { left = railFocusRequester })
                                CompactField(embyUser, { embyUser = it }, "Brukernavn", onTextInputFocusChanged, isTvMode = isTvMode, modifier = Modifier.weight(0.24f))
                                CompactField(embyPass, { embyPass = it }, "Passord", onTextInputFocusChanged, isSecret = true, isTvMode = isTvMode, modifier = Modifier.weight(0.20f))
                                AccentChipButton(label = if (isBusyMediaServer) "…" else "Koble til", isTvMode = isTvMode, onClick = { onConnectEmby(embyUrl, embyUser, embyPass) })
                            }
                        }
                    }
                }

                if (!mediaServerFeedback.isNullOrBlank()) {
                    Text(text = mediaServerFeedback, color = AuraColors.AccentSoft, fontSize = 12.5.sp)
                }
            }
        }

        // ---- 4. Local Audio Playback (Desktop file picker only) ----
        if (!isTvMode) {
            item(key = "local_audio_card") {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(AuraColors.CardSurface)
                        .border(1.dp, AuraColors.Hairline, shape)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(14.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Lokal musikkavspilling (FLAC / MP3 / WAV / M4A)",
                            color = AuraColors.TextPrimary,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = buildString {
                                append(if (isVlcAvailable) "libVLC lydmotor aktiv og klar" else "libVLC ikke funnet")
                                if (localTracksCount > 0) append("  •  $localTracksCount lokale spor lastet")
                            },
                            color = AuraColors.TextSecondary,
                            fontSize = 12.5.sp,
                        )
                    }
                    AccentChipButton(label = "Åpne lydfiler (Cmd+O)", isTvMode = false, onClick = onOpenLocalFiles)
                }
            }
        }

        // ---- 5. SAS Verification Banner (AuraPlay v2) ----
        if (pendingSas != null) {
            item(key = "sas_prompt") {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(AuraColors.AccentTint)
                        .border(1.5.dp, AuraColors.Accent, shape)
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (pendingSas.isIncoming) "INNKOMMENDE AURAPLAY-PARING" else "BEKREFT KONTROLLTALL",
                            color = AuraColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Viser ${pendingSas.deviceName} tallet ${pendingSas.sasCode}?",
                            color = AuraColors.TextPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    SecondaryActionChip(label = "Avvis", isTvMode = isTvMode, onClick = { onConfirmSas(false) })
                    AccentChipButton(label = "Bekreft", isTvMode = isTvMode, onClick = { onConfirmSas(true) })
                }
            }
        }

        // ---- 6. Output Devices & AuraPlay v2 Receivers ----
        item(key = "outputs_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = "VELG LYDUTGANG (LOKAL DAC / AURAPLAY v2)",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.0.sp,
                    )
                    if (!auraPlayStatus.isNullOrBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(text = auraPlayStatus, color = AuraColors.TextSecondary.copy(alpha = 0.85f), fontSize = 12.sp)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (isAuraPlayConnected) {
                        SecondaryActionChip(label = "Send spillelister til TV", isTvMode = isTvMode, onClick = onSendPlaylistsToTv)
                        if (eclipseStatus.connected) {
                            SecondaryActionChip(label = "Send Deezer ARL til TV", isTvMode = isTvMode, onClick = onSendArlToTv)
                        }
                    }
                    SecondaryActionChip(label = "Søk etter AuraBox TV", isTvMode = isTvMode, onClick = onScanAuraPlay)
                }
            }
        }

        item(key = "manual_auraplay_pair") {
            val shape = RoundedCornerShape(10.dp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(1.dp, AuraColors.Hairline, shape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CompactField(
                    value = manualTvHost,
                    onValueChange = { manualTvHost = it },
                    placeholder = "AuraBox TV IP:port (f.eks. 192.168.1.50:47131)",
                    onFocusChanged = onTextInputFocusChanged,
                    isTvMode = isTvMode,
                    modifier = Modifier
                        .weight(0.52f)
                        .focusProperties { left = railFocusRequester },
                )
                CompactField(
                    value = manualTvPin,
                    onValueChange = { manualTvPin = it.filter { ch -> ch.isDigit() }.take(6) },
                    placeholder = "6-sifret PIN (valgfri)",
                    onFocusChanged = onTextInputFocusChanged,
                    isTvMode = isTvMode,
                    modifier = Modifier.weight(0.26f),
                )
                AccentChipButton(
                    label = "Par TV manuelt",
                    isTvMode = isTvMode,
                    onClick = { onPairManualAuraPlay(manualTvHost, manualTvPin) },
                )
            }
        }

        itemsIndexed(devices, key = { _, d -> d.id }) { index, device ->
            OutputDeviceCard(
                device = device,
                isTvMode = isTvMode,
                onClick = { onSelectOutput(device.id) },
                modifier = Modifier.focusProperties {
                    if (index == devices.lastIndex) down = dockPlayFocusRequester
                    left = railFocusRequester
                },
            )
        }

        val unpaired = discoveredAuraPlay.filter { !it.isPaired }
        if (unpaired.isNotEmpty()) {
            item(key = "unpaired_header") {
                Text(
                    text = "OPPDAGEDE AURAPLAY-MOTTAKERE PÅ LOKALNETTET",
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.0.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            itemsIndexed(unpaired, key = { _, d -> "disc:${d.deviceId}:${d.host}" }) { _, dev ->
                DiscoveredAuraPlayRow(device = dev, isTvMode = isTvMode, onPair = { onPairAuraPlay(dev, "") })
            }
        }
    }
}

@Composable
private fun CompactField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    onFocusChanged: (Boolean) -> Unit,
    isSecret: Boolean = false,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    var isEditing by remember(isTvMode) { mutableStateOf(!isTvMode) }
    val inputFocus = remember { FocusRequester() }
    val boxFocus = remember { FocusRequester() }

    if (isTvMode && !isEditing) {
        // TV navigation mode: D-pad glides cleanly past text fields until user explicitly presses OK to edit!
        Box(
            modifier = modifier
                .height(40.dp)
                .auraTvFocusable(
                    isTvMode = true,
                    shape = shape,
                    focusRequester = boxFocus,
                    focusScale = 1.03f,
                    onClick = { isEditing = true },
                )
                .background(AuraColors.CardSurfaceSubtle, shape)
                .border(1.dp, AuraColors.Hairline, shape)
                .padding(horizontal = 12.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            val displayText = when {
                value.isEmpty() -> "$placeholder  (OK for å skrive)"
                isSecret -> "•".repeat(value.length.coerceAtMost(24))
                else -> value
            }
            Text(
                text = displayText,
                color = if (value.isEmpty()) AuraColors.TextSecondary.copy(alpha = 0.72f) else Color.White,
                fontSize = 13.sp,
                maxLines = 1,
            )
        }
        return
    }

    LaunchedEffect(isTvMode, isEditing) {
        if (isTvMode && isEditing) {
            kotlinx.coroutines.delay(40L)
            runCatching { inputFocus.requestFocus() }
        }
    }

    Box(
        modifier = modifier
            .height(if (isTvMode) 40.dp else 38.dp)
            .clip(shape)
            .background(AuraColors.CardSurfaceSubtle)
            .border(if (focused) 2.dp else 1.dp, if (focused) AuraColors.Accent else AuraColors.Hairline, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(text = placeholder, color = AuraColors.TextSecondary.copy(alpha = 0.65f), fontSize = 13.sp, maxLines = 1)
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
            textStyle = TextStyle(color = Color.White, fontSize = 13.sp),
            cursorBrush = SolidColor(AuraColors.Accent),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    if (isTvMode) {
                        isEditing = false
                        onFocusChanged(false)
                    }
                },
            ),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(inputFocus)
                .onKeyEvent { event ->
                    if (isTvMode && event.type == KeyEventType.KeyUp &&
                        (event.key == Key.Escape || event.key == Key.Back || event.key == Key.Enter)
                    ) {
                        isEditing = false
                        onFocusChanged(false)
                        true
                    } else {
                        false
                    }
                }
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                    if (isTvMode && !it.isFocused && isEditing) {
                        isEditing = false
                    }
                },
        )
    }
}

@Composable
private fun AccentChipButton(
    label: String,
    onClick: () -> Unit,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = modifier
            .height(if (isTvMode) 38.dp else 36.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.08f,
                focusTintAlpha = 0.0f,
                focusBorderColor = Color.White,
                onClick = onClick,
            )
            .background(AuraColors.Accent, shape)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun SecondaryActionChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector = Icons.Rounded.Refresh,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = modifier
            .height(if (isTvMode) 36.dp else 34.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.07f,
                onClick = onClick,
            )
            .background(AuraColors.CardSurfaceSubtle, shape)
            .border(1.dp, AuraColors.Hairline, shape)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
        Text(text = label, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
    }
}

@Composable
private fun DiscoveredAuraPlayRow(
    device: AuraPlayDevice,
    isTvMode: Boolean = false,
    onPair: () -> Unit,
) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(62.dp)
            .clip(shape)
            .background(AuraColors.CardSurface)
            .border(1.dp, AuraColors.Hairline, shape)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Tv, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(text = device.name, color = AuraColors.TextPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Text(text = "${device.host}:${device.port}  •  AuraPlay v2 (${device.type})", color = AuraColors.TextSecondary, fontSize = 12.sp)
        }
        AccentChipButton(label = "Par enhet", isTvMode = isTvMode, onClick = onPair)
    }
}

@Composable
private fun OutputDeviceCard(
    device: OutputDevice,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(68.dp)
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusScale = 1.035f,
                onClick = onClick,
            )
            .background(if (isHovered || isFocused) AuraColors.CardSurfaceHover else AuraColors.CardSurface, shape)
            .border(
                width = if (isFocused) 2.5.dp else 1.dp,
                color = when {
                    isFocused -> AuraColors.Accent
                    device.active -> AuraColors.AccentBorder
                    else -> AuraColors.Hairline
                },
                shape = shape,
            )
            .hoverable(interactionSource),
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = if (device.isRemoteAuraPlay) Icons.Rounded.Tv else Icons.Rounded.Speaker,
                contentDescription = null,
                tint = if (device.active) AuraColors.Accent else AuraColors.TextSecondary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = device.name,
                    color = if (device.active) AuraColors.Accent else AuraColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "${device.transport}  •  ${device.spec}",
                    color = AuraColors.TextSecondary,
                    fontSize = 12.5.sp,
                )
            }
            if (device.active) {
                Icon(Icons.Rounded.CheckCircle, contentDescription = "Aktiv", tint = AuraColors.Accent, modifier = Modifier.size(20.dp))
            }
        }

        if (device.active) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(AuraColors.Accent)
            )
        }
    }
}
