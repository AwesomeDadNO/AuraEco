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
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.People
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
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.TrendingArtistItem
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.paletteForKey
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.auraTvFocusable
import no.aura.amp.desktop.theme.AuraColors

/**
 * Dedicated view for artists the user follows (synced via AuraSync), plus quick suggestions from Deezer Trending 5.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FollowingScreen(
    followedArtists: List<FollowedArtist>,
    trendingArtists: List<TrendingArtistItem>,
    onOpenArtist: (name: String, artistId: String) -> Unit,
    onToggleFollow: (FollowedArtist) -> Unit,
    isTvMode: Boolean = false,
    contentFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(start = 28.dp, end = 34.dp, top = 12.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.People,
                    contentDescription = null,
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "${t("FOLLOWED ARTISTS")} • AURASYNC",
                    color = AuraColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                )
            }
            Text(
                text = "${t("Following")} (${followedArtists.size})",
                color = AuraColors.TextPrimary,
                fontSize = 40.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = (-1.2).sp,
            )
            Text(
                text = t("Select an artist to open their page with new releases, popular tracks, and albums."),
                color = AuraColors.TextSecondary,
                fontSize = 13.sp,
            )
        }

        if (followedArtists.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AuraColors.CardSurface.copy(alpha = 0.42f))
                    .padding(24.dp),
            ) {
                Text(
                    text = t("You are not following any artists yet. Follow artists from Trending below or from any Artist page."),
                    color = AuraColors.TextSecondary,
                    fontSize = 14.sp,
                )
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                followedArtists.forEachIndexed { idx, artist ->
                    Column(
                        modifier = Modifier
                            .width(156.dp)
                            .auraTvFocusable(
                                isTvMode = isTvMode,
                                shape = RoundedCornerShape(16.dp),
                                focusRequester = if (idx == 0) contentFocusRequester else null,
                                onClick = { onOpenArtist(artist.name, artist.artistId) },
                            )
                            .background(AuraColors.CardSurface.copy(alpha = 0.42f), RoundedCornerShape(16.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(16.dp))
                            .focusProperties {
                                if (idx == 0 && topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (idx == 0 && railFocusRequester != null) left = railFocusRequester
                            }
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        AuraArtworkImage(
                            imageUrl = artist.imageUrl,
                            palette = paletteForKey(artist.name),
                            contentDescription = artist.name,
                            modifier = Modifier
                                .size(92.dp)
                                .clip(CircleShape)
                                .border(2.dp, AuraColors.Accent.copy(alpha = 0.7f), CircleShape),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = artist.name,
                            color = AuraColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(AuraColors.Accent.copy(alpha = 0.16f))
                                .clickable { onToggleFollow(artist) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = AuraColors.Accent,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = t("Following"),
                                color = AuraColors.Accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        // Suggestions from Deezer Trending 5
        val suggestions = trendingArtists.filter { tr ->
            followedArtists.none { it.name.equals(tr.name, ignoreCase = true) }
        }
        if (suggestions.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "${t("DISCOVER")} • TRENDING",
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.4.sp,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    suggestions.forEach { artist ->
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(14.dp))
                                .background(Color.White.copy(alpha = 0.05f))
                                .border(1.dp, Color.White.copy(alpha = 0.09f), RoundedCornerShape(14.dp))
                                .clickable { onOpenArtist(artist.name, artist.id) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            AuraArtworkImage(
                                imageUrl = artist.imageUrl,
                                palette = artist.artwork,
                                contentDescription = artist.name,
                                modifier = Modifier.size(44.dp).clip(CircleShape),
                            )
                            Column {
                                Text(
                                    text = artist.name,
                                    color = AuraColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = t(artist.subtitle),
                                    color = AuraColors.TextSecondary,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(AuraColors.Accent)
                                    .clickable {
                                        onToggleFollow(FollowedArtist(artist.name, artist.imageUrl, artist.id))
                                    }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Add,
                                    contentDescription = t("Follow"),
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = t("Follow"),
                                    color = Color.White,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
