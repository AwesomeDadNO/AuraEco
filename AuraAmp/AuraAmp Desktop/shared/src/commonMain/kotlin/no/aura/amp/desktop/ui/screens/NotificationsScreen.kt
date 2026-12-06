package no.aura.amp.desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.ArtistReleaseAlert
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Release Notification Center ("Varslingssenter"):
 * Surfaces new albums, EPs, and singles released by artists the user follows, with unread badges,
 * 1-click album open, artist jump, refresh, and mark-all-read.
 */
@Composable
fun NotificationsScreen(
    alerts: List<ArtistReleaseAlert>,
    isRefreshing: Boolean,
    followedCount: Int,
    onRefresh: () -> Unit,
    onMarkAllRead: () -> Unit,
    onOpenRelease: (ArtistReleaseAlert) -> Unit,
    onOpenArtist: (name: String, artistId: String) -> Unit,
    isTvMode: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val unreadCount = alerts.count { it.isUnread }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 28.dp, end = 34.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.NotificationsActive,
                        contentDescription = null,
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "${t("Notifications").uppercase()} · ${t("NEW RELEASES")}",
                        color = AuraColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.4.sp,
                    )
                }
                Text(
                    text = if (unreadCount > 0) "${t("New Releases")} ($unreadCount)" else t("New Music from Followed Artists"),
                    color = AuraColors.TextPrimary,
                    fontSize = 36.sp,
                    fontWeight = FontWeight.Black,
                    letterSpacing = (-1.1).sp,
                )
                Text(
                    text = t("Monitoring %s followed artists for new albums, EPs, and singles.", followedCount),
                    color = AuraColors.TextSecondary,
                    fontSize = 13.sp,
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                AlertActionButton(
                    label = if (isRefreshing) "${t("Loading")}…" else t("Refresh"),
                    icon = Icons.Rounded.Refresh,
                    highlighted = false,
                    onClick = onRefresh,
                    modifier = Modifier
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(18.dp),
                            focusRequester = if (alerts.isEmpty()) contentFocusRequester else null,
                            onClick = onRefresh,
                        )
                        .focusProperties {
                            if (topCardsFocusRequester != null) up = topCardsFocusRequester
                            if (railFocusRequester != null) left = railFocusRequester
                        },
                )
                if (unreadCount > 0) {
                    AlertActionButton(
                        label = t("Mark All Read"),
                        icon = Icons.Rounded.DoneAll,
                        highlighted = true,
                        onClick = onMarkAllRead,
                        modifier = Modifier.auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(18.dp),
                            focusTintAlpha = 0f,
                            focusBorderColor = Color.White,
                            onClick = onMarkAllRead,
                        ),
                    )
                }
            }
        }

        if (alerts.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AuraColors.CardSurface.copy(alpha = 0.44f))
                    .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
                    .padding(24.dp),
            ) {
                Text(
                    text = if (isRefreshing) {
                        "${t("Loading")}…"
                    } else {
                        t("No new releases yet. Follow artists to receive alerts here when they drop new music.")
                    },
                    color = AuraColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                alerts.forEachIndexed { idx, alert ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = RoundedCornerShape(12.dp),
                                focusRequester = if (idx == 0) contentFocusRequester else null,
                                focusScale = 1.015f,
                                onClick = { onOpenRelease(alert) },
                            )
                            .background(
                                if (alert.isUnread) AuraColors.CardSurface.copy(alpha = 0.62f)
                                else AuraColors.CardSurface.copy(alpha = 0.34f),
                                RoundedCornerShape(12.dp),
                            )
                            .border(
                                width = 1.dp,
                                color = if (alert.isUnread) AuraColors.AccentBorder else Color.White.copy(alpha = 0.07f),
                                shape = RoundedCornerShape(12.dp),
                            )
                            .focusProperties {
                                if (idx == 0 && topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (railFocusRequester != null) left = railFocusRequester
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (alert.isUnread) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(AuraColors.Accent)
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        AuraArtworkImage(
                            imageUrl = alert.coverUrl,
                            palette = alert.artwork,
                            contentDescription = alert.title,
                            modifier = Modifier.size(56.dp).clip(RoundedCornerShape(8.dp)),
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(if (alert.isUnread) AuraColors.AccentTint else Color.White.copy(alpha = 0.08f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text(
                                        text = alert.recordType.ifBlank { t("RELEASE") },
                                        color = if (alert.isUnread) AuraColors.Accent else AuraColors.TextSecondary,
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(
                                    text = alert.releaseDate,
                                    color = AuraColors.TextMuted,
                                    fontSize = 11.5.sp,
                                )
                            }
                            Text(
                                text = alert.title,
                                color = AuraColors.TextPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = alert.artistName,
                                color = AuraColors.TextSecondary,
                                fontSize = 12.5.sp,
                                modifier = Modifier.clickable { onOpenArtist(alert.artistName, alert.artistId) },
                            )
                        }

                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(20.dp))
                                .background(AuraColors.Accent)
                                .clickable { onOpenRelease(alert) }
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                            Text(t("Open"), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

fun ArtistReleaseAlert.toAlbumItem(): AlbumItem = AlbumItem(
    id = albumId,
    title = title,
    artist = artistName,
    year = releaseDate.take(4).ifBlank { "Nyhet" },
    format = recordType,
    artwork = artwork,
    coverUrl = coverUrl,
    artistId = artistId,
)

@Composable
private fun AlertActionButton(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    highlighted: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(22.dp))
            .background(if (highlighted) AuraColors.Accent else Color.White.copy(alpha = 0.08f))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (highlighted) Color.White else AuraColors.TextPrimary,
            modifier = Modifier.size(16.dp),
        )
        Text(
            text = label,
            color = if (highlighted) Color.White else AuraColors.TextPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
