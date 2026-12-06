package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.MusicVideo
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PeopleOutline
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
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
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.UserProfile
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.theme.AuraColors

/**
 * Zone 4: Frameless left icon rail.
 *
 * - **Desktop**: 68.dp wide vertical line-icon rail.
 * - **TV Mode (1280x720dp)**: Slim 50.dp rail without focus where ALL icons fit cleanly without clipping;
 *   expands smoothly to 192.dp with Norwegian labels when D-pad enters the rail, and collapses immediately upon RIGHT or selection.
 */
@Composable
fun AuraNavigationRail(
    activeSection: RailSection,
    activeProfile: UserProfile,
    onSelectSection: (RailSection) -> Unit,
    railFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    isTvMode: Boolean = false,
    hasMusicVideos: Boolean = false,
    unreadNotificationsCount: Int = 0,
    isScreensaverActive: Boolean = false,
    onToggleScreensaver: () -> Unit = {},
    onExpandedChanged: (Boolean) -> Unit = {},
    forceExpandedForPreview: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var railHasFocus by remember { mutableStateOf(false) }
    val isExpanded = false
    val railWidth = if (isTvMode) 50.dp else 68.dp

    val entries = remember(hasMusicVideos) {
        buildList {
            add(RailSection.HOME to Icons.Outlined.Home)
            add(RailSection.BROWSE to Icons.Outlined.GridView)
            add(RailSection.SEARCH to Icons.Outlined.Search)
            add(RailSection.FOLLOWING to Icons.Outlined.PeopleOutline)
            add(RailSection.NOTIFICATIONS to Icons.Outlined.Notifications)
            add(RailSection.PLAYLISTS to Icons.AutoMirrored.Outlined.QueueMusic)
            if (hasMusicVideos) {
                add(RailSection.MUSIC_VIDEOS to Icons.Outlined.MusicVideo)
            }
            add(RailSection.LYRICS to Icons.Outlined.MicNone)
            add(RailSection.AUDIO to Icons.Outlined.Settings)
        }
    }

    Column(
        modifier = modifier
            .width(railWidth)
            .fillMaxHeight()
            .onFocusChanged { state ->
                if (railHasFocus != state.hasFocus) {
                    railHasFocus = state.hasFocus
                    onExpandedChanged(state.hasFocus)
                }
            }
            .then(
                if (isExpanded) {
                    Modifier
                        .clip(RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp))
                        .background(Color(0xF6111615))
                        .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(topEnd = 14.dp, bottomEnd = 14.dp))
                } else {
                    Modifier
                }
            )
            .padding(vertical = if (isTvMode) 8.dp else 0.dp),
        horizontalAlignment = if (isExpanded) Alignment.Start else Alignment.CenterHorizontally,
    ) {
        if (!isTvMode) {
            Spacer(Modifier.height(22.dp))
        }

        // Top: Background-free AuraAmp soundbars (#FF7A00) (decorative on TV so it doesn't add an extra focus stop)
        Row(
            modifier = Modifier
                .then(if (isExpanded) Modifier.fillMaxWidth().padding(horizontal = 14.dp) else Modifier)
                .then(if (!isTvMode) Modifier.clickable { onSelectSection(RailSection.HOME) } else Modifier),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            AuraAmpLogoBadge(size = if (isTvMode) 26.dp else 34.dp)
            if (isExpanded) {
                Text(
                    text = "AuraAmp",
                    color = AuraColors.TextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Black,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Spacer(Modifier.height(if (isTvMode) 10.dp else 18.dp))

        // Scrollable navigation body (on 1280x720dp TV everything fits comfortably without scrolling!)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = if (isExpanded) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (isTvMode) 3.dp else 6.dp),
        ) {
            RailProfileItem(
                profile = activeProfile,
                isSelected = activeSection == RailSection.PROFILE,
                isTvMode = isTvMode,
                isExpanded = isExpanded,
                onClick = { onSelectSection(RailSection.PROFILE) },
                modifier = Modifier.focusProperties { right = contentFocusRequester },
            )

            Spacer(Modifier.height(if (isTvMode) 4.dp else 8.dp))

            entries.forEachIndexed { index, (section, icon) ->
                val isSelected = section == activeSection
                val localizedLabel = when (section) {
                    RailSection.HOME -> no.aura.amp.desktop.i18n.t("Home")
                    RailSection.BROWSE -> no.aura.amp.desktop.i18n.t("Browse")
                    RailSection.SEARCH -> no.aura.amp.desktop.i18n.t("Search")
                    RailSection.FOLLOWING -> no.aura.amp.desktop.i18n.t("Following")
                    RailSection.NOTIFICATIONS -> no.aura.amp.desktop.i18n.t("Notifications")
                    RailSection.PLAYLISTS -> no.aura.amp.desktop.i18n.t("Playlists")
                    RailSection.MUSIC_VIDEOS -> no.aura.amp.desktop.i18n.t("Music Videos")
                    RailSection.LYRICS -> no.aura.amp.desktop.i18n.t("Lyrics")
                    RailSection.AUDIO -> no.aura.amp.desktop.i18n.t("Settings")
                    RailSection.PROFILE -> no.aura.amp.desktop.i18n.t("Profile")
                    RailSection.ABOUT -> no.aura.amp.desktop.i18n.t("About AuraAmp")
                    else -> section.label
                }
                RailIconItem(
                    icon = icon,
                    label = localizedLabel,
                    isSelected = isSelected,
                    isTvMode = isTvMode,
                    isExpanded = isExpanded,
                    badgeDot = section == RailSection.NOTIFICATIONS && unreadNotificationsCount > 0,
                    onClick = { onSelectSection(section) },
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(railFocusRequester) else Modifier)
                        .focusProperties {
                            right = contentFocusRequester
                        },
                )
            }

            Spacer(Modifier.weight(1f, fill = true))

            RailIconItem(
                icon = Icons.Outlined.Info,
                label = no.aura.amp.desktop.i18n.t("About AuraAmp"),
                isSelected = activeSection == RailSection.ABOUT,
                isTvMode = isTvMode,
                isExpanded = isExpanded,
                onClick = { onSelectSection(RailSection.ABOUT) },
                modifier = Modifier.focusProperties {
                    right = contentFocusRequester
                },
            )

            RailIconItem(
                icon = Icons.Outlined.Bedtime,
                label = no.aura.amp.desktop.i18n.t("Screensaver"),
                isSelected = isScreensaverActive,
                isTvMode = isTvMode,
                isExpanded = isExpanded,
                onClick = onToggleScreensaver,
                modifier = Modifier.focusProperties {
                    right = contentFocusRequester
                    down = dockPlayFocusRequester
                },
            )
            Spacer(Modifier.height(if (isTvMode) 4.dp else 12.dp))
        }
    }
}

