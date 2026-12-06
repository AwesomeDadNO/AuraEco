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
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.ui.components.AuraProfileAvatarImage
import no.aura.amp.desktop.ui.components.EqualizerPanel
import no.aura.amp.desktop.ui.components.ScreensaverSelectionMode
import no.aura.amp.desktop.ui.components.ScreensaverWallpaper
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
    onSelectScreensaverMode: (String) -> Unit = {},
    onSelectScreensaverWallpaper: (String) -> Unit = {},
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
                        text = t("USER PROFILE • SHARED WITH AURABOX"),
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
                        text = "${activeProfile.preferredQuality.label}  •  $likedCount ${t("liked")}  •  $playlistCount ${t("playlists")}  •  $followedCount ${t("following")}",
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
                    label = if (syncSnapshot.active) no.aura.amp.desktop.i18n.t("Sync Now") else no.aura.amp.desktop.i18n.t("Pair AuraCore"),
                    icon = Icons.Rounded.Sync,
                    highlighted = true,
                    isTvMode = isTvMode,
                    focusRequester = contentFocusRequester,
                    onClick = if (syncSnapshot.active) onSyncNow else onOpenAuraCore,
                )
                if (!isTvMode) {
                    ProfileActionPill(
                        label = no.aura.amp.desktop.i18n.t("Screensaver"),
                        icon = Icons.Rounded.Nightlight,
                        highlighted = false,
                        isTvMode = false,
                        onClick = onLaunchScreensaver,
                    )
                }
                ProfileActionPill(
                    label = no.aura.amp.desktop.i18n.t("About AuraAmp"),
                    icon = Icons.Outlined.Info,
                    highlighted = false,
                    isTvMode = isTvMode,
                    onClick = { onOpenAbout(false) },
                )
            }
        }

        // Section 0: Synced Listening Stats (matching mobile)
        val totalMinutes = (activeProfile.totalPlaybackMs / 60_000L).coerceAtLeast(0L)
        val weekMinutes = (activeProfile.weekPlaybackMs / 60_000L).coerceAtLeast(0L)
        val totalFormatted = if (totalMinutes >= 60L) "${totalMinutes / 60L}h ${totalMinutes % 60L}m" else "$totalMinutes min"
        val weekFormatted = if (weekMinutes >= 60L) "${weekMinutes / 60L}h ${weekMinutes % 60L}m" else "$weekMinutes min"
        ProfileGlassCard(
            title = t("LISTENING STATS"),
            subtitle = t("Synced per profile across AuraAmp TV, Desktop, Mobile & AuraCore"),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ProfileStatTile(t("Total Played"), totalFormatted, highlighted = true)
                ProfileStatTile(t("This Week"), weekFormatted)
                ProfileStatTile(t("Tracks Played"), "${activeProfile.tracksPlayed}")
                ProfileStatTile(t("Playlists"), "$playlistCount")
                ProfileStatTile(t("Liked Songs"), "$likedCount")
                ProfileStatTile(t("Following"), "$followedCount")
            }
        }

        // Section 1: User Switcher
        ProfileGlassCard(
            title = t("Switch Profile").uppercase(),
            subtitle = t("Profiles and avatars sync automatically with AuraBox and AuraCore"),
            trailing = {
                ProfileActionPill(
                    label = if (showCreateBox) no.aura.amp.desktop.i18n.t("Close") else no.aura.amp.desktop.i18n.t("New Profile"),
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
                                text = if (isCurrent) t("Active profile") else profile.preferredQuality.label,
                                color = if (isCurrent) AuraColors.Accent else AuraColors.TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                        if (isCurrent) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = t("Active"),
                                tint = AuraColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        } else if (profile.id != "main" && !isTvMode) {
                            // Hide tiny mouse-only delete icon on TV so D-pad doesn't trap on it
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = t("Delete profile"),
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
                        placeholder = { Text(t("New profile name (e.g. Living Room, Guests)"), color = AuraColors.TextMuted) },
                        modifier = Modifier.weight(1f),
                        colors = profileFieldColors(),
                    )
                    ProfileActionPill(
                        label = t("Create"),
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
                title = t("PREFERRED AUDIO QUALITY"),
                subtitle = t("Used for Eclipse/Deezer, AuraMusicEngine, and AuraPlay"),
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
                                            text = t(quality.label),
                                            color = AuraColors.TextPrimary,
                                            fontSize = 13.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        )
                                        if (quality == PreferredAudioQuality.LOSSLESS) {
                                            Text(
                                                text = t("(best available)"),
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
                                                    contentDescription = t("About AuraAmp"),
                                                    tint = AuraColors.Accent,
                                                    modifier = Modifier.size(14.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        text = t(quality.detail),
                                        color = AuraColors.TextSecondary,
                                        fontSize = 11.sp,
                                    )
                                }
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = t("Selected"),
                                    tint = AuraColors.Accent,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }

            ProfileGlassCard(
                title = t("SCREENSAVER & MODE"),
                subtitle = t(syncSnapshot.statusMessage),
                modifier = Modifier.weight(1f),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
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
                                text = if (syncSnapshot.active) t("AuraSync active") else t("Local mode — tap to pair AuraCore"),
                                color = if (syncSnapshot.active) Color(0xFF55E0B5) else AuraColors.TextPrimary,
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = t("Syncs liked songs, playlists, followed artists, stats, and profile photos."),
                                color = AuraColors.TextSecondary,
                                fontSize = 11.sp,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = t("Sync Now"),
                            tint = AuraColors.Accent,
                            modifier = Modifier
                                .size(20.dp)
                                .clickable(onClick = onSyncNow),
                        )
                    }

                    // Screensaver selection mode
                    val currentMode = ScreensaverSelectionMode.fromId(activeProfile.screensaverMode)
                    Text(
                        text = t("Screensaver Mode"),
                        color = AuraColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            ScreensaverSelectionMode.RANDOM to t("Random"),
                            ScreensaverSelectionMode.SELECTED to t("Selected"),
                            ScreensaverSelectionMode.PHOTO_SLIDESHOW to "${t("Photo Slideshow")} (${t("Coming soon")})",
                        ).forEach { (mode, label) ->
                            val isPhoto = mode == ScreensaverSelectionMode.PHOTO_SLIDESHOW
                            val selected = currentMode == mode
                            Box(
                                modifier = Modifier
                                    .then(
                                        if (!isPhoto) {
                                            Modifier.auraTvFocusable(
                                                isTvMode = isTvMode,
                                                shape = RoundedCornerShape(20.dp),
                                                focusScale = 1.05f,
                                                focusTintAlpha = if (selected) 0f else 0.14f,
                                                focusBorderColor = if (selected) Color.White else AuraColors.Accent,
                                                onClick = { onSelectScreensaverMode(mode.id) },
                                            )
                                        } else Modifier
                                    )
                                    .background(
                                        when {
                                            selected -> AuraColors.Accent
                                            isPhoto -> Color.White.copy(alpha = 0.03f)
                                            else -> Color.White.copy(alpha = 0.07f)
                                        },
                                        RoundedCornerShape(20.dp),
                                    )
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text(
                                    text = label,
                                    color = when {
                                        selected -> Color.White
                                        isPhoto -> AuraColors.TextMuted
                                        else -> AuraColors.TextPrimary
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    if (currentMode == ScreensaverSelectionMode.SELECTED) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ScreensaverWallpaper.entries.forEach { wp ->
                                val wpSelected = activeProfile.selectedScreensaverId == wp.id
                                Box(
                                    modifier = Modifier
                                        .auraTvFocusable(
                                            isTvMode = isTvMode,
                                            shape = RoundedCornerShape(14.dp),
                                            onClick = { onSelectScreensaverWallpaper(wp.id) },
                                        )
                                        .background(
                                            if (wpSelected) AuraColors.Accent.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.05f),
                                            RoundedCornerShape(14.dp),
                                        )
                                        .border(
                                            1.dp,
                                            if (wpSelected) AuraColors.Accent else Color.White.copy(alpha = 0.08f),
                                            RoundedCornerShape(14.dp),
                                        )
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    Text(
                                        text = t(wp.label),
                                        color = if (wpSelected) AuraColors.Accent else AuraColors.TextPrimary,
                                        fontSize = 11.sp,
                                        fontWeight = if (wpSelected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                    }

                    // Screensaver startup options: Manual (0), 1 min, 3 min, 5 min
                    Text(
                        text = t("Screensaver Startup"),
                        color = AuraColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            0 to t("Manual"),
                            1 to t("After 1 min"),
                            3 to t("After 3 min"),
                            5 to t("After 5 min"),
                        ).forEach { (mins, label) ->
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
                                    text = if (isTvMode) t("TV / Living Room Mode (D-pad)") else t("Desktop Mode"),
                                    color = AuraColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = t("Click to toggle layout scale and focus rings"),
                                    color = AuraColors.TextSecondary,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                        Text(
                            text = if (isTvMode) "TV" else "DESKTOP",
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
            title = t("EQUALIZER & SOUND PROFILES"),
            subtitle = t("Adjust 10-band real-time DSP EQ, choose presets, or save your own"),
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
            title = t("EDIT PROFILE & AURABOX AVATAR"),
            subtitle = t("Shared 48 avatars across AuraBox and AuraAmp"),
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ProfileActionPill(
                        label = t("Upload Photo"),
                        icon = Icons.Rounded.PhotoCamera,
                        highlighted = false,
                        onClick = onUploadCustomPhoto,
                    )
                    if (!activeProfile.customPhotoBase64.isNullOrBlank()) {
                        ProfileActionPill(
                            label = t("Use Avatar"),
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
                    label = { Text(t("Profile Name"), color = AuraColors.TextSecondary) },
                    modifier = Modifier.weight(1f),
                    colors = profileFieldColors(),
                )
                ProfileActionPill(
                    label = t("Save Name"),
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
                text = if (showAllAvatars) t("Show fewer avatars") else t("Show all 48 AuraBox avatars"),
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
private fun ProfileStatTile(
    label: String,
    value: String,
    highlighted: Boolean = false,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (highlighted) AuraColors.Accent.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.05f))
            .border(1.dp, if (highlighted) AuraColors.Accent else Color.White.copy(alpha = 0.10f), RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = value,
            color = if (highlighted) AuraColors.Accent else Color.White,
            fontSize = 20.sp,
            fontWeight = FontWeight.Black,
        )
        Text(
            text = label,
            color = AuraColors.TextSecondary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
        )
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
