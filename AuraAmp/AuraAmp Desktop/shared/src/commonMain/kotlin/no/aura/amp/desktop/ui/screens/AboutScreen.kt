package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.rounded.LocalCafe
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraAmpLogoBadge
import no.aura.amp.desktop.ui.components.auraTvFocusable

const val AURA_APP_VERSION = "1.0.0"
const val AURA_BUY_ME_A_COFFEE_URL = "https://buymeacoffee.com/aurasystems"

/**
 * About & Help screen (`RailSection.ABOUT`):
 *  - AuraAmp identity, version number, and platform stack
 *  - In-depth explanation of Lossless FLAC quality (highlighted when opened from the `?` badge on the quality picker)
 *  - Buy Me a Coffee support card opening the external browser
 *  - Concise help guides & keyboard shortcuts
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutScreen(
    highlightQualityInfo: Boolean = false,
    onOpenExternalUrl: (String) -> Unit,
    onBackToSettings: () -> Unit,
    isTvMode: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val scroll = rememberScrollState()

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 36.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // ---- Header ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                AuraAmpLogoBadge(size = 46.dp)
                Column {
                    Text(
                        text = "OM AURAAMP • AURASYSTEMS",
                        color = AuraColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "AuraAmp Desktop",
                            color = AuraColors.TextPrimary,
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Black,
                            letterSpacing = (-0.8).sp,
                        )
                        Box(
                            modifier = Modifier
                                .clip(RoundedCornerShape(99.dp))
                                .background(AuraColors.Accent.copy(alpha = 0.16f))
                                .border(1.dp, AuraColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(99.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = "v$AURA_APP_VERSION",
                                color = AuraColors.Accent,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    Text(
                        text = "Rammeløs Hi-Res musikkspiller for Desktop & TV • libVLC DSP • AuraCore • AuraPlay v2",
                        color = AuraColors.TextSecondary,
                        fontSize = 12.5.sp,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(20.dp),
                            focusRequester = contentFocusRequester,
                            focusTintAlpha = 0f,
                            focusBorderColor = Color.White,
                            onClick = { onOpenExternalUrl(AURA_BUY_ME_A_COFFEE_URL) },
                        )
                        .background(Color(0xFFFFDD00), RoundedCornerShape(20.dp))
                        .focusProperties {
                            if (topCardsFocusRequester != null) up = topCardsFocusRequester
                            if (railFocusRequester != null) left = railFocusRequester
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LocalCafe,
                        contentDescription = null,
                        tint = Color(0xFF1A1400),
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Buy Me a Coffee",
                        color = Color(0xFF1A1400),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = Color(0xFF1A1400),
                        modifier = Modifier.size(14.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(20.dp),
                            onClick = onBackToSettings,
                        )
                        .background(Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
                        .border(1.dp, AuraColors.Hairline, RoundedCornerShape(20.dp))
                        .focusProperties {
                            if (topCardsFocusRequester != null) up = topCardsFocusRequester
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Settings",
                        color = AuraColors.TextPrimary,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }

        // ---- Section 1: In-depth Lossless FLAC Quality Explanation ----
        val qualityShape = RoundedCornerShape(16.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(qualityShape)
                .background(
                    if (highlightQualityInfo) {
                        Brush.horizontalGradient(
                            colors = listOf(
                                Color(0xFF2D1E12).copy(alpha = 0.82f),
                                Color(0xFF1A1D20).copy(alpha = 0.78f),
                            )
                        )
                    } else {
                        Brush.horizontalGradient(
                            colors = listOf(
                                AuraColors.CardSurface.copy(alpha = 0.56f),
                                AuraColors.CardSurface.copy(alpha = 0.44f),
                            )
                        )
                    }
                )
                .border(
                    width = if (highlightQualityInfo) 1.5.dp else 1.dp,
                    color = if (highlightQualityInfo) AuraColors.Accent else Color.White.copy(alpha = 0.08f),
                    shape = qualityShape,
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                    contentDescription = null,
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(19.dp),
                )
                Text(
                    text = "LYDKVALITET — HVORFOR KAN VI IKKE GARANTERE LOSSLESS FLAC?",
                    color = AuraColors.Accent,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.1.sp,
                )
            }

            Text(
                text = "Valget «Lossless (FLAC)» i brukerinnstillingene ber alltid lydmotoren om å hente høyest mulig tapsfri lydkvalitet, men om du faktisk får ekte FLAC avhenger alltid av kilden sporet strømmes fra:",
                color = AuraColors.TextPrimary,
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                AboutBulletCard(
                    title = "1. Eget musikkbibliotek (AuraCore / Server / Lokalt)",
                    body = "Du får ekte, ukomprimert tapsfri lyd (16-bit eller 24-bit FLAC/WAV/ALAC) dersom du selv besitter og lagrer tapsfrie lydfiler på din egen AuraCore-server, Plex/Jellyfin/Emby-server eller lokalt på Mac-en. Er kildefilen MP3 eller AAC, spilles den i filens opprinnelige kvalitet.",
                    modifier = Modifier.weight(1f),
                )
                AboutBulletCard(
                    title = "2. Deezer via Eclipse (ARL)",
                    body = "Lossless FLAC over Deezer krever et aktivt Deezer-abonnement som støtter HiFi / Lossless FLAC. Har kontoen et abonnement uten HiFi — eller dersom en eldre utgivelse ikke finnes i FLAC hos Deezer — faller strømmen automatisk ned til høyeste tilgjengelige kvalitet (320 kbps eller 128 kbps MP3).",
                    modifier = Modifier.weight(1f),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.05f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Verified,
                    contentDescription = null,
                    tint = AuraColors.StatusOnline,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Tips: Bunnspilleren viser alltid faktisk dekodet format, samplingsfrekvens og bitrate direkte fra libVLC (f.eks. FLAC • 44.1 kHz eller MP3 • 320 kbps).",
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        // ---- Section 2: About AuraAmp & Support ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AboutCard(
                icon = Icons.Outlined.Info,
                title = "OM AURAAMP",
                modifier = Modifier.weight(1.25f),
            ) {
                Text(
                    text = "AuraAmp er bygget av AuraSystems som en rask, rammeløs og reklamefri musikkspiller for både skrivebord og stue-TV. Appen samler ditt eget tapsfrie bibliotek fra AuraCore / AuraMusicEngine, lokale filer, Plex, Jellyfin, Emby og Deezer/Eclipse i én ren flate.",
                    color = AuraColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AboutMetaChip("Versjon $AURA_APP_VERSION")
                    AboutMetaChip("libVLC 10-bånds DSP")
                    AboutMetaChip("AuraCore TLS-Pinned")
                    AboutMetaChip("AuraSync + AuraBox Profiler")
                    AboutMetaChip("AuraPlay v2 Casting")
                    AboutMetaChip("Spotify OAuth Import")
                }
            }

            AboutCard(
                icon = Icons.Rounded.LocalCafe,
                title = "STØTT UTVIKLINGEN",
                modifier = Modifier.weight(0.95f),
            ) {
                Text(
                    text = "Liker du AuraAmp og økosystemet rundt AuraCore og AuraBox? Du kan støtte videre utvikling, oppdateringer og kaffe til sene kvelder via Buy Me a Coffee.",
                    color = AuraColors.TextSecondary,
                    fontSize = 13.sp,
                    lineHeight = 20.sp,
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFFFFDD00).copy(alpha = 0.14f))
                        .border(1.dp, Color(0xFFFFDD00).copy(alpha = 0.45f), RoundedCornerShape(10.dp))
                        .clickable { onOpenExternalUrl(AURA_BUY_ME_A_COFFEE_URL) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LocalCafe,
                            contentDescription = null,
                            tint = Color(0xFFFFDD00),
                            modifier = Modifier.size(18.dp),
                        )
                        Column {
                            Text(
                                text = "Støtt via Buy Me a Coffee",
                                color = AuraColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = AURA_BUY_ME_A_COFFEE_URL.removePrefix("https://"),
                                color = Color(0xFFFFDD00),
                                fontSize = 11.5.sp,
                            )
                        }
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = null,
                        tint = Color(0xFFFFDD00),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // ---- Section 3: Help Guides & Shortcuts ----
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AboutCard(
                icon = Icons.Outlined.GraphicEq,
                title = "HJELPETEKSTER & KOM I GANG",
                modifier = Modifier.weight(1.35f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    HelpRow(
                        heading = "AuraCore & AuraMusicEngine",
                        text = "Åpne Kilder i venstremenyen (lydbølge-ikonet), trykk «Søk på LAN» eller skriv inn serveradressen og den 6-sifrede paringskoden. Alle spor og albumcovere strømmes trygt med TLS-pinning.",
                    )
                    HelpRow(
                        heading = "Deezer ARL (Eclipse)",
                        text = "Lim inn din Deezer ARL-token under Kilder for å spille sanger i full lengde i ønsket lydkvalitet. Uten ARL spilles 30-sekunders forhåndsvisninger.",
                    )
                    HelpRow(
                        heading = "Spotify Playlist Import",
                        text = "Gå til Spillelister og trykk «Koble til Spotify (OAuth)» i sidepanelet for å importere spillelister eller Likte låter. (Redirect URI: http://127.0.0.1:47139/callback)",
                    )
                    HelpRow(
                        heading = "Equalizer (10-bånds DSP) & Toppkort",
                        text = "Trykk på EQ-ikonet nederst til høyre i spilleren (eller under Brukerinnstillinger) for presets og egne navngitte lydprofiler. Trykk på tannhjul/widget-ikonet øverst til høyre for å tilpasse toppkortene.",
                    )
                    HelpRow(
                        heading = "Varsler for ny musikk & AuraPlay TV",
                        text = "Følg favorittartistene dine for å få automatiske varsler på bjelle-ikonet når nye album/singler slippes. Klikk «Spiller på» øverst for å sende køen direkte til AuraBox TV.",
                    )
                }
            }

            AboutCard(
                icon = Icons.Outlined.Keyboard,
                title = "HURTIGTASTER",
                modifier = Modifier.weight(0.85f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShortcutRow("Mellomrom", "Spill / Pause")
                    ShortcutRow("Cmd + K", "Hurtigsøk")
                    ShortcutRow("Cmd + O", "Åpne lokale lydfiler")
                    ShortcutRow("Cmd + ← / →", "Forrige / Neste spor")
                    ShortcutRow("Alt + ← / →", "Naviger tilbake / frem")
                    ShortcutRow("Cmd + T", "Bytt Desktop / TV-modus")
                    ShortcutRow("Cmd + Shift + S", "Skjermsparer-modus")
                    ShortcutRow("Esc", "Lukk popover / skjermsparer")
                }
            }
        }

        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun AboutCard(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(AuraColors.CardSurface.copy(alpha = 0.52f))
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .padding(18.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = AuraColors.Accent,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
            )
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun AboutBulletCard(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.24f))
            .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = title,
            color = AuraColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = body,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun AboutMetaChip(label: String) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(99.dp))
            .background(Color.White.copy(alpha = 0.06f))
            .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(99.dp))
            .padding(horizontal = 10.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = AuraColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
private fun HelpRow(heading: String, text: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = heading,
            color = AuraColors.TextPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text = text,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
            lineHeight = 17.5.sp,
        )
    }
}

@Composable
private fun ShortcutRow(keys: String, action: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(Color.White.copy(alpha = 0.04f))
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = action,
            color = AuraColors.TextSecondary,
            fontSize = 12.sp,
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(6.dp))
                .padding(horizontal = 8.dp, vertical = 3.dp),
        ) {
            Text(
                text = keys,
                color = AuraColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
