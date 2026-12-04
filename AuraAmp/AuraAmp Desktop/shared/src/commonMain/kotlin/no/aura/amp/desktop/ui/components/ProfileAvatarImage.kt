package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.theme.AuraColors

internal expect fun loadBundledProfileAvatar(index: Int): ImageBitmap?
internal expect fun decodeBase64Photo(base64: String): ImageBitmap?

/**
 * Renders the user's shared AuraBox profile avatar (0..47) or custom uploaded Base64 photo,
 * falling back cleanly to monogram initials if unavailable.
 */
@Composable
fun AuraProfileAvatarImage(
    name: String,
    avatarIndex: Int,
    customPhotoBase64: String?,
    modifier: Modifier = Modifier,
    borderColor: Color = Color(0x44EEF3F5),
) {
    val customBitmap = remember(customPhotoBase64) {
        customPhotoBase64?.takeIf { it.isNotBlank() }?.let(::decodeBase64Photo)
    }
    val avatarBitmap = remember(avatarIndex, customBitmap) {
        if (customBitmap == null) loadBundledProfileAvatar(avatarIndex) else null
    }
    val bitmap = customBitmap ?: avatarBitmap

    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(Color(0xFF1F7A68), Color(0xFF0E3D34))
                )
            )
            .border(1.5.dp, borderColor, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = name.trim().take(1).uppercase().ifBlank { "A" },
                color = AuraColors.TextPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
