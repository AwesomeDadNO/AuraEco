package com.aura.amp

import com.aura.amp.i18n.tr

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.os.Message
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import com.aura.amp.repository.sources.AppleMusicSource
import org.json.JSONObject

/**
 * Gets an Apple Music *Music User Token* through MusicKit JS (Apple's web sign-in), since Apple's native MusicKit for
 * Android SDK is a separate manual download. The token is stored encrypted by [AppleMusicSource]; the activity
 * finishes with RESULT_OK on success. Apple's sign-in opens as a popup window, which is hosted as a child WebView.
 */
class AppleMusicAuthActivity : Activity() {
    private lateinit var root: FrameLayout
    private var popup: WebView? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val devToken = AppleMusicSource.developerToken
        if (devToken.isBlank()) {
            Toast.makeText(this, tr("Apple Music is not set up in this build"), Toast.LENGTH_LONG).show()
            finish(); return
        }
        root = FrameLayout(this)
        val web = WebView(this).apply { configure(settings) }
        root.addView(web, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)

        web.addJavascriptInterface(Bridge(), "AuraApple")
        web.webViewClient = WebViewClient()
        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(view: WebView, isDialog: Boolean, isUserGesture: Boolean, resultMsg: Message): Boolean {
                val child = WebView(this@AppleMusicAuthActivity).apply { configure(settings) }
                child.webViewClient = WebViewClient()
                child.webChromeClient = object : WebChromeClient() {
                    override fun onCloseWindow(window: WebView) = closePopup()
                }
                root.addView(child, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                popup = child
                (resultMsg.obj as WebView.WebViewTransport).webView = child
                resultMsg.sendToTarget()
                return true
            }
        }
        web.loadDataWithBaseURL("https://aura-amp.app/apple-music-auth", page(devToken), "text/html", "utf-8", null)
    }

    private fun configure(s: WebSettings) {
        s.javaScriptEnabled = true
        s.domStorageEnabled = true
        s.javaScriptCanOpenWindowsAutomatically = true
        s.setSupportMultipleWindows(true)
    }

    private fun closePopup() {
        popup?.let { root.removeView(it); it.destroy() }
        popup = null
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (popup != null) closePopup() else super.onBackPressed()
    }

    private inner class Bridge {
        @JavascriptInterface
        fun onToken(token: String) = runOnUiThread {
            if (token.isBlank()) return@runOnUiThread
            AppleMusicSource.saveUserToken(applicationContext, token)
            setResult(RESULT_OK)
            finish()
        }

        @JavascriptInterface
        fun onError(message: String) = runOnUiThread {
            Toast.makeText(this@AppleMusicAuthActivity, "Apple Music: $message", Toast.LENGTH_LONG).show()
        }
    }

    private fun page(devToken: String) = """
        <!doctype html><html><head>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <script src="https://js-cdn.music.apple.com/musickit/v3/musickit.js" async></script>
        <style>
          body{background:#12141c;color:#fff;font-family:sans-serif;display:flex;flex-direction:column;
               align-items:center;justify-content:center;height:100vh;margin:0;text-align:center;padding:24px;box-sizing:border-box}
          button{background:#fa2d48;color:#fff;border:0;border-radius:12px;padding:14px 28px;font-size:16px;font-weight:bold}
          button:disabled{opacity:.5} p{color:#aab}
        </style></head><body>
        <h2>Connect Apple Music</h2>
        <p id="s">AURA AMP reads your playlists and library songs and plays them through Deezer.</p>
        <button id="b" disabled>Sign in with Apple Music</button>
        <script>
          const s = document.getElementById('s'), b = document.getElementById('b');
          let mk = null;
          document.addEventListener('musickitloaded', async () => {
            try {
              mk = await MusicKit.configure({ developerToken: ${JSONObject.quote(devToken)},
                                              app: { name: 'AURA AMP', build: '${BuildConfig.VERSION_NAME}' } });
              b.disabled = false;
            } catch (e) { s.textContent = 'MusicKit failed to start'; AuraApple.onError(String(e && e.message || e)); }
          });
          b.onclick = async () => {
            try { const t = await mk.authorize(); if (t) AuraApple.onToken(t); }
            catch (e) { AuraApple.onError(String(e && e.message || e)); }
          };
        </script></body></html>
    """.trimIndent()
}
