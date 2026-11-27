package no.aura.launcher

import android.accessibilityservice.AccessibilityService
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class AuraHomeService : AccessibilityService() {
    private var armed = false
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { armed = false }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) armed = true
            return armed
        }
        if (event.action != KeyEvent.ACTION_UP || !armed) return false
        armed = false
        if (event.isCanceled) return true
        return runCatching {
            startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
    }
}

@Composable
internal fun HomeSettings() {
    val context = LocalContext.current
    val role = remember(context) { if (Build.VERSION.SDK_INT >= 29) context.getSystemService(RoleManager::class.java) else null }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val state by owner.lifecycle.currentStateFlow.collectAsState()
    var result by remember { mutableIntStateOf(0) }
    val requester = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result++ }
    val status = remember(state, result) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val enabled = manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.name == AuraHomeService::class.java.name }
        val held = if (Build.VERSION.SDK_INT >= 29) role?.isRoleHeld(RoleManager.ROLE_HOME) == true else false
        held to enabled
    }
    var notice by remember { mutableStateOf<String?>(null) }
    fun openSettings(action: String) = runCatching { context.startActivity(Intent(action)); true }.getOrDefault(false)

    Text(if (status.first) "AuraOS er valgt som hjemapp." else "Velg AuraOS som standard hjemapp i Android.")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Velg hjemapp") {
            val requested = Build.VERSION.SDK_INT >= 29 && role?.isRoleAvailable(RoleManager.ROLE_HOME) == true &&
                runCatching { requester.launch(role.createRequestRoleIntent(RoleManager.ROLE_HOME)); true }.getOrDefault(false)
            if (!requested && !openSettings(Settings.ACTION_HOME_SETTINGS)) notice = "Denne enheten åpnet ikke valg av hjemapp."
        }
        Pill("Androids hjeminnstillinger") {
            if (!openSettings(Settings.ACTION_HOME_SETTINGS)) notice = "Denne enheten åpnet ikke hjeminnstillingene."
        }
    }
    Text(if (status.second) "AuraOS Hjem-knapp er aktivert." else "Hjem-knapp via Tilgjengelighet er av.")
    Text("Hjem-knappen fungerer via denne snarveien når enheten sender knappetrykket til tjenesten.")
    Pill("Åpne tilgjengelighetsinnstillinger") {
        if (!openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)) notice = "Kunne ikke åpne tilgjengelighetsinnstillingene."
    }
    notice?.let { Text(it) }
}
