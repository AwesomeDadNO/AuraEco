package no.aura.box.jvm

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil3.compose.AsyncImage
import no.aura.box.t
import no.aura.box.ui.Orange
import no.aura.box.ui.Pill
import no.aura.corelink.AuraCoreClient
import no.aura.corelink.CoreResult

internal class CorePhoto(val id: String, val name: String, val video: Boolean, val takenAt: Long, val url: String?, val thumb: String?)

/** The profile's photos and videos backed up from its phones (AuraCore, Photo backup), as a grid and a viewer. */
@Composable
internal fun AuraPhotosPage(core: AuraCoreClient, profileId: String, playVideo: (CorePhoto) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    val state by produceState<CoreResult?>(null, profileId, retry) { value = core.photos(profileId) }
    val photos = remember(state) {
        ((state as? CoreResult.Ok)?.data?.get("photos") as? List<*>).orEmpty().mapNotNull { it as? Map<*, *> }.map { p ->
            CorePhoto((p["id"] as? String).orEmpty(), (p["name"] as? String).orEmpty(), (p["type"] as? String).orEmpty().startsWith("video/"),
                (p["taken_at"] as? Number)?.toLong() ?: 0L, core.photoLink(p["url"]), core.photoLink(p["thumb_url"]))
        }
    }
    var open by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(t("Photos"), color = Color.White, fontSize = 27.sp, fontWeight = FontWeight.Bold)
        when {
            state == null -> Text(t("Loading …"), color = Color.LightGray)
            state is CoreResult.Error -> Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(t(if ((state as CoreResult.Error).status == 503) "Photo backup needs AuraSync on AuraCore." else "AuraCore did not answer."),
                    color = Color.LightGray)
                Pill(t("Try again")) { retry++ }
            }
            photos.isEmpty() -> Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(42.dp), tint = Orange)
                Text(t("No photos yet."), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Text(t("Turn on Photo backup in AuraAmp on your phone (Settings → AuraCore). Its photos appear here, in this profile."),
                    color = Color.LightGray)
            }
            else -> LazyVerticalGrid(GridCells.Adaptive(170.dp), Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                itemsIndexed(photos, key = { _, p -> p.id }) { i, photo -> PhotoTile(photo) { open = i } }
            }
        }
    }
    open?.let { start -> PhotoViewer(photos, start, playVideo) { open = null } }
}

@Composable
private fun PhotoTile(photo: CorePhoto, onOpen: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val lit = source.collectIsFocusedAsState().value || source.collectIsHoveredAsState().value
    Box(Modifier.aspectRatio(1f).clip(RoundedCornerShape(14.dp)).background(Color(0xFF322D2A))
        .then(if (lit) Modifier.border(3.dp, Orange, RoundedCornerShape(14.dp)) else Modifier)
        .clickable(interactionSource = source, indication = null, onClick = onOpen), contentAlignment = Alignment.Center) {
        if (photo.thumb != null) AsyncImage(photo.thumb, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(34.dp), tint = Color.Gray)
        if (photo.video) Icon(Icons.Rounded.PlayCircle, t("Video"), Modifier.size(42.dp), tint = Color.White)
    }
}

/** Full screen, one at a time: arrows (remote, keyboard or the buttons) move through them; OK plays a video. */
@Composable
private fun PhotoViewer(photos: List<CorePhoto>, start: Int, playVideo: (CorePhoto) -> Unit, close: () -> Unit) {
    var index by remember { mutableIntStateOf(start.coerceIn(0, photos.lastIndex)) }
    val photo = photos[index]
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    fun step(by: Int) { index = (index + by).coerceIn(0, photos.lastIndex) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).focusable().onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.key) {
                Key.DirectionLeft -> { step(-1); true }
                Key.DirectionRight -> { step(1); true }
                Key.DirectionCenter, Key.Enter, Key.Spacebar -> { if (photo.video) playVideo(photo); true }
                Key.Back, Key.Escape -> { close(); true }
                else -> false
            }
        }, contentAlignment = Alignment.Center) {
            // The full picture over its thumbnail, so something shows at once.
            photo.thumb?.let { AsyncImage(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            if (!photo.video) photo.url?.let { AsyncImage(it, photo.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            else Box(Modifier.size(96.dp).clip(CircleShape).background(Orange).clickable { playVideo(photo) }, contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.PlayCircle, t("Play"), Modifier.size(64.dp), tint = Color(0xFFEEF3F5))
            }
            Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${index + 1} / ${photos.size}", color = Color.White, fontSize = 15.sp, modifier = Modifier.weight(1f))
                ViewerButton(Icons.Rounded.Close, t("Close"), close)
            }
            Row(Modifier.fillMaxWidth().align(Alignment.Center).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                if (index > 0) ViewerButton(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, t("Previous")) { step(-1) } else Spacer(Modifier.size(52.dp))
                if (index < photos.lastIndex) ViewerButton(Icons.AutoMirrored.Rounded.KeyboardArrowRight, t("Next")) { step(1) }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0x99000000)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(30.dp), tint = Color.White)
    }
}
