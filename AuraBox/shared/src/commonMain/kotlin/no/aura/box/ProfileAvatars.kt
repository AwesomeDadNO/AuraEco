package no.aura.box

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import no.aura.box.resources.Res
import no.aura.box.resources.allDrawableResources
import no.aura.box.ui.Pill
import org.jetbrains.compose.resources.painterResource

const val ProfileAvatarCount = 48

internal data class ProfilePortrait(val avatar: Int, val photo: String?)
internal val LocalProfilePortrait = staticCompositionLocalOf { ProfilePortrait(0, null) }

@Composable
fun AuraProfileAvatar(index: Int, modifier: Modifier) {
    val resolved = index.takeIf { it in 0 until ProfileAvatarCount } ?: 0
    val image = Res.allDrawableResources.getValue("profile_avatar_$resolved")
    Image(painterResource(image), null, modifier.clip(CircleShape), contentScale = ContentScale.Crop)
}

@Composable
fun ProfileAvatarButton(avatar: Int, photo: String?, label: String, size: Dp, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Surface(onClick = onClick, shape = CircleShape, color = Color.Transparent,
        border = if (focused) BorderStroke(2.dp, Color.White) else null,
        modifier = Modifier.size(size).onFocusChanged { focused = it.isFocused }.semantics { contentDescription = label }) {
        ProfilePhoto(avatar, photo, Modifier.size(size))
    }
}

@Composable
fun ProfileAvatarPicker(avatar: Int, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Pill(t("Choose avatar")) { open = true }
    if (open) AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(t("Choose avatar")) },
        text = {
            LazyVerticalGrid(GridCells.Adaptive(54.dp), Modifier.heightIn(max = 300.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ProfileAvatarCount) { index ->
                    var focused by remember { mutableStateOf(false) }
                    val description = t("Avatar %s", index + 1)
                    Surface(onClick = { onChoose(index); open = false }, shape = CircleShape, color = Color.Transparent,
                        border = when {
                            focused -> BorderStroke(2.dp, Color.White)
                            index == avatar -> BorderStroke(2.dp, Color(0xFFFF7A26))
                            else -> null
                        },
                        modifier = Modifier.onFocusChanged { focused = it.isFocused }.semantics {
                            contentDescription = description
                            selected = index == avatar
                        }) {
                        AuraProfileAvatar(index, Modifier.size(52.dp))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { open = false }) { Text(t("Close")) } },
    )
}