@Composable
private fun RailProfileItem(
    profile: UserProfile,
    isSelected: Boolean,
    isTvMode: Boolean,
    isExpanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isTvMode && isFocused) 1.03f else 1f,
        animationSpec = tween(110),
    )
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = modifier
            .then(if (isExpanded) Modifier.fillMaxWidth().padding(horizontal = 8.dp) else Modifier.size(if (isTvMode) 38.dp else 44.dp))
            .height(if (isTvMode) 36.dp else 42.dp)
            .scale(scale)
            .clip(shape)
            .background(if (isFocused) AuraColors.Accent.copy(alpha = 0.14f) else Color.Transparent)
            .then(if (isFocused) Modifier.border(2.dp, AuraColors.Accent, shape) else Modifier)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick)
            .padding(horizontal = if (isExpanded) 8.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = if (isExpanded) Arrangement.spacedBy(10.dp) else Arrangement.Center,
    ) {
        AuraProfileAvatarImage(
            name = profile.name,
            avatarIndex = profile.avatarIndex,
            customPhotoBase64 = profile.customPhotoBase64,
            modifier = Modifier.size(if (isTvMode) 26.dp else 34.dp),
            borderColor = if (isSelected || isFocused) AuraColors.Accent else Color(0x44EEF3F5),
        )
        if (isExpanded) {
            Text(
                text = profile.name,
                color = if (isFocused || isSelected) AuraColors.TextPrimary else AuraColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = if (isFocused || isSelected) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun RailIconItem(
    icon: ImageVector,
    label: String,
    isSelected: Boolean,
    isTvMode: Boolean,
    isExpanded: Boolean,
    badgeDot: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()
    val scale by animateFloatAsState(
        targetValue = if (isTvMode && isFocused) 1.03f else 1f,
        animationSpec = tween(110),
    )

    val tint = when {
        isFocused -> AuraColors.Accent
        isSelected -> AuraColors.Accent
        isHovered -> AuraColors.TextPrimary
        else -> AuraColors.TextSecondary.copy(alpha = 0.78f)
    }

    val itemShape = RoundedCornerShape(10.dp)
    Box(
        modifier = modifier
            .then(if (isExpanded) Modifier.fillMaxWidth().padding(horizontal = 8.dp) else Modifier.fillMaxWidth())
            .height(if (isTvMode) 34.dp else 40.dp)
            .scale(scale)
            .hoverable(interactionSource)
            .clickable(interactionSource = interactionSource, indication = null, onClick = onClick),
        contentAlignment = if (isExpanded) Alignment.CenterStart else Alignment.Center,
    ) {
        if (isSelected && !isExpanded) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(3.dp)
                    .height(16.dp)
                    .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                    .background(AuraColors.Accent),
            )
        }

        Row(
            modifier = Modifier
                .then(if (isExpanded) Modifier.fillMaxWidth() else Modifier.size(if (isTvMode) 32.dp else 38.dp))
                .height(if (isTvMode) 32.dp else 38.dp)
                .clip(itemShape)
                .background(
                    when {
                        isFocused -> AuraColors.Accent.copy(alpha = 0.14f)
                        isExpanded && isSelected -> Color.White.copy(alpha = 0.06f)
                        isHovered -> Color(0x14FFFFFF)
                        else -> Color.Transparent
                    }
                )
                .then(
                    if (isFocused) Modifier.border(2.dp, AuraColors.Accent, itemShape)
                    else Modifier
                )
                .padding(horizontal = if (isExpanded) 10.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (isExpanded) Arrangement.spacedBy(12.dp) else Arrangement.Center,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tint,
                    modifier = Modifier.size(if (isTvMode) 18.dp else 21.dp),
                )
                if (badgeDot) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(AuraColors.Accent),
                    )
                }
            }
            if (isExpanded) {
                Text(
                    text = label,
                    color = if (isFocused || isSelected) AuraColors.TextPrimary else AuraColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = if (isFocused || isSelected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
