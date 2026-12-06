package no.aura.amp.desktop.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.People
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.DropdownMenu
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.core.FollowedArtist
import no.aura.amp.desktop.core.TrendingArtistItem
import no.aura.amp.desktop.core.UserPlaylist
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.AuraDesktopState
import no.aura.amp.desktop.model.DemoCatalog
import no.aura.amp.desktop.model.HomeRightPane
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.EqualizerBars
import no.aura.amp.desktop.ui.components.auraTrackContextTrigger
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Calm, editorial Home canvas where the left full-bleed Hero & Trending 5 stay rock-solid while
 * the right pane switches cleanly between:
 *  - [HomeRightPane.OVERVIEW]: Trending nå + Nytt fra de du følger (personal releases)
 *  - [HomeRightPane.QUEUE]: Interactive Queue (reorder ↑/↓, Spill neste, remove, shuffle)
 *  - [HomeRightPane.FAVORITES]: Pinned playlist (Mine favoritter or any pinned custom playlist)
 *  - [HomeRightPane.CHARTS]: Toppliste · Norge with Låter / Album switcher
 */
@Composable
fun HomeTrendingScreen(
    state: AuraDesktopState,
    trendingArtists: List<TrendingArtistItem>,
    activeHeroIndex: Int,
    followedArtists: List<FollowedArtist>,
    userPlaylists: List<UserPlaylist>,
    likedTracks: List<TrackItem>,
    onSelectHeroIndex: (Int) -> Unit,
    onSelectRightPane: (HomeRightPane) -> Unit,
    onPinFavoritesSource: (id: String, title: String) -> Unit,
    onMoveQueueItem: (from: Int, to: Int) -> Unit,
    onPlayNextInQueue: (index: Int) -> Unit,
    onRemoveQueueItem: (index: Int) -> Unit,
    onToggleShuffle: () -> Unit,
    onTogglePlay: () -> Unit,
    onOpenArtist: (name: String, artistId: String) -> Unit,
    onToggleFollowArtist: (FollowedArtist) -> Unit,
    onOpenFollowingView: () -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenAlbum: (AlbumItem) -> Unit,
    contentFocusRequester: FocusRequester? = null,
    topCardsFocusRequester: FocusRequester? = null,
    dockPlayFocusRequester: FocusRequester? = null,
    railFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val tv = state.isTvMode
    val safeHeroes = trendingArtists.ifEmpty { defaultFallbackTrendingArtists() }
    val heroIndex = activeHeroIndex.coerceIn(0, safeHeroes.lastIndex)
    val hero = safeHeroes[heroIndex]
    val isFollowingHero = followedArtists.any { it.name.equals(hero.name, ignoreCase = true) }
    val trendingList = state.trendingTracks.ifEmpty { state.chartsTracks }
    val showNowPlayingHero = state.homeRightPane == HomeRightPane.QUEUE || state.homeRightPane == HomeRightPane.FAVORITES
    val nowTrack = state.currentTrack
    val nowArtistPrimary = nowTrack.artist.substringBefore(",").trim().ifBlank { nowTrack.artist }
    val isFollowingNowArtist = followedArtists.any { it.name.equals(nowArtistPrimary, ignoreCase = true) }

    Row(
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = if (tv) 10.dp else 18.dp,
                end = if (tv) 10.dp else 34.dp,
                bottom = if (tv) 6.dp else 14.dp,
            ),
    ) {
        // LEFT COLUMN: Shows the currently playing artist when viewing Queue or Pinned Favorites,
        // otherwise shows the rotating Trending 5 full-bleed Hero.
        Column(
            modifier = Modifier
                .weight(1.06f)
                .fillMaxHeight()
                .padding(
                    start = if (tv) 8.dp else 18.dp,
                    end = if (tv) 14.dp else 28.dp,
                    bottom = if (tv) 4.dp else 8.dp,
                ),
            verticalArrangement = Arrangement.Bottom,
        ) {
            Spacer(Modifier.weight(1f))

            if (showNowPlayingHero) {
                AnimatedContent(
                    targetState = nowTrack,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                ) { playing ->
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(AuraColors.Accent)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = if (state.isPlaying) t("Now Playing").uppercase() else t("Paused").uppercase(),
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.8.sp,
                                )
                            }
                            val specHint = state.activeAudioFormatLabel.ifBlank { playing.qualityLabel }
                            if (specHint.isNotBlank()) {
                                Text(
                                    text = specHint,
                                    color = AuraColors.TextPrimary.copy(alpha = 0.78f),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        Text(
                            text = playing.artist.ifBlank { t("Unknown Artist") },
                            color = AuraColors.TextPrimary,
                            fontSize = if (tv) 32.sp else 44.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = if (tv) 34.sp else 46.sp,
                            letterSpacing = (-1.1).sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )

                        Spacer(Modifier.height(12.dp))

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color.Black.copy(alpha = 0.34f))
                                .border(1.dp, Color.White.copy(alpha = 0.12f), RoundedCornerShape(10.dp))
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            AuraArtworkImage(
                                imageUrl = playing.coverUrl,
                                palette = playing.artwork,
                                contentDescription = playing.title,
                                modifier = Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)),
                            )
                            Column(modifier = Modifier.weight(1f, fill = false)) {
                                Text(
                                    text = playing.title,
                                    color = AuraColors.TextPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (playing.album.isNotBlank()) {
                                    Text(
                                        text = playing.album,
                                        color = AuraColors.TextSecondary,
                                        fontSize = 12.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (state.isPlaying) {
                                EqualizerBars(isPlaying = true, color = AuraColors.Accent)
                            }
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(22.dp),
                                focusRequester = contentFocusRequester,
                                onClick = onTogglePlay,
                            )
                            .background(AuraColors.Accent, RoundedCornerShape(22.dp))
                            .focusProperties {
                                if (topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (railFocusRequester != null) left = railFocusRequester
                                if (dockPlayFocusRequester != null) down = dockPlayFocusRequester
                            }
                            .padding(horizontal = if (tv) 14.dp else 16.dp, vertical = if (tv) 7.dp else 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) t("Pause") else t("Play"),
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = if (state.isPlaying) t("Pause") else t("Play"),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(22.dp),
                                onClick = { onOpenArtist(nowArtistPrimary, "") },
                            )
                            .background(Color.Black.copy(alpha = 0.36f), RoundedCornerShape(22.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp))
                            .focusProperties {
                                if (topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (dockPlayFocusRequester != null) down = dockPlayFocusRequester
                            }
                            .padding(horizontal = if (tv) 12.dp else 14.dp, vertical = if (tv) 7.dp else 9.dp),
                    ) {
                        Text(
                            text = t("View Artist"),
                            color = AuraColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(22.dp))
                            .background(
                                if (isFollowingNowArtist) AuraColors.Accent.copy(alpha = 0.22f)
                                else Color.Black.copy(alpha = 0.30f)
                            )
                            .border(
                                1.dp,
                                if (isFollowingNowArtist) AuraColors.Accent else Color.White.copy(alpha = 0.16f),
                                RoundedCornerShape(22.dp),
                            )
                            .clickable {
                                onToggleFollowArtist(
                                    FollowedArtist(
                                        name = nowArtistPrimary,
                                        imageUrl = state.playingArtistImageUrl.ifBlank { nowTrack.coverUrl },
                                    )
                                )
                            }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isFollowingNowArtist) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = AuraColors.Accent,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                        Text(
                            text = if (isFollowingNowArtist) t("Following") else "+ ${t("Follow")}",
                            color = if (isFollowingNowArtist) AuraColors.Accent else AuraColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Spacer(Modifier.height(18.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = if (state.homeRightPane == HomeRightPane.QUEUE) {
                            "${t("Source").uppercase()}: ${state.activeSourceTitle.uppercase()}"
                        } else {
                            "${t("Pinned Playlist").uppercase()}: ${t(state.pinnedFavoritesTitle).uppercase()}"
                        },
                        color = AuraColors.TextSecondary,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                AnimatedContent(
                    targetState = hero,
                    transitionSpec = { fadeIn() togetherWith fadeOut() },
                ) { currentHero ->
                    Column {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(AuraColors.Accent)
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "#${heroIndex + 1} ${t("TRENDING ARTISTS")}",
                                    color = Color.White,
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.8.sp,
                                )
                            }
                            val trackHint = currentHero.featuredTrack?.title.orEmpty()
                            if (trackHint.isNotBlank()) {
                                Text(
                                    text = trackHint,
                                    color = AuraColors.TextPrimary.copy(alpha = 0.78f),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        Spacer(Modifier.height(6.dp))

                        Text(
                            text = currentHero.name,
                            color = AuraColors.TextPrimary,
                            fontSize = if (tv) 42.sp else 48.sp,
                            fontWeight = FontWeight.Black,
                            lineHeight = if (tv) 44.sp else 50.sp,
                            letterSpacing = (-1.2).sp,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                Spacer(Modifier.height(if (tv) 12.dp else 14.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(22.dp),
                                focusRequester = contentFocusRequester,
                                focusTintAlpha = 0f,
                                focusBorderColor = Color.White,
                                onClick = {
                                    val firstTrack = hero.featuredTrack
                                        ?: trendingList.firstOrNull { it.artist.contains(hero.name, ignoreCase = true) }
                                        ?: trendingList.firstOrNull()
                                    if (firstTrack != null) {
                                        onPlayTrack(firstTrack, listOfNotNull(hero.featuredTrack) + trendingList)
                                    } else {
                                        onOpenArtist(hero.name, hero.id)
                                    }
                                },
                            )
                            .background(AuraColors.Accent, RoundedCornerShape(22.dp))
                            .focusProperties {
                                if (topCardsFocusRequester != null) up = topCardsFocusRequester
                                if (railFocusRequester != null) left = railFocusRequester
                            }
                            .padding(horizontal = if (tv) 15.dp else 16.dp, vertical = if (tv) 8.dp else 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = t("Play"),
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = t("Play"),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Box(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(22.dp),
                                onClick = { onOpenArtist(hero.name, hero.id) },
                            )
                            .background(Color.Black.copy(alpha = 0.36f), RoundedCornerShape(22.dp))
                            .border(1.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(22.dp))
                            .focusProperties {
                                if (topCardsFocusRequester != null) up = topCardsFocusRequester
                            }
                            .padding(horizontal = if (tv) 12.dp else 14.dp, vertical = if (tv) 7.dp else 9.dp),
                    ) {
                        Text(
                            text = t("Artist"),
                            color = AuraColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Row(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(22.dp),
                                onClick = {
                                    onToggleFollowArtist(FollowedArtist(hero.name, hero.imageUrl, hero.id))
                                },
                            )
                            .background(
                                if (isFollowingHero) AuraColors.Accent.copy(alpha = 0.22f)
                                else Color.Black.copy(alpha = 0.30f),
                                RoundedCornerShape(22.dp),
                            )
                            .border(
                                1.dp,
                                if (isFollowingHero) AuraColors.Accent else Color.White.copy(alpha = 0.16f),
                                RoundedCornerShape(22.dp),
                            )
                            .focusProperties {
                                if (topCardsFocusRequester != null) up = topCardsFocusRequester
                            }
                            .padding(horizontal = if (tv) 10.dp else 12.dp, vertical = if (tv) 7.dp else 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (isFollowingHero) {
                            Icon(
                                imageVector = Icons.Rounded.Check,
                                contentDescription = null,
                                tint = AuraColors.Accent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = if (isFollowingHero) t("Following") else "+ ${t("Follow")}",
                            color = if (isFollowingHero) AuraColors.Accent else AuraColors.TextPrimary,
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Spacer(Modifier.width(4.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                        safeHeroes.forEachIndexed { idx, _ ->
                            val active = idx == heroIndex
                            Box(
                                modifier = Modifier
                                    .width(if (active) 20.dp else 6.dp)
                                    .height(4.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(
                                        if (active) AuraColors.Accent
                                        else Color.White.copy(alpha = 0.32f)
                                    )
                                    .then(if (!tv) Modifier.clickable { onSelectHeroIndex(idx) } else Modifier),
                            )
                        }
                    }
                }

                Spacer(Modifier.height(if (tv) 12.dp else 22.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "TRENDING 5",
                        color = AuraColors.TextSecondary,
                        fontSize = if (tv) 9.5.sp else 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    Row(
                        modifier = Modifier
                            .auraTvFocusable(
                                isTvMode = tv,
                                shape = RoundedCornerShape(14.dp),
                                onClick = onOpenFollowingView,
                            )
                            .background(Color.White.copy(alpha = 0.06f), RoundedCornerShape(14.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.People,
                            contentDescription = t("Following"),
                            tint = AuraColors.Accent,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "${t("Following")} (${followedArtists.size})",
                            color = AuraColors.TextPrimary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }

                Spacer(Modifier.height(if (tv) 6.dp else 10.dp))

                Row(
                    horizontalArrangement = Arrangement.spacedBy(if (tv) 8.dp else 12.dp),
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                ) {
                    safeHeroes.take(5).forEachIndexed { idx, artist ->
                        val isActiveHero = idx == heroIndex
                        Column(
                            modifier = Modifier
                                .width(if (tv) 66.dp else 82.dp)
                                .auraTvFocusable(
                                    isTvMode = tv,
                                    shape = RoundedCornerShape(10.dp),
                                    onClick = {
                                        if (isActiveHero) {
                                            onOpenArtist(artist.name, artist.id)
                                        } else {
                                            onSelectHeroIndex(idx)
                                        }
                                    },
                                )
                                .focusProperties {
                                    if (idx == 0 && railFocusRequester != null) left = railFocusRequester
                                    if (dockPlayFocusRequester != null) down = dockPlayFocusRequester
                                }
                                .padding(vertical = 2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(if (tv) 48.dp else 62.dp)
                                    .clip(CircleShape)
                                    .border(
                                        width = if (isActiveHero) 2.dp else 1.dp,
                                        color = if (isActiveHero) AuraColors.Accent else Color.White.copy(alpha = 0.16f),
                                        shape = CircleShape,
                                    ),
                            ) {
                                AuraArtworkImage(
                                    imageUrl = artist.imageUrl,
                                    palette = artist.artwork,
                                    contentDescription = artist.name,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = artist.name,
                                color = if (isActiveHero) AuraColors.Accent else AuraColors.TextPrimary,
                                fontSize = if (tv) 10.sp else 11.sp,
                                fontWeight = if (isActiveHero) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }

        // RIGHT COLUMN: Driven smoothly by the modular top cards (Overview / Queue / Pinned Favorites / Toppliste)
        Box(
            modifier = Modifier
                .weight(1.04f)
                .fillMaxHeight()
                .padding(top = 12.dp, bottom = 10.dp),
        ) {
            AnimatedContent(
                targetState = state.homeRightPane,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
            ) { pane ->
                when (pane) {
                    HomeRightPane.OVERVIEW -> OverviewRightPane(
                        state = state,
                        trendingList = trendingList,
                        followedArtists = followedArtists,
                        onPlayTrack = onPlayTrack,
                        onOpenArtist = onOpenArtist,
                        onToggleLike = onToggleLike,
                        onOpenAlbum = onOpenAlbum,
                        onOpenFollowingView = onOpenFollowingView,
                    )

                    HomeRightPane.QUEUE -> QueueRightPane(
                        state = state,
                        onPlayTrack = onPlayTrack,
                        onOpenArtist = onOpenArtist,
                        onMoveQueueItem = onMoveQueueItem,
                        onPlayNextInQueue = onPlayNextInQueue,
                        onRemoveQueueItem = onRemoveQueueItem,
                        onToggleShuffle = onToggleShuffle,
                        onClosePane = { onSelectRightPane(HomeRightPane.OVERVIEW) },
                    )

                    HomeRightPane.FAVORITES -> FavoritesRightPane(
                        state = state,
                        userPlaylists = userPlaylists,
                        likedTracks = likedTracks,
                        onPinSource = onPinFavoritesSource,
                        onPlayTrack = onPlayTrack,
                        onOpenArtist = onOpenArtist,
                        onToggleLike = onToggleLike,
                        onClosePane = { onSelectRightPane(HomeRightPane.OVERVIEW) },
                    )

                    HomeRightPane.CHARTS -> ChartsRightPane(
                        state = state,
                        onPlayTrack = onPlayTrack,
                        onOpenArtist = onOpenArtist,
                        onToggleLike = onToggleLike,
                        onOpenAlbum = onOpenAlbum,
                        onClosePane = { onSelectRightPane(HomeRightPane.OVERVIEW) },
                    )
                }
            }
        }
    }
}

@Composable
private fun OverviewRightPane(
    state: AuraDesktopState,
    trendingList: List<TrackItem>,
    followedArtists: List<FollowedArtist>,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenAlbum: (AlbumItem) -> Unit,
    onOpenFollowingView: () -> Unit,
) {
    val followedNames = remember(followedArtists) {
        followedArtists.map { it.name.lowercase() }.toSet()
    }
    val followedReleases = remember(state.albums, state.chartsAlbums, followedNames) {
        val pool = (state.albums + state.chartsAlbums).distinctBy { "${it.artist.lowercase()}|${it.title.lowercase()}" }
        val matching = pool.filter { alb -> followedNames.any { fn -> alb.artist.lowercase().contains(fn) } }
        (matching + pool).distinctBy { it.id }.take(8)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            text = t("TRENDING NOW"),
            color = AuraColors.TextSecondary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.4.sp,
        )
        Spacer(Modifier.height(10.dp))

        trendingList.take(5).forEachIndexed { idx, track ->
            HomeTrackRow(
                indexLabel = "${idx + 1}",
                track = track,
                isCurrent = track.id == state.currentTrackId,
                isPlaying = state.isPlaying,
                isTvMode = state.isTvMode,
                onClick = { onPlayTrack(track, trendingList) },
                onClickArtist = { onOpenArtist(track.artist, "") },
                onToggleLike = { onToggleLike(track.id) },
            )
        }

        Spacer(Modifier.height(22.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = t("NEW FROM FOLLOWED ARTISTS"),
                color = AuraColors.TextSecondary,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 1.4.sp,
            )
            Text(
                text = t("See all"),
                color = AuraColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .auraTvFocusable(
                        isTvMode = state.isTvMode,
                        shape = RoundedCornerShape(8.dp),
                        onClick = onOpenFollowingView,
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
        Spacer(Modifier.height(12.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            followedReleases.forEach { album ->
                Column(
                    modifier = Modifier
                        .width(128.dp)
                        .auraTvFocusable(
                            isTvMode = state.isTvMode,
                            shape = RoundedCornerShape(10.dp),
                            onClick = { onOpenAlbum(album) },
                        )
                        .padding(2.dp),
                ) {
                    AuraArtworkImage(
                        imageUrl = album.coverUrl,
                        palette = album.artwork,
                        contentDescription = album.title,
                        modifier = Modifier
                            .size(128.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = album.title,
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${album.artist} • ${album.year}",
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueRightPane(
    state: AuraDesktopState,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onMoveQueueItem: (Int, Int) -> Unit,
    onPlayNextInQueue: (Int) -> Unit,
    onRemoveQueueItem: (Int) -> Unit,
    onToggleShuffle: () -> Unit,
    onClosePane: () -> Unit,
) {
    val queue = state.activeQueueTracks
    val currentIdx = queue.indexOfFirst { it.id == state.currentTrackId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = "${t("Queue").uppercase()} · ${queue.size} ${t("tracks").uppercase()}",
                    color = AuraColors.Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Text(
                    text = t("Reorder tracks, choose Play Next, or jump directly in"),
                    color = AuraColors.TextSecondary,
                    fontSize = 12.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PaneChip(
                    label = if (state.isShuffle) t("Shuffle ON") else t("Shuffle"),
                    icon = Icons.Rounded.Shuffle,
                    active = state.isShuffle,
                    isTvMode = state.isTvMode,
                    onClick = onToggleShuffle,
                )
                PaneChip(
                    label = t("Close"),
                    icon = Icons.Rounded.Close,
                    active = false,
                    isTvMode = state.isTvMode,
                    onClick = onClosePane,
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        queue.forEachIndexed { idx, track ->
            val isCurrent = track.id == state.currentTrackId
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .auraTvFocusable(
                        isTvMode = state.isTvMode,
                        shape = RoundedCornerShape(8.dp),
                        focusScale = 1.015f,
                        onClick = { onPlayTrack(track, queue) },
                    )
                    .background(if (isCurrent) AuraColors.CardSurface.copy(alpha = 0.62f) else Color.Transparent, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${idx + 1}",
                    color = if (isCurrent) AuraColors.Accent else AuraColors.TextMuted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.width(24.dp),
                )
                AuraArtworkImage(
                    imageUrl = track.coverUrl,
                    palette = track.artwork,
                    contentDescription = track.title,
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = if (isCurrent) AuraColors.Accent else AuraColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = track.artist,
                        color = AuraColors.TextSecondary,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (!state.isTvMode) Modifier.clickable { onOpenArtist(track.artist, "") } else Modifier,
                    )
                }

                if (isCurrent) {
                    EqualizerBars(isPlaying = state.isPlaying, color = AuraColors.Accent, height = 13.dp, modifier = Modifier.padding(end = 8.dp))
                } else if (!state.isTvMode) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (currentIdx < 0 || idx != currentIdx + 1) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(Color.White.copy(alpha = 0.08f))
                                    .clickable { onPlayNextInQueue(idx) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = t("Play Next"),
                                    color = AuraColors.TextPrimary,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                        if (idx > 0) {
                            QueueMiniBtn(Icons.Rounded.ArrowUpward, t("Move up")) { onMoveQueueItem(idx, idx - 1) }
                        }
                        if (idx < queue.lastIndex) {
                            QueueMiniBtn(Icons.Rounded.ArrowDownward, t("Move down")) { onMoveQueueItem(idx, idx + 1) }
                        }
                        QueueMiniBtn(Icons.Rounded.Close, t("Remove")) { onRemoveQueueItem(idx) }
                    }
                }
            }
        }
    }
}

@Composable
private fun FavoritesRightPane(
    state: AuraDesktopState,
    userPlaylists: List<UserPlaylist>,
    likedTracks: List<TrackItem>,
    onPinSource: (id: String, title: String) -> Unit,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onToggleLike: (String) -> Unit,
    onClosePane: () -> Unit,
) {
    var showPinDropdown by remember { mutableStateOf(false) }

    val pinnedTracks = remember(state.pinnedFavoritesId, likedTracks, userPlaylists, state.playlistTracks) {
        when (state.pinnedFavoritesId) {
            PLAYLIST_LIKED -> likedTracks
            PLAYLIST_LIBRARY -> state.playlistTracks
            else -> userPlaylists.firstOrNull { it.id == state.pinnedFavoritesId }?.tracks ?: likedTracks
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${t("Pinned Playlist").uppercase()} · ${pinnedTracks.size} ${t("tracks").uppercase()}",
                    color = AuraColors.Accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Text(
                    text = t(state.pinnedFavoritesTitle),
                    color = AuraColors.TextPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.ExtraBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box {
                    PaneChip(
                        label = t("Pin Playlist"),
                        icon = Icons.Rounded.PushPin,
                        trailingIcon = Icons.Rounded.KeyboardArrowDown,
                        active = false,
                        isTvMode = state.isTvMode,
                        onClick = { showPinDropdown = true },
                    )
                    DropdownMenu(
                        expanded = showPinDropdown,
                        onDismissRequest = { showPinDropdown = false },
                        modifier = Modifier
                            .width(230.dp)
                            .background(AuraColors.CardSurface),
                    ) {
                        val options = buildList {
                            add(PLAYLIST_LIKED to t("My Favorites"))
                            add(PLAYLIST_LIBRARY to "AuraMusic Library")
                            userPlaylists.forEach { add(it.id to it.name) }
                        }
                        options.forEach { (id, title) ->
                            val isSelected = state.pinnedFavoritesId == id
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        showPinDropdown = false
                                        onPinSource(id, title)
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = title,
                                    color = if (isSelected) AuraColors.Accent else AuraColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                )
                                if (isSelected) {
                                    Icon(Icons.Rounded.Check, contentDescription = null, tint = AuraColors.Accent, modifier = Modifier.size(16.dp))
                                }
                            }
                        }
                    }
                }
                if (pinnedTracks.isNotEmpty()) {
                    PaneChip(
                        label = t("Play"),
                        icon = Icons.Rounded.PlayArrow,
                        active = true,
                        isTvMode = state.isTvMode,
                        onClick = { onPlayTrack(pinnedTracks.first(), pinnedTracks) },
                    )
                }
                PaneChip(label = t("Close"), icon = Icons.Rounded.Close, active = false, isTvMode = state.isTvMode, onClick = onClosePane)
            }
        }

        Spacer(Modifier.height(14.dp))

        if (pinnedTracks.isEmpty()) {
            Text(
                text = t("No tracks in this playlist yet."),
                color = AuraColors.TextSecondary,
                fontSize = 13.sp,
            )
        } else {
            pinnedTracks.take(15).forEachIndexed { idx, track ->
                HomeTrackRow(
                    indexLabel = "${idx + 1}",
                    track = track,
                    isCurrent = track.id == state.currentTrackId,
                    isPlaying = state.isPlaying,
                    isTvMode = state.isTvMode,
                    onClick = { onPlayTrack(track, pinnedTracks) },
                    onClickArtist = { onOpenArtist(track.artist, "") },
                    onToggleLike = { onToggleLike(track.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ChartsRightPane(
    state: AuraDesktopState,
    onPlayTrack: (TrackItem, List<TrackItem>) -> Unit,
    onOpenArtist: (String, String) -> Unit,
    onToggleLike: (String) -> Unit,
    onOpenAlbum: (AlbumItem) -> Unit,
    onClosePane: () -> Unit,
) {
    var showAlbums by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = t("Top Charts").uppercase(),
                    color = AuraColors.Accent,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.3.sp,
                )
                Text(
                    text = if (showAlbums) t("Top Albums") else t("Top Songs"),
                    color = AuraColors.TextPrimary,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ChartTabPill(t("Songs"), selected = !showAlbums, isTvMode = state.isTvMode) { showAlbums = false }
                    ChartTabPill(t("Albums"), selected = showAlbums, isTvMode = state.isTvMode) { showAlbums = true }
                }
                PaneChip(label = t("Close"), icon = Icons.Rounded.Close, active = false, isTvMode = state.isTvMode, onClick = onClosePane)
            }
        }

        Spacer(Modifier.height(14.dp))

        if (!showAlbums) {
            state.chartsTracks.take(15).forEachIndexed { idx, track ->
                HomeTrackRow(
                    indexLabel = "${idx + 1}",
                    track = track,
                    isCurrent = track.id == state.currentTrackId,
                    isPlaying = state.isPlaying,
                    isTvMode = state.isTvMode,
                    onClick = { onPlayTrack(track, state.chartsTracks) },
                    onClickArtist = { onOpenArtist(track.artist, "") },
                    onToggleLike = { onToggleLike(track.id) },
                )
            }
        } else {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                state.chartsAlbums.take(12).forEach { album ->
                    Column(
                        modifier = Modifier
                            .width(134.dp)
                            .auraTvFocusable(
                                isTvMode = state.isTvMode,
                                shape = RoundedCornerShape(10.dp),
                                onClick = { onOpenAlbum(album) },
                            )
                            .padding(2.dp),
                    ) {
                        AuraArtworkImage(
                            imageUrl = album.coverUrl,
                            palette = album.artwork,
                            contentDescription = album.title,
                            modifier = Modifier
                                .size(134.dp)
                                .clip(RoundedCornerShape(10.dp)),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = album.title,
                            color = AuraColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${album.artist} • ${album.year}",
                            color = AuraColors.TextSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTrackRow(
    indexLabel: String,
    track: TrackItem,
    isCurrent: Boolean,
    isPlaying: Boolean,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    onClickArtist: () -> Unit,
    onToggleLike: () -> Unit,
) {
    var contextMenuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .auraTrackContextTrigger { contextMenuOpen = true }
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = RoundedCornerShape(8.dp),
                focusScale = 1.015f,
                onClick = onClick,
            )
            .background(if (isCurrent) AuraColors.CardSurface.copy(alpha = 0.56f) else Color.Transparent, RoundedCornerShape(8.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = indexLabel,
            color = if (isCurrent) AuraColors.Accent else AuraColors.TextMuted,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(24.dp),
        )
        AuraArtworkImage(
            imageUrl = track.coverUrl,
            palette = track.artwork,
            contentDescription = track.title,
            modifier = Modifier.size(38.dp).clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (isCurrent) AuraColors.Accent else AuraColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = track.artist,
                color = AuraColors.TextSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (!isTvMode) Modifier.clickable(onClick = onClickArtist) else Modifier,
            )
        }
        if (isCurrent) {
            EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp, modifier = Modifier.padding(end = 10.dp))
        }
        Text(
            text = formatDuration(track.durationSec),
            color = AuraColors.TextMuted,
            fontSize = 12.sp,
            modifier = Modifier.width(42.dp),
        )
        Icon(
            imageVector = if (track.isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = no.aura.amp.desktop.i18n.t("Favorite"),
            tint = if (track.isLiked) AuraColors.Accent else AuraColors.TextMuted.copy(alpha = 0.7f),
            modifier = Modifier
                .size(18.dp)
                .then(if (!isTvMode) Modifier.clickable(onClick = onToggleLike) else Modifier),
        )
        Spacer(Modifier.width(4.dp))
        no.aura.amp.desktop.ui.components.TrackContextMenuButton(
            track = track,
            expandedExternal = contextMenuOpen,
            onDismissExternal = { contextMenuOpen = false },
            isTvMode = isTvMode,
        )
    }
}

@Composable
private fun QueueMiniBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.08f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = contentDescription, tint = AuraColors.TextSecondary, modifier = Modifier.size(13.dp))
    }
}

@Composable
private fun ChartTabPill(
    label: String,
    selected: Boolean,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = RoundedCornerShape(15.dp),
                focusTintAlpha = if (selected) 0f else 0.14f,
                focusBorderColor = if (selected) Color.White else AuraColors.Accent,
                onClick = onClick,
            )
            .background(if (selected) AuraColors.Accent else Color.Transparent, RoundedCornerShape(15.dp))
            .padding(horizontal = 12.dp, vertical = 5.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.White else AuraColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun PaneChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    isTvMode: Boolean = false,
    onClick: () -> Unit,
    trailingIcon: androidx.compose.ui.graphics.vector.ImageVector? = null,
) {
    Row(
        modifier = Modifier
            .auraTvFocusable(
                isTvMode = isTvMode,
                shape = RoundedCornerShape(18.dp),
                focusTintAlpha = if (active) 0f else 0.14f,
                focusBorderColor = if (active) Color.White else AuraColors.Accent,
                onClick = onClick,
            )
            .background(if (active) AuraColors.Accent else Color.White.copy(alpha = 0.08f), RoundedCornerShape(18.dp))
            .padding(horizontal = 11.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) Color.White else AuraColors.Accent,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = label,
            color = if (active) Color.White else AuraColors.TextPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = AuraColors.TextSecondary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

fun defaultFallbackTrendingArtists(): List<TrendingArtistItem> = listOf(
    TrendingArtistItem(
        id = "4050205",
        name = "The Weeknd",
        subtitle = "Blinding Lights",
        artwork = DemoCatalog.artWeekndPortrait,
        featuredTrack = DemoCatalog.popularTracks.firstOrNull(),
    ),
    TrendingArtistItem(
        id = "27",
        name = "Daft Punk",
        subtitle = "Random Access Memories",
        artwork = DemoCatalog.artStarboy,
        featuredTrack = DemoCatalog.popularTracks.getOrNull(3),
    ),
    TrendingArtistItem(
        id = "12178",
        name = "Arctic Monkeys",
        subtitle = "I Wanna Be Yours",
        artwork = DemoCatalog.artDawnFm,
        featuredTrack = DemoCatalog.playlistTracks.getOrNull(2),
    ),
    TrendingArtistItem(
        id = "413596",
        name = "Porter Robinson",
        subtitle = "Shelter",
        artwork = DemoCatalog.artTakeMyBreath,
        featuredTrack = DemoCatalog.playlistTracks.getOrNull(3),
    ),
    TrendingArtistItem(
        id = "92",
        name = "Linkin Park",
        subtitle = "What I've Done",
        artwork = DemoCatalog.artAfterHours,
        featuredTrack = DemoCatalog.sessionTracks.getOrNull(5),
    ),
)
