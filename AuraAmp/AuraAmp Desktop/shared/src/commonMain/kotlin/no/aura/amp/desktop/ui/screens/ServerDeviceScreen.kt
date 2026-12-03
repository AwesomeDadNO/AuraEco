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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.AuraCoreConnectionInfo
import no.aura.amp.desktop.core.AuraPlayDevice
import no.aura.amp.desktop.core.DiscoveredCoreServer
import no.aura.amp.desktop.core.PendingSasPrompt
import no.aura.amp.desktop.model.OutputDevice
import no.aura.amp.desktop.theme.AuraColors

/**
 * Mode C – Server / AuraCore TLS pairing / Local Files / AuraPlay v2 & Audio Output screen.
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
    discoveredAuraPlay: List<AuraPlayDevice> = emptyList(),
    auraPlayStatus: String? = null,
    pendingSas: PendingSasPrompt? = null,
    onScanAuraPlay: () -> Unit = {},
    onPairAuraPlay: (AuraPlayDevice, String) -> Unit = { _, _ -> },
    onConfirmSas: (Boolean) -> Unit = {},
    localTracksCount: Int = 0,
    isVlcAvailable: Boolean = true,
    onOpenLocalFiles: () -> Unit = {},
    onTextInputFocusChanged: (Boolean) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var serverUrlInput by remember(auraCoreInfo.baseUrl) {
        mutableStateOf(auraCoreInfo.plainUrl.ifBlank { auraCoreInfo.baseUrl.ifBlank { "http://192.168.1.10:8989" } })
    }
    var pairingCodeInput by remember { mutableStateOf("") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 34.dp, top = 22.dp),
        contentPadding = PaddingValues(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "header") {
            Column {
                Text(
                    text = "SERVER & LYDUTGANG",
                    color = AuraColors.TextSecondary,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (auraCoreInfo.connected) auraCoreInfo.serverName.ifBlank { "AuraCore" } else "AuraCore • Enheter",
                    color = AuraColors.TextPrimary,
                    fontSize = 44.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-1.1).sp,
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (auraCoreInfo.connected) AuraColors.StatusOnline else AuraColors.Accent)
                    )
                    Icon(
                        imageVector = if (auraCoreInfo.tlsPinned) Icons.Rounded.Lock else Icons.Rounded.Dns,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = buildString {
                            append(auraCoreInfo.statusMessage)
                            if (auraCoreInfo.connected && auraCoreInfo.tracksCount > 0) {
                                append("  •  ${auraCoreInfo.artistsCount} artister  •  ${auraCoreInfo.albumsCount} album  •  ${auraCoreInfo.tracksCount} låter")
                            }
                        },
                        color = AuraColors.TextSecondary,
                        fontSize = 13.5.sp,
                    )
                }
            }
        }

        // ---- 1. AuraCore Pairing & Library Sync ----
        item(key = "auracore_card") {
            val shape = RoundedCornerShape(10.dp)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .background(AuraColors.CardSurface)
                    .border(
                        1.dp,
                        if (auraCoreInfo.connected) AuraColors.AccentBorder else AuraColors.Hairline,
                        shape,
                    )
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
                            text = "AURACORE-BIBLIOTEK (TLS-PINNED HTTPS)",
                            color = AuraColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 0.9.sp,
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = if (auraCoreInfo.connected) {
                                "${auraCoreInfo.baseUrl}  ${if (auraCoreInfo.tlsPinned) "• Sertifikat-pin bekreftet" else ""}"
                            } else {
                                "Par med 6-sifret kode fra AuraCore for å strømme tapsfri FLAC"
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
                                onClick = onDiscoverCore,
                            )
                        } else {
                            SecondaryActionChip(
                                label = if (isBusyCore) "Synkroniserer…" else "Synkroniser",
                                onClick = onSyncCore,
                            )
                            SecondaryActionChip(
                                label = "Koble fra",
                                onClick = onUnpairCore,
                            )
                        }
                    }
                }

                if (!auraCoreInfo.connected) {
                    if (discoveredCoreServers.isNotEmpty()) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Funnet:", color = AuraColors.TextSecondary, fontSize = 12.sp)
                            discoveredCoreServers.forEach { srv ->
                                SecondaryActionChip(
                                    label = "${srv.serverName} (${srv.baseUrl.removePrefix("http://")})",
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
                            modifier = Modifier.weight(0.54f),
                        )
                        CompactField(
                            value = pairingCodeInput,
                            onValueChange = { pairingCodeInput = it.filter { ch -> ch.isDigit() }.take(6) },
                            placeholder = "6-sifret kode",
                            onFocusChanged = onTextInputFocusChanged,
                            modifier = Modifier.weight(0.24f),
                        )
                        AccentChipButton(
                            label = if (isBusyCore) "Kobler til…" else "Par & koble til",
                            onClick = { onPairCore(serverUrlInput, pairingCodeInput) },
                        )
                    }
                }

                if (!coreFeedback.isNullOrBlank()) {
                    Text(
                        text = coreFeedback,
                        color = AuraColors.AccentSoft,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        // ---- 2. Local Audio Playback (libVLC) ----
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
                Icon(
                    imageVector = Icons.Rounded.FolderOpen,
                    contentDescription = null,
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(22.dp),
                )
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
                            append(if (isVlcAvailable) "libVLC lydmotor klar" else "libVLC ikke funnet")
                            if (localTracksCount > 0) append("  •  $localTracksCount lokale spor lastet")
                        },
                        color = AuraColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
                AccentChipButton(
                    label = "Åpne lydfiler (Cmd+O)",
                    onClick = onOpenLocalFiles,
                )
            }
        }

        // ---- 3. SAS Verification Banner (when pairing with AuraBox TV) ----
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
                    SecondaryActionChip(label = "Avvis", onClick = { onConfirmSas(false) })
                    AccentChipButton(label = "Bekreft", onClick = { onConfirmSas(true) })
                }
            }
        }

        // ---- 4. Output Devices & Paired AuraPlay v2 Receivers ----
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
                        Text(
                            text = auraPlayStatus,
                            color = AuraColors.TextSecondary.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                        )
                    }
                }
                SecondaryActionChip(
                    label = "Søk etter AuraBox TV",
                    onClick = onScanAuraPlay,
                )
            }
        }

        itemsIndexed(devices, key = { _, d -> d.id }) { index, device ->
            OutputDeviceCard(
                device = device,
                onClick = { onSelectOutput(device.id) },
                modifier = Modifier
                    .then(if (index == 0) Modifier.focusRequester(contentFocusRequester) else Modifier)
                    .focusProperties {
                        if (index == 0) up = topCardsFocusRequester
                        if (index == devices.lastIndex) down = dockPlayFocusRequester
                        left = railFocusRequester
                    },
            )
        }

        // Unpaired discovered AuraBox TVs on LAN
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
                DiscoveredAuraPlayRow(
                    device = dev,
                    onPair = { onPairAuraPlay(dev, "") },
                )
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
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(8.dp)
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(38.dp)
            .clip(shape)
            .background(AuraColors.CardSurfaceSubtle)
            .border(1.dp, if (focused) AuraColors.Accent else AuraColors.Hairline, shape)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                color = AuraColors.TextSecondary.copy(alpha = 0.65f),
                fontSize = 13.sp,
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            textStyle = TextStyle(color = AuraColors.TextPrimary, fontSize = 13.sp),
            cursorBrush = SolidColor(AuraColors.Accent),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged {
                    focused = it.isFocused
                    onFocusChanged(it.isFocused)
                },
        )
    }
}

@Composable
private fun AccentChipButton(
    label: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(99.dp)
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(shape)
            .background(AuraColors.Accent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Color(0xFF14110E),
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun SecondaryActionChip(
    label: String,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Row(
        modifier = Modifier
            .height(34.dp)
            .clip(shape)
            .background(AuraColors.CardSurfaceSubtle)
            .border(1.dp, AuraColors.Hairline, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = AuraColors.TextSecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = AuraColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun DiscoveredAuraPlayRow(
    device: AuraPlayDevice,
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
        Icon(
            imageVector = Icons.Rounded.Tv,
            contentDescription = null,
            tint = AuraColors.Accent,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = device.name,
                color = AuraColors.TextPrimary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "${device.host}:${device.port}  •  AuraPlay v2 (${device.type})",
                color = AuraColors.TextSecondary,
                fontSize = 12.sp,
            )
        }
        AccentChipButton(label = "Par enhet", onClick = onPair)
    }
}

@Composable
private fun OutputDeviceCard(
    device: OutputDevice,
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
            .clip(shape)
            .background(if (isHovered || isFocused) AuraColors.CardSurfaceHover else AuraColors.CardSurface)
            .border(
                width = if (isFocused) 1.75.dp else 1.dp,
                color = when {
                    isFocused -> AuraColors.Accent
                    device.active -> AuraColors.AccentBorder
                    else -> AuraColors.Hairline
                },
                shape = shape,
            )
            .hoverable(interactionSource)
            .focusable(interactionSource = interactionSource)
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyDown &&
                    (event.key == Key.Enter || event.key == Key.DirectionCenter)
                ) {
                    onClick()
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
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
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Aktiv",
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(20.dp),
                )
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
