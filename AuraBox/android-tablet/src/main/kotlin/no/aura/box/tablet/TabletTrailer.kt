package no.aura.box.tablet

import android.annotation.SuppressLint
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import no.aura.box.t

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun TabletTrailer(id: String, close: () -> Unit) {
    if (!id.matches(Regex("[A-Za-z0-9_-]{11}"))) return
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxWidth(.92f).widthIn(max = 1100.dp).background(Color.Black).padding(12.dp)) {
            TextButton(close) { Text(t("Close")) }
            AndroidView(
                factory = { context ->
                    WebView(context).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        webViewClient = WebViewClient()
                    }
                },
                modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f),
                onRelease = { web -> web.stopLoading(); web.destroy() },
                update = { web ->
                    if (web.tag != id) {
                        web.tag = id
                        val referer = "https://${web.context.packageName}/"
                        web.loadUrl("https://www.youtube.com/embed/$id?autoplay=1&playsinline=1",
                            mapOf("Referer" to referer))
                    }
                },
            )
        }
    }
}
