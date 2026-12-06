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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.AlbumItem
import no.aura.amp.desktop.model.ArtistSummary
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.theme.AuraColors
import no.aura.amp.desktop.ui.components.AuraArtworkImage
import no.aura.amp.desktop.ui.components.auraTvFocusable

/**
 * Frameless Search view triggered from the left Rail (`RailSection.SEARCH`) or `Cmd+K`.
 * Searches local + AuraCore library tracks, artists, and albums over the forest-green -> #0D0D0F backdrop.
 */
@Composable
fun SearchScreen(
    query: String,
    onQueryChange: (String) -> Unit,
    isSearchingRemote: Boolean,
    matchingArtists: List<ArtistSummary>,
    matchingAlbums: List<AlbumItem>,
    matchingTracks: List<TrackItem>,
    currentTrackId: String,
    isPlaying: Boolean,
    progress: Float,
    onSelectArtist: (ArtistSummary) -> Unit,
    onSelectAlbum: (AlbumItem) -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onToggleLike: (String) -> Unit,
    onTextInputFocusChanged: (Boolean) -> Unit,
    searchFieldFocusRequester: FocusRequester,
    topCardsFocusRequester: FocusRequester,
    dockPlayFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var isEditingQuery by remember(isTvMode) { mutableStateOf(!isTvMode) }
    val tvInputFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(50L)
        runCatching { searchFieldFocusRequester.requestFocus() }
    }
    LaunchedEffect(isTvMode, isEditingQuery) {
        if (isTvMode && isEditingQuery) {
            kotlinx.coroutines.delay(40L)
            runCatching { tvInputFocus.requestFocus() }
        }
    }

    val fieldInteraction = remember { MutableInteractionSource() }
    val fieldFocused by fieldInteraction.collectIsFocusedAsState()
    val barShape = RoundedCornerShape(10.dp)

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(start = 24.dp, end = 34.dp, top = 22.dp),
    ) {
        Text(
            text = "${t("Search").uppercase()} • LIBRARY & AURACORE",
            color = AuraColors.TextSecondary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.1.sp,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = t("Search"),
            color = AuraColors.TextPrimary,
            fontSize = 44.sp,
            fontWeight = FontWeight.ExtraBold,
            letterSpacing = (-1.1).sp,
        )
        Spacer(Modifier.height(16.dp))

        // Flat #322D2A search bar with #FF7A00 focus ring (OK-to-edit on TV!)
        if (isTvMode && !isEditingQuery) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .auraTvFocusable(
                        isTvMode = true,
                        shape = barShape,
                        focusRequester = searchFieldFocusRequester,
                        focusScale = 1.02f,
                        onClick = { isEditingQuery = true },
                    )
                    .background(AuraColors.CardSurface, barShape)
                    .border(1.dp, AuraColors.Hairline, barShape)
                    .focusProperties {
                        up = topCardsFocusRequester
                        left = railFocusRequester
                    }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = t("Search"),
                    tint = AuraColors.Accent,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    text = if (query.isEmpty()) t("Press OK to search songs, artists, or albums…") else query,
                    color = if (query.isEmpty()) AuraColors.TextSecondary else Color.White,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .clip(barShape)
                    .background(if (fieldFocused) AuraColors.CardSurfaceHover else AuraColors.CardSurface)
                    .border(
                        width = if (fieldFocused) 2.dp else 1.dp,
                        color = if (fieldFocused) AuraColors.Accent else AuraColors.Hairline,
                        shape = barShape,
                    )
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Search,
                    contentDescription = t("Search"),
                    tint = if (fieldFocused) AuraColors.Accent else AuraColors.TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(12.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = if (isTvMode) t("Type query and press Done…") else t("Search songs, artists, or albums… (Cmd+K)"),
                            color = AuraColors.TextSecondary.copy(alpha = 0.72f),
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        cursorBrush = SolidColor(AuraColors.Accent),
                        interactionSource = fieldInteraction,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = {
                                if (isTvMode) {
                                    isEditingQuery = false
                                    onTextInputFocusChanged(false)
                                }
                            },
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(if (isTvMode) tvInputFocus else searchFieldFocusRequester)
                            .onKeyEvent { event ->
                                if (isTvMode && event.type == KeyEventType.KeyUp &&
                                    (event.key == Key.Escape || event.key == Key.Back || event.key == Key.Enter)
                                ) {
                                    isEditingQuery = false
                                    onTextInputFocusChanged(false)
                                    true
                                } else {
                                    false
                                }
                            }
                            .onFocusChanged {
                                onTextInputFocusChanged(it.isFocused)
                                if (isTvMode && !it.isFocused && isEditingQuery) {
                                    isEditingQuery = false
                                }
                            }
                            .focusProperties {
                                up = topCardsFocusRequester
                                left = railFocusRequester
                            },
                    )
                }
                if (isSearchingRemote) {
                    CircularProgressIndicator(
                        color = AuraColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(10.dp))
                }
                if (query.isNotEmpty()) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .clickable { onQueryChange("") },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = t("Clear"),
                            tint = AuraColors.TextSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(22.dp))

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(22.dp),
        ) {
            if (matchingArtists.isNotEmpty()) {
                item(key = "artists_section") {
                    Column {
                        Text(
                            text = t("Artists").uppercase(),
                            color = AuraColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.1.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(matchingArtists, key = { it.name }) { artist ->
                                SearchArtistChip(
                                    artist = artist,
                                    onClick = { onSelectArtist(artist) },
                                )
                            }
                        }
                    }
                }
            }

            if (matchingAlbums.isNotEmpty()) {
                item(key = "albums_section") {
                    Column {
                        Text(
                            text = t("Albums").uppercase(),
                            color = AuraColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 1.1.sp,
                        )
                        Spacer(Modifier.height(10.dp))
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            items(matchingAlbums, key = { it.id }) { album ->
                                SearchAlbumCard(
                                    album = album,
                                    onClick = { onSelectAlbum(album) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "tracks_header") {
                Text(
                    text = if (query.isBlank()) t("All Songs").uppercase() else "${t("Songs").uppercase()} (${matchingTracks.size})",
                    color = AuraColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 1.1.sp,
                )
            }

            if (matchingTracks.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = if (isSearchingRemote) "${t("Searching")}…" else t("No results for %s", query),
                        color = AuraColors.TextSecondary,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                }
            } else {
                itemsIndexed(matchingTracks, key = { _, t -> t.id }) { index, track ->
                    val isCurrent = track.id == currentTrackId
                    TrackRowItem(
                        indexNumber = index + 1,
                        track = track,
                        isCurrent = isCurrent,
                        isPlaying = isCurrent && isPlaying,
                        progress = if (isCurrent) progress else 0f,
                        onPlay = { onPlayTrack(track) },
                        onToggleLike = { onToggleLike(track.id) },
                        modifier = Modifier.focusProperties {
                            if (index == matchingTracks.lastIndex) down = dockPlayFocusRequester
                            left = railFocusRequester
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun SearchArtistChip(
    artist: ArtistSummary,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Row(
        modifier = Modifier
            .clip(shape)
            .background(if (focused || hovered) AuraColors.CardSurfaceHover else AuraColors.CardSurface)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) AuraColors.Accent else AuraColors.Hairline,
                shape = shape,
            )
            .hoverable(interaction)
            .focusable(interactionSource = interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        AuraArtworkImage(
            imageUrl = artist.imageUrl,
            palette = artist.artwork,
            contentDescription = artist.name,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape),
        )
        Column {
            Text(
                text = artist.name,
                color = AuraColors.TextPrimary,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${artist.trackCount} ${t("tracks")}",
                color = AuraColors.TextSecondary,
                fontSize = 11.sp,
            )
        }
    }
}

@Composable
private fun SearchAlbumCard(
    album: AlbumItem,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(10.dp)

    Column(
        modifier = Modifier
            .width(124.dp)
            .clip(shape)
            .background(if (focused) AuraColors.AccentTint else if (hovered) AuraColors.RowHighlight else Color.Transparent)
            .then(if (focused) Modifier.border(1.5.dp, AuraColors.Accent, shape) else Modifier)
            .hoverable(interaction)
            .focusable(interactionSource = interaction)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(4.dp),
    ) {
        AuraArtworkImage(
            imageUrl = album.coverUrl,
            palette = album.artwork,
            contentDescription = album.title,
            modifier = Modifier
                .size(116.dp)
                .clip(RoundedCornerShape(8.dp)),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = album.title,
            color = AuraColors.TextPrimary,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = album.artist,
            color = AuraColors.TextSecondary,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
