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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.audio.EqualizerState
import no.aura.amp.desktop.core.AURA_PROFILE_AVATAR_COUNT
import no.aura.amp.desktop.core.AuraSyncSnapshot
import no.aura.amp.desktop.core.PreferredAudioQuality
import no.aura.amp.desktop.core.UserProfile
import no.aura.amp.desktop.ui.components.AuraProfileAvatarImage
import no.aura.amp.desktop.ui.components.EqualizerPanel
import no.aura.amp.desktop.ui.components.auraTvFocusable
import no.aura.amp.desktop.theme.AuraColors

/**
 * User switcher + Profile & Settings screen:
 *  - Switch between profiles synced with AuraBox (`no/aura/box` + AuraCore `/api/v1/profiles`)
 *  - Choose from the 48 official AuraBox avatars or upload a custom photo
 *  - Configure Preferred Audio Quality (Lossless FLAC / 320 / 128 / Auto)
 *  - Configure Screensaver auto-idle timer, TV/Desktop layout, and trigger AuraSync
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    profiles: List<UserProfile>,
    activeProfile: UserProfile,
    syncSnapshot: AuraSyncSnapshot,
    isTvMode: Boolean,
    likedCount: Int,
    playlistCount: Int,
    followedCount: Int,
    onSwitchProfile: (String) -> Unit,
    onCreateProfile: (String, Int) -> Unit,
    onUpdateProfileName: (String) -> Unit,
    onSelectAvatar: (Int) -> Unit,
    onUploadCustomPhoto: () -> Unit,
    onClearCustomPhoto: () -> Unit,
    onDeleteProfile: (String) -> Unit,
    onSelectQuality: (PreferredAudioQuality) -> Unit,
    onSelectScreensaverIdle: (Int) -> Unit,
    equalizerState: EqualizerState = EqualizerState(),
    onToggleEqEnabled: (Boolean) -> Unit = {},
    onSelectEqPreset: (String) -> Unit = {},
    onSetEqPreamp: (Float) -> Unit = {},
    onSetEqBand: (Int, Float) -> Unit = { _, _ -> },
    onSaveEqPreset: (String) -> Unit = {},
    onDeleteEqPreset: (String) -> Unit = {},
    onResetEqFlat: () -> Unit = {},
    onToggleTvMode: () -> Unit,
    onSyncNow: () -> Unit,
    onLaunchScreensaver: () -> Unit,
    onOpenAbout: (highlightQualityInfo: Boolean) -> Unit = {},
    onOpenAuraCore: () -> Unit = {},
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    var editingName by remember(activeProfile.id, activeProfile.name) { mutableStateOf(activeProfile.name) }
    var newProfileName by remember { mutableStateOf("") }
    var showCreateBox by remember { mutableStateOf(false) }
    var showAllAvatars by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(
                start = if (isTvMode) 16.dp else 28.dp,
                end = if (isTvMode) 16.dp else 34.dp,
                top = if (isTvMode) 6.dp else 12.dp,
                bottom = if (isTvMode) 16.dp else 28.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(if (isTvMode) 12.dp else 20.dp),
    ) {
        // Header with active profile avatar + summary
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (isTvMode) 12.dp else 18.dp),
            ) {
                AuraProfileAvatarImage(
                    name = activeProfile.name,
                    avatarIndex = activeProfile.avatarIndex,
                    customPhotoBase64 = activeProfile.customPhotoBase64,
                    modifier = Modifier.size(if (isTvMode) 50.dp else 76.dp),
                    borderColor = AuraColors.Accent,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "BRUKERPROFIL • DELT MED AURABOX",
                        color = AuraColors.Accent,
                        fontSize = if (isTvMode) 9.5.sp else 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.2.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = activeProfile.name,
                        color = AuraColors.TextPrimary,
                        fontSize = if (isTvMode) 24.sp else 36.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = (-0.8).sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${activeProfile.preferredQuality.label}  •  $likedCount likte  •  $playlistCount spillelister  •  $followedCount fulgte",
                        color = AuraColors.TextSecondary,
                        fontSize = if (isTvMode) 10.5.sp else 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ProfileActionPill(
                    label = if (syncSnapshot.active) "Synkroniser nå" else "Koble AuraCore",
                    icon = Icons.Rounded.Sync,
                    highlighted = true,
                    isTvMode = isTvMode,
                    focusRequester = contentFocusRequester,
                    onClick = if (syncSnapshot.active) onSyncNow else onOpenAuraCore,
                )
                if (!isTvMode) {
                    ProfileActionPill(
                        label = "Skjermsparer",
                        icon = Icons.Rounded.Nightlight,
                        highlighted = false,
                        isTvMode = false,
                        onClick = onLaunchScreensaver,
                    )
                }
                ProfileActionPill(
                    label = "Om AuraAmp",
                    icon = Icons.Outlined.Info,
                    highlighted = false,
                    isTvMode = isTvMode,
                    onClick = { onOpenAbout(false) },
                )
            }
        }

        // Section 1: User Switcher
        ProfileGlassCard(
            title = "BYTT BRUKER",
            subtitle = "Profiler og profilbilder deles automatisk med AuraBox og AuraCore",
            trailing = {
                ProfileActionPill(
                    label = if (showCreateBox) "Lukk" else "Ny profil",
                    icon = Icons.Rounded.Add,
                    highlighted = false,
                    isTvMode = isTvMode,
                    onClick = { showCreateBox = !showCreateBox },
                )
            },
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                profiles.forEach { profile ->
                    val isCurrent = profile.id == activeProfile.id
                    Row(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = RoundedCornerShape(14.dp),
                                onClick = { onSwitchProfile(profile.id) },
                            )
                            .background(
                                if (isCurrent) AuraColors.Accent.copy(alpha = 0.18f)
                                else Color.White.copy(alpha = 0.05f),
                                RoundedCornerShape(14.dp),
                            )
                            .border(
                                width = if (isCurrent) 1.5.dp else 1.dp,
                                color = if (isCurrent) AuraColors.Accent else Color.White.copy(alpha = 0.10f),
                                shape = RoundedCornerShape(14.dp),
                            )
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        AuraProfileAvatarImage(
                            name = profile.name,
                            avatarIndex = profile.avatarIndex,
                            customPhotoBase64 = profile.customPhotoBase64,
                            modifier = Modifier.size(42.dp),
                            borderColor = if (isCurrent) AuraColors.Accent else Color.White.copy(alpha = 0.2f),
                        )
                        Column {
                            Text(
                                text = profile.name,
                                color = AuraColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = if (isCurrent) "Aktiv profil" else profile.preferredQuality.label,
                                color = if (isCurrent) AuraColors.Accent else AuraColors.TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                        if (isCurrent) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = "Aktiv",
                                tint = AuraColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        } else if (profile.id != "main" && !isTvMode) {
                            // Hide tiny mouse-only delete icon on TV so D-pad doesn't trap on it
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = "Slett profil",
                                tint = AuraColors.TextMuted,
                                modifier = Modifier
                                    .size(16.dp)
                                    .clickable { onDeleteProfile(profile.id) },
                            )
                        }
                    }
                }
            }

            if (showCreateBox) {
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = newProfileName,
                        onValueChange = { newProfileName = it },
                        singleLine = true,
                        placeholder = { Text("Navn på ny profil (f.eks. Stue, Gjester)", color = AuraColors.TextMuted) },
                        modifier = Modifier.weight(1f),
                        colors = profileFieldColors(),
                    )
                    ProfileActionPill(
                        label = "Opprett",
                        icon = Icons.Rounded.Check,
                        highlighted = true,
                        onClick = {
                            if (newProfileName.isNotBlank()) {
                                onCreateProfile(newProfileName.trim(), (profiles.size * 7) % AURA_PROFILE_AVATAR_COUNT)
                                newProfileName = ""
                                showCreateBox = false
                            }
                        },
                    )
                }
            }
        }

        // Section 2: Audio Quality & Playback Preferences
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ProfileGlassCard(
                title = "ØNSKET LYDKVALITET",
                subtitle = "Brukes for Eclipse/Deezer, AuraMusicEngine og AuraPlay",
                modifier = Modifier.weight(1.25f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PreferredAudioQuality.entries.forEach { quality ->
                        val selected = activeProfile.preferredQuality == quality
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .auraTvFocusable(
                                    isTvMode = isTvMode,
                                    shape = RoundedCornerShape(10.dp),
                                    focusScale = 1.015f,
                                    onClick = { onSelectQuality(quality) },
                                )
                                .background(
                                    if (selected) AuraColors.Accent.copy(alpha = 0.16f)
                                    else Color.White.copy(alpha = 0.04f),
                                    RoundedCornerShape(10.dp),
                                )
                                .border(
                                    1.dp,
                                    if (selected) AuraColors.Accent else Color.White.copy(alpha = 0.07f),
                                    RoundedCornerShape(10.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.GraphicEq,
                                    contentDescription = null,
                                    tint = if (selected) AuraColors.Accent else AuraColors.TextMuted,
                                    modifier = Modifier.size(18.dp),
                                )
                                Column {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = quality.label,
                                            color = AuraColors.TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        )
                                        if (quality == PreferredAudioQuality.LOSSLESS) {
                                            Text(
                                                text = "(ingen garanti)",
                                                color = AuraColors.TextMuted,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .size(20.dp)
                                                    .clip(CircleShape)
                                                    .background(Color.White.copy(alpha = 0.08f))
                                                    .clickable { onOpenAbout(true) },
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(
                                                    imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                                                    contentDescription = "Les mer om Lossless FLAC under Om AuraAmp",
                                                    tint = AuraColors.Accent,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = quality.detail,
                                        color = AuraColors.TextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "Valgt",
                                    tint = AuraColors.Accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            ProfileGlassCard(
                title = "AURASYNC • SKJERMSPARER • MODUS",
                subtitle = syncSnapshot.statusMessage,
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    // AuraSync status chip (click to pair AuraCore when in local mode, or sync now when active)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = RoundedCornerShape(10.dp),
                                onClick = if (syncSnapshot.active) onSyncNow else onOpenAuraCore,
                            )
                            .background(
                                if (syncSnapshot.active) Color(0xFF0E3B31).copy(alpha = 0.55f)
                                else Color.White.copy(alpha = 0.04f),
                                RoundedCornerShape(10.dp),
                            )
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (syncSnapshot.active) "AuraSync aktiv" else "Lokal modus — trykk for å koble til AuraCore",
                                color = if (syncSnapshot.active) Color(0xFF55E0B5) else AuraColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "Synkroniserer likte sanger, egne spillelister, fulgte artister og profilbilder.",
                                color = AuraColors.TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Synkroniser",
                            tint = AuraColors.Accent,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(onClick = onSyncNow),
                        )
                    }

                    // Screensaver auto-idle timer
                    Text(
                        text = "Automatisk skjermsparer ved inaktivitet",
                        color = AuraColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0 to "Av", 2 to "2 min", 5 to "5 min", 10 to "10 min").forEach { (mins, label) ->
                            val selected = activeProfile.screensaverIdleMinutes == mins
                            Box(
                                modifier = Modifier
                                    .auraTvFocusable(
                                        isTvMode = isTvMode,
                                        shape = RoundedCornerShape(20.dp),
                                        focusScale = 1.05f,
                                        focusTintAlpha = if (selected) 0f else 0.14f,
                                        focusBorderColor = if (selected) Color.White else AuraColors.Accent,
                                        onClick = { onSelectScreensaverIdle(mins) },
                                    )
                                    .background(if (selected) AuraColors.Accent else Color.White.copy(alpha = 0.07f), RoundedCornerShape(20.dp))
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = label,
                                    color = if (selected) Color.White else AuraColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    // TV / Desktop mode toggle
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color.White.copy(alpha = 0.04f))
                            .clickable(onClick = onToggleTvMode)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Tv,
                                contentDescription = null,
                                tint = if (isTvMode) AuraColors.Accent else AuraColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                            Column {
                                Text(
                                    text = if (isTvMode) "TV / Stue-visning (D-pad)" else "Desktop-visning (Mac)",
                                    color = AuraColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = "Klikk for å bytte skalering og fokusrammer",
                                    color = AuraColors.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        Text(
                            text = if (isTvMode) "TV" else "MAC",
                            color = AuraColors.Accent,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        // Section 2b: Built-in 10-band Equalizer & Custom Presets
        ProfileGlassCard(
            title = "EQUALIZER & LYDPROFILER",
            subtitle = "Juster 10-bånds EQ i sanntid med libVLC DSP, velg presets eller lagre dine egne med navn",
        ) {
            EqualizerPanel(
                state = equalizerState,
                onToggleEnabled = onToggleEqEnabled,
                onSelectPreset = onSelectEqPreset,
                onSetPreamp = onSetEqPreamp,
                onSetBand = onSetEqBand,
                onSaveCustomPreset = onSaveEqPreset,
                onDeleteCustomPreset = onDeleteEqPreset,
                onResetFlat = onResetEqFlat,
                compact = false,
            )
        }

        // Section 3: Profile Name + AuraBox Avatar Picker (48 shared avatars + custom JPEG photo)
        ProfileGlassCard(
            title = "REDIGER PROFIL OG AURABOX-AVATAR",
            subtitle = "Samme 48 avatarer som i AuraBox – valget lagres også til AuraBox på denne Mac-en",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileActionPill(
                        label = "Last opp bilde",
                        icon = Icons.Rounded.PhotoCamera,
                        highlighted = false,
                        onClick = onUploadCustomPhoto,
                    )
                    if (!activeProfile.customPhotoBase64.isNullOrBlank()) {
                        ProfileActionPill(
                            label = "Bruk avatar",
                            icon = Icons.Rounded.Delete,
                            highlighted = false,
                            onClick = onClearCustomPhoto,
                        )
                    }
                }
            },
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = editingName,
                    onValueChange = { editingName = it },
                    singleLine = true,
                    label = { Text("Profilnavn", color = AuraColors.TextSecondary) },
                    modifier = Modifier.weight(1f),
                    colors = profileFieldColors(),
                )
                ProfileActionPill(
                    label = "Lagre navn",
                    icon = Icons.Rounded.Check,
                    highlighted = true,
                    onClick = { onUpdateProfileName(editingName.trim()) },
                )
            }

            Spacer(Modifier.height(14.dp))

            val visibleCount = if (showAllAvatars) AURA_PROFILE_AVATAR_COUNT else 16
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for (index in 0 until visibleCount) {
                    val isSelected = activeProfile.customPhotoBase64.isNullOrBlank() && activeProfile.avatarIndex == index
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onSelectAvatar(index) }
                            .padding(2.dp),
                    ) {
                        AuraProfileAvatarImage(
                            name = "Avatar ${index + 1}",
                            avatarIndex = index,
                            customPhotoBase64 = null,
                            modifier = Modifier.size(50.dp),
                            borderColor = if (isSelected) AuraColors.Accent else Color.White.copy(alpha = 0.14f),
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = if (showAllAvatars) "Vis færre avatarer" else "Vis alle 48 AuraBox-avatarer →",
                color = AuraColors.Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { showAllAvatars = !showAllAvatars }
                    .padding(vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ProfileGlassCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(
                Brush.linearGradient(
                    listOf(
                        AuraColors.CardSurface.copy(alpha = 0.44f),
                        Color(0xFF141819).copy(alpha = 0.54f),
                    )
                )
            )
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
            .padding(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Text(
                    text = subtitle,
                    color = AuraColors.TextMuted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (trailing != null) {
                Spacer(Modifier.width(12.dp))
                trailing()
            }
        }
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun ProfileActionPill(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    highlighted: Boolean,
    onClick: () -> Unit,
    isTvMode: Boolean = false,
    focusRequester: FocusRequester? = null,
) {
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = Modifier
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = shape,
                focusRequester = focusRequester,
                focusScale = 1.07f,
                focusTintAlpha = if (highlighted) 0f else 0.18f,
                focusBorderColor = if (highlighted) Color.White else AuraColors.Accent,
                onClick = onClick,
            )
            .background(if (highlighted) AuraColors.Accent else Color.White.copy(alpha = 0.09f), shape)
            .padding(horizontal = if (isTvMode) 12.dp else 14.dp, vertical = if (isTvMode) 7.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(if (isTvMode) 14.dp else 16.dp),
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = if (isTvMode) 11.5.sp else 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun profileFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = AuraColors.TextPrimary,
    unfocusedTextColor = AuraColors.TextPrimary,
    focusedBorderColor = AuraColors.Accent,
    unfocusedBorderColor = Color.White.copy(alpha = 0.16f),
    cursorColor = AuraColors.Accent,
)
