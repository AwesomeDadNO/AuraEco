package no.aura.amp.desktop.ui.components

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import no.aura.amp.desktop.core.AURA_PROFILE_AVATAR_COUNT
import java.util.concurrent.ConcurrentHashMap

private val androidAvatarCache = ConcurrentHashMap<Int, ImageBitmap>()

internal actual fun loadBundledProfileAvatar(index: Int): ImageBitmap? {
    val resolved = index.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1)
    androidAvatarCache[resolved]?.let { return it }
    val bytes = object {}.javaClass.classLoader
        ?.getResourceAsStream("avatars/profile_avatar_$resolved.jpg")
        ?.use { it.readBytes() }
        ?: return null
    return runCatching {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()?.also {
            androidAvatarCache[resolved] = it
        }
    }.getOrNull()
}

internal actual fun decodeBase64Photo(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()
