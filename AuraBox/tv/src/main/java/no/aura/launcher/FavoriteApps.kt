package no.aura.launcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ChevronLeft
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import coil.compose.AsyncImage
import no.aura.box.t
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun moveFavoriteApp(order: List<String>, id: String, step: Int): List<String> {
    val index = order.indexOf(id)
    val destination = index + step
    if (index < 0 || destination !in order.indices || step == 0) return order
    return order.toMutableList().apply { add(destination, removeAt(index)) }
}

@Composable
internal fun FavoriteAppsRow(
    apps: List<TvApp>, favorites: List<String>, menu: FocusRequester, entry: FocusRequester?,
    onFocused: (FocusRequester) -> Unit, edit: () -> Unit,
) {
    val context = LocalContext.current
    val editFocus = remember { FocusRequester() }
    val byId = remember(apps) { apps.associateBy(TvApp::packageName) }
    val visible = favorites.mapNotNull(byId::get)
    var unavailable by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(t("Favorite apps"), fontSize = 22.sp, fontWeight = FontWeight.Bold)
        val tileShape = RoundedCornerShape(16.dp)
        val tileSize = Modifier.size(TvPosterWidth, TvPosterHeight)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(visible, key = { _, app -> app.packageName }) { index, app ->
                val target = remember { FocusRequester() }
                var focused by remember { mutableStateOf(false) }
                Column(tileSize
                    .shadow(if (focused) 8.dp else 0.dp, tileShape)
                    .clip(tileShape).background(app.cardColors.background())
                    .then(if (index == 0 && entry != null) Modifier.focusRequester(entry) else Modifier)
                    .focusRequester(target).focusProperties { if (index == 0) left = menu }
                    .onFocusChanged { focused = it.isFocused; if (focused) onFocused(target) }
                    .clickable { unavailable = if (launchTvApp(context, app.packageName)) null else app.label }
                    .border(if (focused) 3.dp else 0.dp, if (focused) Color(0xFFFF7A00) else Color.Transparent, tileShape)
                    .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    val image = app.banner ?: app.icon
                    if (image != null) {
                        val banner = app.banner != null
                        AsyncImage(image, null,
                            Modifier.fillMaxWidth(if (banner) 1f else .62f)
                                .aspectRatio(if (banner) 16f / 9f else 1f).clip(RoundedCornerShape(8.dp)),
                            contentScale = ContentScale.Fit)
                    }
                    Text(app.label, color = app.cardColors.text, textAlign = TextAlign.Center,
                        maxLines = 2, fontSize = 12.sp, overflow = TextOverflow.Ellipsis)
                }
            }
            item("edit-favorite-apps") {
                var focused by remember { mutableStateOf(false) }
                Box(tileSize.clip(tileShape).background(TvCategorySurface)
                    .then(if (visible.isEmpty() && entry != null) Modifier.focusRequester(entry) else Modifier)
                    .focusRequester(editFocus)
                    .focusProperties { if (visible.isEmpty()) left = menu }
                    .onFocusChanged { focused = it.isFocused; if (focused) onFocused(editFocus) }
                    .clickable(onClickLabel = t("Edit favorite apps"), onClick = edit)
                    .border(if (focused) 3.dp else 0.dp, if (focused) Orange else Color.Transparent, tileShape),
                    contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Add, t("Edit favorite apps"), Modifier.size(32.dp))
                }
            }
        }
        unavailable?.let { Text("Kunne ikke åpne $it.", color = Orange) }
    }
}

@Composable
internal fun EditFavoriteApps(apps: List<TvApp>?, favorites: List<String>, save: (List<String>) -> Unit, close: () -> Unit) {
    val finish = remember { FocusRequester() }
    val available = apps.orEmpty()
    val byId = remember(available) { available.associateBy(TvApp::packageName) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.80f).fillMaxHeight(.87f)
            .background(SurfaceColor, RoundedCornerShape(18.dp)).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(t("Edit favorite apps"), Modifier.weight(1f), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Pill("Ferdig", modifier = Modifier.focusRequester(finish), onClick = close)
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                item("ordered") { Text("På Hjem · bruk pilene for å flytte", fontWeight = FontWeight.SemiBold) }
                if (favorites.isEmpty()) item("empty") { Text("Legg til apper fra listen under.") }
                itemsIndexed(favorites, key = { _, id -> "favorite:$id" }) { index, id ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(byId[id]?.label ?: id, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (index > 0) Pill("Flytt til venstre", Icons.Outlined.ChevronLeft) {
                            save(moveFavoriteApp(favorites, id, -1))
                        }
                        if (index < favorites.lastIndex) Pill("Flytt til høyre", Icons.Outlined.ChevronRight) {
                            save(moveFavoriteApp(favorites, id, 1))
                        }
                        Pill("Fjern", Icons.Outlined.Remove) { save(favorites - id) }
                    }
                }
                item("available") { Text("Tilgjengelige apper", fontWeight = FontWeight.SemiBold) }
                if (apps == null) item("loading") { Text("Henter apper …") }
                else if (available.none { it.packageName !in favorites }) item("none") { Text("Ingen flere apper å legge til.") }
                itemsIndexed(available.filterNot { it.packageName in favorites }, key = { _, app -> "app:${app.packageName}" }) { _, app ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(app.label, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Pill("Legg til", Icons.Outlined.Add) { save(favorites + app.packageName) }
                    }
                }
            }
        }
        LaunchedEffect(Unit) { finish.requestFocus() }
    }
}
