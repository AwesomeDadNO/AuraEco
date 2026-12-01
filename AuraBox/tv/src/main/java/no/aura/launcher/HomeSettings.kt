package no.aura.launcher

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import no.aura.box.androidHomePackage
import no.aura.box.androidHomeRoleHeld
import no.aura.box.androidRequestHomeRole
import no.aura.box.openAndroidHomeSettings
import no.aura.box.t

private const val OPEN_AT_STARTUP = "open_at_startup"
private const val LAST_STARTUP_BOOT = "last_startup_boot"
private fun homePreferences(context: Context) = context.getSharedPreferences("aura_home_settings", Context.MODE_PRIVATE)
private fun bootCount(context: Context) = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
private fun opensAtStartup(context: Context) =
    homePreferences(context).getBoolean(OPEN_AT_STARTUP, androidHomeRoleHeld(context))

class AuraHomeService : AccessibilityService() {
    private var armed = false
    private val handler = Handler(Looper.getMainLooper())
    private val openAfterBoot = Runnable {
        val boot = bootCount(this)
        val prefs = homePreferences(this)
        if (boot >= 0 && prefs.getInt(LAST_STARTUP_BOOT, -1) != boot && opensAtStartup(this) &&
            androidHomePackage(this) != packageName && openHome()
        ) {
            prefs.edit().putInt(LAST_STARTUP_BOOT, boot).apply()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // Wait briefly for the TV's own Home activity. Ignore service reconnects later in the session.
        handler.removeCallbacks(openAfterBoot)
        if (SystemClock.elapsedRealtime() < 180_000L) handler.postDelayed(openAfterBoot, 2_000L)
    }

    override fun onDestroy() {
        handler.removeCallbacks(openAfterBoot)
        super.onDestroy()
    }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() { armed = false }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (event.repeatCount == 0) armed = androidHomePackage(this) != packageName
            return armed
        }
        if (event.action != KeyEvent.ACTION_UP || !armed) return false
        armed = false
        if (event.isCanceled) return true
        return openHome()
    }

    private fun openHome(): Boolean = runCatching {
        startActivity(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
}

@Composable
internal fun HomeSettings() {
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val state by owner.lifecycle.currentStateFlow.collectAsState()
    var result by remember { mutableIntStateOf(0) }
    var setupTried by remember { mutableStateOf(false) }
    var showAdbSetup by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    val requester = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        result++
    }
    val status = remember(state, result) {
        val manager = context.getSystemService(AccessibilityManager::class.java)
        val enabled = manager.getEnabledAccessibilityServiceList(android.accessibilityservice.AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.name == AuraHomeService::class.java.name }
        val held = androidHomeRoleHeld(context)
        val routesHome = androidHomePackage(context) == context.packageName
        Triple(held, routesHome, enabled)
    }
    fun openSettings(action: String) = runCatching { context.startActivity(Intent(action)); true }.getOrDefault(false)

    val (roleHeld, routesHome, homeShortcut) = status
    Text(t(when {
        routesHome -> "Android directs Home to AuraOS."
        roleHeld -> "AuraOS has the Android Home role. The TV still resolves Home to another launcher."
        else -> "Choose AuraOS as your default Home app in Android."
    }))
    if (!routesHome) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!roleHeld) Pill(t("Set as default Home app")) {
                notice = null
                setupTried = true
                val requested = androidRequestHomeRole(context)?.let { intent ->
                    runCatching { requester.launch(intent) }.isSuccess
                } == true
                if (!requested && !openAndroidHomeSettings(context)) {
                    notice = t("Could not open Android Home settings.")
                }
            }
            Pill(t("Android Home settings")) {
                notice = null
                setupTried = true
                if (!openAndroidHomeSettings(context)) notice = t("Could not open Android Home settings.")
            }
        }
        if (setupTried || roleHeld) {
            Pill(t("Set up Home with ADB")) { showAdbSetup = !showAdbSetup }
            if (showAdbSetup) {
                Text(t("If the TV does not offer a Home app choice, run this from a computer connected to the TV with ADB."))
                Text("adb shell cmd package set-home-activity --user current ${context.packageName}")
            }
        }
        val startupEnabled = remember(context, state, result, roleHeld) { mutableStateOf(opensAtStartup(context)) }
        Pill(t(if (startupEnabled.value) "Turn off automatic startup" else "Open AuraOS at startup")) {
            startupEnabled.value = !startupEnabled.value
            homePreferences(context).edit().putBoolean(OPEN_AT_STARTUP, startupEnabled.value)
                .putInt(LAST_STARTUP_BOOT, bootCount(context)).apply()
            if (startupEnabled.value && !homeShortcut) openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        }
        if (startupEnabled.value) Text(t(if (homeShortcut)
            "AuraOS will open when the TV restarts." else "Enable the AuraOS accessibility service to open AuraOS at startup."))
        Text(t(if (homeShortcut) "Home button shortcut is on." else "Home button shortcut is off."))
        Pill(t("Open accessibility settings")) {
            if (!openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS)) notice = t("Could not open accessibility settings.")
        }
    }
    notice?.let { Text(it) }
}
