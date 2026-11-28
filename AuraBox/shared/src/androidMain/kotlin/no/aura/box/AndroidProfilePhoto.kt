package no.aura.box

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import no.aura.box.ui.Pill

@Composable
fun AndroidProfilePhotoPicker(onPhoto: (ByteArray) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) scope.launch {
            val photo = withContext(Dispatchers.IO) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    val dimension = maxOf(bounds.outWidth, bounds.outHeight)
                    if (dimension <= 0) return@runCatching null
                    val sample = Integer.highestOneBit(((dimension - 1) / 320).coerceAtLeast(1) * 2)
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?: return@runCatching null
                    try {
                        val output = ByteArrayOutputStream()
                        bitmap.compress(Bitmap.CompressFormat.JPEG, 78, output)
                        output.toByteArray().takeIf { it.size in 1..128_000 }
                    } finally { bitmap.recycle() }
                }.getOrNull()
            }
            if (photo != null) onPhoto(photo)
        }
    }
    Pill(t("Upload photo")) { runCatching { picker.launch("image/*") } }
}
