package com.aura.amp

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import com.aura.amp.data.AuraNotificationManager
import com.aura.amp.data.DownloadManager
import com.aura.amp.repository.SpotifyAuthManager
import com.aura.amp.ui.theme.AuraAmpTheme
import com.aura.amp.ui.screens.MainScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val scope = CoroutineScope(Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DownloadManager.init(applicationContext)
        AuraNotificationManager.init(applicationContext)
        com.aura.amp.player.AuraEqualizerManager.init(applicationContext)
        SpotifyAuthManager.init(applicationContext)
        com.aura.amp.ui.theme.AuraPalette.init(applicationContext)
        com.aura.amp.repository.PhotoBackup.schedule(applicationContext)
        com.aura.amp.repository.PhotoBackup.runNow(applicationContext)

        // Request System Notification permission on Android 13+ (SDK 33)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 101)
            }
        }

        handleIntent(intent)
        
        setContent {
            AuraAmpTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainScreen()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        com.aura.amp.repository.AuraSyncManager.syncIfStale(applicationContext)
        scope.launch {
            AuraNotificationManager.checkFollowedArtistsNewReleases(applicationContext)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AuraWidgetEngine.EXTRA_OPEN_PLAYER, false) == true) {
            AuraWidgetEngine.requestOpenPlayer()
            intent.removeExtra(AuraWidgetEngine.EXTRA_OPEN_PLAYER)
        }
        val uri = intent?.data
        if (uri != null && uri.scheme == "auraamp" && uri.host == "spotify") {
            val code = uri.getQueryParameter("code")
            if (!code.isNullOrBlank()) {
                val state = uri.getQueryParameter("state")
                scope.launch {
                    SpotifyAuthManager.handleOAuthCallback(applicationContext, code, state)
                }
            }
        }
    }
}
