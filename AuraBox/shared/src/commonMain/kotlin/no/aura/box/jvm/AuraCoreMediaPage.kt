package no.aura.box.jvm

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import no.aura.box.t
import no.aura.box.ui.*
import no.aura.corelink.*

@Composable
internal fun AuraCoreMediaPage(media: CoreMedia, entry: Modifier, onPlay: (CoreMediaItem, CoreMediaFile) -> Unit) {
    var kind by remember { mutableStateOf(CoreMediaKind.Movies) }
    var query by remember { mutableStateOf("") }
    var offset by remember { mutableIntStateOf(0) }
    var retry by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<CoreMediaItem?>(null) }
    val limit = 40
    val filter = query.trim()
    val state by produceState<CoreResult?>(null, kind, filter, offset, retry) {
        value = null
        if (filter.length < 2) value = media.list(kind, offset, limit)
    }
    val found by produceState<List<CoreMediaItem>?>(null, kind, filter, retry) {
        value = null
        if (filter.length >= 2) { delay(300); value = media.search(filter, kind) }
    }
    val itemsPage = (state as? CoreResult.Ok)?.let { media.page(it, kind) }
    val visible = if (filter.length >= 2) found else itemsPage?.items
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(t("AuraCore library"), color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(CoreMediaKind.entries) { choice ->
                FilterButton(t(choice.title), kind == choice, modifier = if (choice == kind) entry else Modifier) {
                    offset = 0
                    kind = choice
                }
            }
        }
        OutlinedTextField(query, { query = it.take(100); offset = 0 }, Modifier.fillMaxWidth().widthIn(max = 460.dp),
            label = { Text(t("Search AuraCore library")) }, singleLine = true)
        when {
            filter.length < 2 && state is CoreResult.Error -> {
                val code = (state as CoreResult.Error).status
                Text(t(when (code) {
                    401, 403 -> "Check this device’s AuraCore permissions."
                    404, 503 -> "Enable the media library on AuraCore, then refresh."
                    else -> "Could not reach AuraCore."
                }))
                OutlinedButton({ retry++ }) { Text(t("Refresh")) }
            }
            visible == null -> CircularProgressIndicator(Modifier.size(24.dp))
            visible.isEmpty() -> Text(t("No titles found."))
            else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(visible, key = { it.id }) { item ->
                    val shape = RoundedCornerShape(12.dp)
                    val (interaction, lit) = rememberHighlight()
                    Surface(onClick = { selected = item }, modifier = Modifier.fillMaxWidth(), shape = shape,
                        color = if (lit) PanelColor else SurfaceColor, interactionSource = interaction,
                        border = if (lit) androidx.compose.foundation.BorderStroke(2.dp, Brand) else null) {
                        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (item.artwork != null) {
                                AsyncImage(item.artwork, null, Modifier.size(42.dp, 58.dp).clip(shape), contentScale = ContentScale.Crop)
                            }
                            Column {
                                Text(item.title, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val subtitle = listOfNotNull(item.year?.toString(), item.summary.takeIf(String::isNotBlank)).joinToString(" · ")
                                if (subtitle.isNotEmpty()) Text(subtitle, color = Color.LightGray, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
        if (itemsPage != null && filter.length < 2 && (offset > 0 || offset + limit < itemsPage.total)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (offset > 0) OutlinedButton({ offset = (offset - limit).coerceAtLeast(0) }) { Text(t("Previous")) }
                if (offset + limit < itemsPage.total) OutlinedButton({ offset += limit }) { Text(t("Next")) }
            }
        }
    }
    selected?.let { item ->
        val files by produceState<List<CoreMediaFile>?>(null, item) {
            value = media.files(item, includeExtras = true).orEmpty()
        }
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(item.title) }, text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (item.overview.isNotBlank()) item { Text(item.overview) }
                when {
                    files == null -> item { CircularProgressIndicator() }
                    files.orEmpty().isEmpty() -> item { Text(t("No playable source was found.")) }
                    else -> items(files.orEmpty()) { file ->
                        val label = listOfNotNull(
                            file.episode?.let { "S${file.season ?: 0}E$it" },
                            file.title.takeIf(String::isNotBlank),
                            file.quality.takeIf(String::isNotBlank)
                        ).joinToString(" · ")
                        Pill(label.ifBlank { t("Watch") }) { selected = null; onPlay(item, file) }
                    }
                }
            }
        }, confirmButton = { TextButton({ selected = null }) { Text(t("Close")) } })
    }
}

