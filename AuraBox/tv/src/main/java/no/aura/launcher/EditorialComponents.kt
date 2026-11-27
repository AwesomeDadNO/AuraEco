package no.aura.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import no.aura.os.v2.tmdb.TmdbImages
import no.aura.os.v2.tmdb.TmdbTitle

internal data class EditorialCardDimensions(val width: Int, val height: Int)

internal fun editorialCardDimensions(layout: EditorialShelfLayout, focused: Boolean): EditorialCardDimensions = when (layout) {
    EditorialShelfLayout.POSTER -> EditorialCardDimensions(116, 174)
    EditorialShelfLayout.LANDSCAPE, EditorialShelfLayout.GENRE -> EditorialCardDimensions(300, 169)
}

internal fun <T> heroAfterFocusDelay(focusEvents: List<T>): T? = focusEvents.lastOrNull()

@Composable
internal fun EditorialPosterShelf(
    shelf: EditorialShelf,
    menu: androidx.compose.ui.focus.FocusRequester,
    entry: androidx.compose.ui.focus.FocusRequester?,
    onFocused: (androidx.compose.ui.focus.FocusRequester, TmdbTitle) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) = ContentRow(shelf.title, shelf.items, menu, entry, onFocused, portrait = true, open = onOpen)

@Composable
internal fun EditorialLandscapeShelf(
    shelf: EditorialShelf,
    menu: androidx.compose.ui.focus.FocusRequester,
    entry: androidx.compose.ui.focus.FocusRequester?,
    onFocused: (androidx.compose.ui.focus.FocusRequester, TmdbTitle) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) = ContentRow(shelf.title, shelf.items, menu, entry, onFocused, portrait = false, open = onOpen)

@Composable
internal fun GenreEntryShelf(
    shelf: EditorialShelf,
    menu: androidx.compose.ui.focus.FocusRequester,
    entry: androidx.compose.ui.focus.FocusRequester?,
    onFocused: (androidx.compose.ui.focus.FocusRequester, TmdbTitle) -> Unit,
    onOpen: (TmdbTitle) -> Unit,
) = EditorialLandscapeShelf(shelf, menu, entry, onFocused, onOpen)
