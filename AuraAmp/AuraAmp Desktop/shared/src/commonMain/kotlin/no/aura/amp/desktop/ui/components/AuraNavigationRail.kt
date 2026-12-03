package no.aura.amp.desktop.ui.components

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
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.QueueMusic
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.MicNone
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.model.RailSection
import no.aura.amp.desktop.theme.AuraColors

/**
 * Zone 4: Frameless left icon rail (68.dp wide).
 *
 * Top: AuraAmp brand emblem (#FF7A00) + user avatar directly below.
 * Middle: clean line icons without text labels (Søk, Album/Bibliotek, Spillelister, Sangtekst, Lyd/DAC).
 * TV logic: does not steal initial focus; entered only via pressing LEFT from the left edge of content/top bar.
 */
@Composable
fun AuraNavigationRail(
    activeSection: RailSection,
    onSelectSection: (RailSection) -> Unit,
    railFocusRequester: FocusRequester,
    contentFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    modifier: Modifier = Modifier,
) {
    val entries = remember {
        listOf(
            RailSection.SEARCH to Icons.Outlined.Search,
            RailSection.LIBRARY to Icons.Outlined.Album,
            RailSection.PLAYLISTS to Icons.AutoMirrored.Outlined.QueueMusic,
            RailSection.LYRICS to Icons.Outlined.MicNone,
            RailSection.AUDIO to Icons.Outlined.GraphicEq,
        )
    }

    Column(
        modifier = modifier
            .width(68.dp)
            .fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(22.dp))

        // Top: AuraAmp icon in #FF7A00
        AuraAmpLogoBadge(size = 34.dp)

        Spacer(Modifier.height(34.dp))

        // User avatar directly below
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(
                    Brush.linearGradient(
                        colors = listOf(Color(0xFF1F7A68), Color(0xFF0E3D34))
                    )
                )
                .border(1.5.dp, Color(0x38EEF3F5), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "A",
                color = AuraColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        Spacer(Modifier.height(26.dp))

        // Clean minimalist line icons (no text labels)
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            entries.forEachIndexed { index, (section, icon) ->
                val isSelected = section == activeSection
                RailIconItem(
                    icon = icon,
                    contentDescription = section.label,
                    isSelected = isSelected,
                    onClick = { onSelectSection(section) },
                    modifier = Modifier
                        .then(if (index == 0) Modifier.focusRequester(railFocusRequester) else Modifier)
                        .focusProperties {
                            right = contentFocusRequester
                            if (index == entries.lastIndex) {
                                down = dockPlayFocusRequester
                            }
                        },
                )
            }
        }
    }
}

@Composable
private fun RailIconItem(
    icon: ImageVector,
    contentDescription: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val isHovered by interactionSource.collectIsHoveredAsState()

    val tint = when {
        isFocused -> AuraColors.Accent
        isSelected -> AuraColors.Accent
        isHovered -> AuraColors.TextPrimary
        else -> AuraColors.TextSecondary.copy(alpha = 0.78f)
    }

    Box(
        modifier = modifier
            .width(68.dp)
            .height(42.dp)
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
        contentAlignment = Alignment.Center,
    ) {
        // Crisp #FF7A00 left-edge bar when active or TV-focused
        if (isSelected || isFocused) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(3.dp)
                    .height(if (isFocused) 24.dp else 18.dp)
                    .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp))
                    .background(AuraColors.Accent)
            )
        }

        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(
                    when {
                        isFocused -> AuraColors.AccentTint
                        isHovered -> Color(0x14FFFFFF)
                        else -> Color.Transparent
                    }
                )
                .then(
                    if (isFocused) Modifier.border(1.5.dp, AuraColors.Accent, RoundedCornerShape(10.dp))
                    else Modifier
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}
