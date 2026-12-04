package no.aura.amp.desktop.ui.components

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import no.aura.amp.desktop.core.AURA_PROFILE_AVATAR_COUNT
import org.jetbrains.skia.Image
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

private val avatarCache = ConcurrentHashMap<Int, ImageBitmap>()

internal actual fun loadBundledProfileAvatar(index: Int): ImageBitmap? {
    val resolved = index.coerceIn(0, AURA_PROFILE_AVATAR_COUNT - 1)
    avatarCache[resolved]?.let { return it }
    val bytes = object {}.javaClass.classLoader
        ?.getResourceAsStream("avatars/profile_avatar_$resolved.jpg")
        ?.use { it.readBytes() }
        ?: return null
    return runCatching {
        Image.makeFromEncoded(bytes).toComposeImageBitmap().also { avatarCache[resolved] = it }
    }.getOrNull()
}

internal actual fun decodeBase64Photo(base64: String): ImageBitmap? = runCatching {
    val bytes = Base64.getDecoder().decode(base64)
    Image.makeFromEncoded(bytes).toComposeImageBitmap()
}.getOrNull()
