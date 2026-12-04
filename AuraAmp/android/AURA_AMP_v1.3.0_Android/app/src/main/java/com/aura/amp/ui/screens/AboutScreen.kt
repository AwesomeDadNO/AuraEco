package com.aura.amp.ui.screens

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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.BuildConfig
import com.aura.amp.i18n.tr
import com.aura.amp.ui.theme.*

@Composable
fun AboutScreen(
    highlightAudioQuality: Boolean = false,
    onClose: () -> Unit,
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .auraBackground()
            .verticalScroll(scrollState)
            .padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 190.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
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
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "About ",
                    style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "AuraAmp",
                    style = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, color = AuraOrangeAccent)
                )
            }
        }

        // When opened from the (?) button on the quality selector, show the FLAC explanation first
        if (highlightAudioQuality) {
            LosslessFlacExplanationCard(highlighted = true)
            AppOverviewCard()
        } else {
            AppOverviewCard()
            LosslessFlacExplanationCard(highlighted = false)
        }
    }
}

@Composable
private fun AppOverviewCard() {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(AuraOrangeAccent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Info,
                        contentDescription = null,
                        tint = AuraOrangeAccent,
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column {
                    Text(
                        text = "AURA AMP",
                        style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Text(
                        text = "Versjon ${BuildConfig.VERSION_NAME} • Jetpack Compose Native",
                        style = TextStyle(fontSize = 12.sp, color = AuraOrangeAccent, fontWeight = FontWeight.SemiBold)
                    )
                }
            }
            Text(
                text = "AuraAmp er en moderne lyd- og musikkavspiller i AuraSystems-økosystemet, laget for sømløs avspilling fra dine egne medieservere, lokale lydfiler og tilkoblede kontoer — på mobil, desktop og TV.",
                style = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, color = AuraTextSecondary)
            )
        }
    }
}

@Composable
private fun LosslessFlacExplanationCard(highlighted: Boolean) {
    val borderColor = if (highlighted) AuraOrangeAccent else AuraBorderGlass
    val borderWidth = if (highlighted) 1.5.dp else 1.dp

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .border(borderWidth, borderColor, RoundedCornerShape(20.dp)),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = AuraCard)
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(
                    shape = RoundedCornerShape(99.dp),
                    color = AuraOrangeAccent.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = "LYDKVALITET • LOSSLESS FLAC",
                        color = AuraOrangeAccent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.8.sp,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Hvorfor vi ikke kan garantere full Lossless FLAC",
                    style = TextStyle(fontSize = 17.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                Text(
                    text = "Når du velger Lossless FLAC i kvalitetsvelgeren, vil AuraAmp alltid forsøke å hente og spille av den høyeste tilgjengelige tapsfrie lydstrømmen. Vi kan likevel ikke garantere ekte Lossless FLAC med mindre du selv oppfyller én av forutsetningene under:",
                    style = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, color = AuraTextSecondary)
                )
            }

            AboutQualityBullet(
                icon = Icons.Default.Storage,
                title = "1. Egne filer på lokal server eller enhet",
                body = "Dersom du selv besitter FLAC-filene på din egen lokale server (AuraCore / AuraMusic Engine, Plex, Emby eller Jellyfin) eller har importert dem lokalt på enheten, spiller AuraAmp av originalfilen direkte i full tapsfri kvalitet uten komprimering."
            )

            AboutQualityBullet(
                icon = Icons.Default.Verified,
                title = "2. Aktivt Deezer-abonnement med Lossless FLAC",
                body = "Ved strømming gjennom din tilkoblede Deezer-konto (ARL) ber AuraAmp eksplisitt om 16-bit / 44.1 kHz FLAC. Det er likevel abonnementet ditt hos Deezer — og tilgjengeligheten til hver enkelt låt — som avgjør hva som faktisk leveres. Hvis kontoen ikke har et abonnement som støtter Lossless FLAC (HiFi), eller et spor mangler FLAC-master, vil Deezer automatisk nedskalere til 320 kbps eller 128 kbps MP3."
            )

            AboutQualityBullet(
                icon = Icons.Default.GraphicEq,
                title = "3. Live-bekreftelse i spilleren",
                body = "Uten egen server eller aktiv Deezer-konto spilles kun korte forhåndsvisninger i komprimert kvalitet. For full åpenhet viser spilleren alltid det faktiske lydformatet som dekodes rett under artistnavnet (for eksempel FLAC • 16-bit • 44.1 kHz eller MP3 • 320 kbps), slik at du til enhver tid kan verifisere kvaliteten du hører på."
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(AuraSurfaceVariant)
                    .padding(12.dp)
            ) {
                Text(
                    text = "Merk: AuraAmp er en avspiller og klient for dine egne lydkilder og tilkoblede kontoer. Vi lagrer ikke musikk på vegne av tredjeparter og kan derfor ikke overstyre begrensninger fra eksterne strømmetjenester.",
                    style = TextStyle(fontSize = 12.sp, lineHeight = 17.sp, color = AuraTextSecondary)
                )
            }
        }
    }
}

@Composable
private fun AboutQualityBullet(
    icon: ImageVector,
    title: String,
    body: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(30.dp)
                .clip(CircleShape)
                .background(AuraPill)
                .border(1.dp, AuraBorderGlass, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = AuraOrangeAccent,
                modifier = Modifier.size(16.dp)
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
            )
            Text(
                text = body,
                style = TextStyle(fontSize = 12.5.sp, lineHeight = 18.sp, color = AuraTextSecondary)
            )
        }
    }
}
