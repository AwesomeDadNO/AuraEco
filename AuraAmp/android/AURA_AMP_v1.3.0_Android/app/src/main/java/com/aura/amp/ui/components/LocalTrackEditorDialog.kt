package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import android.net.Uri
import com.aura.amp.ui.theme.*
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.aura.amp.data.LocalAudioManager
import com.aura.amp.ui.model.Track
import com.aura.amp.ui.theme.AuraBorderGlass
import com.aura.amp.ui.theme.AuraCard
import com.aura.amp.ui.theme.AuraOrangeAccent
import com.aura.amp.ui.theme.AuraTextSecondary
import kotlinx.coroutines.launch

/** Edit a local song's title, artist, album, cover art and lyrics (plain text or LRC with [mm:ss.xx] timestamps). */
@Composable
fun LocalTrackEditorDialog(track: Track, onDismiss: () -> Unit, onSaved: (Track) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var title by remember(track.id) { mutableStateOf(track.title) }
    var artist by remember(track.id) { mutableStateOf(track.artist) }
    var album by remember(track.id) { mutableStateOf(track.album) }
    var lyrics by remember(track.id) { mutableStateOf(LocalAudioManager.lyricsFor(track.id).orEmpty()) }
    var pickedCover by remember(track.id) { mutableStateOf<Uri?>(null) }
    var removeCover by remember(track.id) { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) { pickedCover = uri; removeCover = false }
    }
    val shownCover: Any? = when {
        pickedCover != null -> pickedCover
        removeCover -> null
        else -> track.coverUrl.ifBlank { null }
    }

    Dialog(onDismissRequest = { if (!saving) onDismiss() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.9f),
            shape = RoundedCornerShape(24.dp),
            color = AuraCard,
        ) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(tr("Edit song info"), style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    Box(
                        modifier = Modifier.size(110.dp).clip(RoundedCornerShape(14.dp)).background(Color(0x22FFFFFF))
                            .clickable(enabled = !saving) {
                                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (shownCover != null) {
                            AsyncImage(model = shownCover, contentDescription = tr("Album art"), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        } else {
                            Icon(Icons.Default.AddPhotoAlternate, contentDescription = tr("Add album art"), tint = AuraTextSecondary, modifier = Modifier.size(36.dp))
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, enabled = !saving) {
                            Text(if (shownCover != null) tr("Change album art") else tr("Upload album art"), color = AuraOrangeAccent)
                        }
                        if (shownCover != null) {
                            TextButton(onClick = { pickedCover = null; removeCover = true }, enabled = !saving) {
                                Text(tr("Remove album art"), color = AuraTextSecondary)
                            }
                        }
                    }
                }

                EditorField("Title", title, enabled = !saving) { title = it }
                EditorField("Artist", artist, enabled = !saving) { artist = it }
                EditorField("Album", album, enabled = !saving) { album = it }

                Text(tr("Lyrics"), style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary))
                Text(
                    tr("Plain text, or synced LRC lines like [01:23.45] Line of lyrics."),
                    style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary),
                )
                OutlinedTextField(
                    value = lyrics, onValueChange = { lyrics = it }, enabled = !saving,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp),
                    textStyle = TextStyle(fontSize = 13.sp, color = AuraTextPrimary, fontFamily = FontFamily.Monospace),
                    colors = fieldColors(),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.align(Alignment.End)) {
                    TextButton(onClick = onDismiss, enabled = !saving) { Text(tr("Cancel"), color = AuraTextSecondary) }
                    Button(
                        onClick = {
                            saving = true
                            scope.launch {
                                val saved = LocalAudioManager.updateMetadata(
                                    context, track.id, title, artist, album, lyrics, pickedCover, removeCover,
                                )
                                saving = false
                                if (saved == null) {
                                    Toast.makeText(context, tr("Couldn't save — the image may be too large (max 20 MB)"), Toast.LENGTH_LONG).show()
                                } else {
                                    Toast.makeText(context, tr("Saved \"%s\"", saved.title), Toast.LENGTH_SHORT).show()
                                    onSaved(saved)
                                    onDismiss()
                                }
                            }
                        },
                        enabled = !saving && title.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (saving) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = AuraOnAccent)
                        else Text(tr("Save"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorField(label: String, value: String, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value, onValueChange = onChange, enabled = enabled, singleLine = true,
        label = { Text(label) }, modifier = Modifier.fillMaxWidth(), colors = fieldColors(),
    )
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedTextColor = Color.White, unfocusedTextColor = Color.White,
    focusedBorderColor = AuraOrangeAccent, unfocusedBorderColor = AuraFieldBorder,
    focusedLabelColor = AuraOrangeAccent, unfocusedLabelColor = AuraTextSecondary,
    cursorColor = AuraOrangeAccent,
)
