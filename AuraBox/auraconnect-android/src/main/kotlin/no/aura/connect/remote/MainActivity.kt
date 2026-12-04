package no.aura.connect.remote

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import no.aura.box.jvm.AndroidEnv
import no.aura.box.jvm.AuraRemoteApp
import no.aura.box.jvm.JvmExtensions
import no.aura.cortex.AuraConnect

class MainActivity : ComponentActivity() {
    private var hasLocalNetwork by mutableStateOf(false)
    private val requestNetwork = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        hasLocalNetwork = checkLocalNetwork()
    }
    private val runtime by lazy {
        JvmExtensions(AndroidEnv(applicationContext, "AuraConnect · ${Build.MODEL}", AuraConnect.DeviceType.PHONE) { hasLocalNetwork })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        hasLocalNetwork = checkLocalNetwork()
        setContent {
            AuraRemoteApp(runtime, hasLocalNetwork) {
                if (Build.VERSION.SDK_INT >= 37) requestNetwork.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        hasLocalNetwork = checkLocalNetwork()
    }

    private fun checkLocalNetwork() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}
