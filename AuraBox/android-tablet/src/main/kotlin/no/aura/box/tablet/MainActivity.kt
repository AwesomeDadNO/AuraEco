package no.aura.box.tablet

import no.aura.box.t
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import no.aura.box.*
import no.aura.box.jvm.AndroidEnv
import no.aura.box.jvm.JvmExtensions
import no.aura.box.storage.AndroidKeystoreStorage
import no.aura.connect.model.Platform
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {
    private var qrReceiver: ((Result<String?>) -> Unit)? = null
    private val qrLauncher = registerForActivityResult(com.journeyapps.barcodescanner.ScanContract()) { result ->
        val receiver = qrReceiver
        qrReceiver = null
        val denied = result.originalIntent?.getBooleanExtra(com.google.zxing.client.android.Intents.Scan.MISSING_CAMERA_PERMISSION, false) == true
        receiver?.invoke(if (denied) Result.failure(no.aura.corelink.QrCameraPermissionRequired()) else Result.success(result.contents))
    }

    private suspend fun scanCoreQr(): String? = kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        if (qrReceiver != null) {
            continuation.resumeWith(Result.failure(IllegalStateException("QR scanner is already open")))
        } else {
            val receiver: (Result<String?>) -> Unit = { if (continuation.isActive) continuation.resumeWith(it) }
            qrReceiver = receiver
            continuation.invokeOnCancellation { if (qrReceiver === receiver) qrReceiver = null }
            try {
                qrLauncher.launch(com.journeyapps.barcodescanner.ScanOptions()
                    .setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                    .setPrompt("Scan the pairing QR code in AuraCore")
                    .setBeepEnabled(false).setBarcodeImageEnabled(false))
            } catch (error: Exception) {
                if (qrReceiver === receiver) qrReceiver = null
                if (continuation.isActive) continuation.resumeWith(Result.failure(error))
            }
        }
    }

    private var localNetworkAccess by mutableStateOf(false)
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        localNetworkAccess = canUseLocalNetwork()
    }

    private fun canUseLocalNetwork(): Boolean = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        localNetworkAccess = canUseLocalNetwork()
    }

    private val homeRequests = androidx.compose.runtime.mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // AuraStore's developer switch (local plugins): build with -Paura.developer=true.
        no.aura.box.AuraStoreDeveloper.available = BuildConfig.AURA_DEVELOPER
        enableEdgeToEdge()
        var platform: TabletPlatform? = null
        val locationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            platform?.onLocationPermission(granted)
        }
        val homeRole = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {}
        localNetworkAccess = canUseLocalNetwork()
        val activePlatform = TabletPlatform(applicationContext,
            qrScanner = { scanCoreQr() },
            localNetworkAccess = { localNetworkAccess },
            requestLocalNetwork = {
                if (!canUseLocalNetwork()) localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            },
            requestLocation = { locationPermission.launch(Manifest.permission.ACCESS_COARSE_LOCATION) },
            requestHome = {
                val requested = androidRequestHomeRole(this)?.let { runCatching { homeRole.launch(it) }.isSuccess } == true
                requested || openAndroidHomeSettings(this)
            })
        platform = activePlatform
        val prefs = getSharedPreferences("aurabox_location", MODE_PRIVATE)
        if (!activePlatform.hasLocationPermission && !prefs.getBoolean("asked", false)) {
            prefs.edit().putBoolean("asked", true).apply()
            activePlatform.requestLocationPermission()
        }
        setContent { AuraBoxApp(activePlatform, homeRequest = homeRequests.intValue) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.hasCategory(Intent.CATEGORY_HOME)) homeRequests.intValue++
    }
}

/** Plain settings in SharedPreferences; secrets encrypted with a key held in the Android Keystore. */
private class TabletStore(context: Context) : KeyValueStore {
    private val prefs = context.getSharedPreferences("aurabox", Context.MODE_PRIVATE)
    private val secure = AndroidKeystoreStorage(context, "aurabox")
    override fun get(key: String): String? = prefs.getString(key, null)
    override fun put(key: String, value: String?) { prefs.edit().apply { if (value == null) remove(key) else putString(key, value) }.apply() }
    override fun getSecret(key: String): String? = secure.get(key)
    override fun putSecret(key: String, value: String?) { if (value == null) secure.remove(key) else secure.put(key, value) }
}

private class TabletApps(private val context: Context, private val requestHome: () -> Boolean) : AppCatalog {
    override val supportsDefaultHome = true
    override fun requestDefaultHome() = requestHome()

    private fun category(info: android.content.pm.ApplicationInfo): String = if (Build.VERSION.SDK_INT < 26) {
        if (info.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME != 0) "Games" else "Other"
    } else when (info.category) {
        android.content.pm.ApplicationInfo.CATEGORY_GAME -> "Games"
        android.content.pm.ApplicationInfo.CATEGORY_AUDIO -> "Music"
        android.content.pm.ApplicationInfo.CATEGORY_VIDEO -> "Video"
        android.content.pm.ApplicationInfo.CATEGORY_IMAGE -> "Photos"
        android.content.pm.ApplicationInfo.CATEGORY_SOCIAL -> "Social"
        android.content.pm.ApplicationInfo.CATEGORY_NEWS -> "News"
        android.content.pm.ApplicationInfo.CATEGORY_MAPS -> "Maps"
        android.content.pm.ApplicationInfo.CATEGORY_PRODUCTIVITY -> "Productivity"
        else -> "Other"
    }
    override suspend fun list(): List<AppEntry> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        pm.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.packageName != context.packageName }
            .map { info ->
                val icon = runCatching {
                    val d = info.loadIcon(pm)
                    val size = 144
                    Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888).also { b ->
                        d.setBounds(0, 0, size, size); d.draw(Canvas(b))
                    }.asImageBitmap()
                }.getOrNull()
                AppEntry(info.activityInfo.packageName, info.loadLabel(pm).toString(), icon, category(info.activityInfo.applicationInfo))
            }
            .distinctBy { it.id }
            .sortedBy { it.label.lowercase() }
    }

    override fun launch(id: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(id) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}

private class TabletPlatform(
    private val app: Context,
    private val qrScanner: suspend () -> String?,
    private val requestLocation: () -> Unit,
    private val localNetworkAccess: () -> Boolean,
    private val requestLocalNetwork: () -> Unit,
    requestHome: () -> Boolean,
) : AuraPlatform {
    override val hasLocalNetworkAccess get() = localNetworkAccess()
    override fun requestLocalNetworkAccess() = requestLocalNetwork()
    @androidx.compose.runtime.Composable
    override fun ProfilePhotoPicker(onPhoto: (ByteArray) -> Unit) = no.aura.box.AndroidProfilePhotoPicker(onPhoto)
    override val device = Device.TABLET
    override val supportsEmbeddedTrailers = true
    @androidx.compose.runtime.Composable
    override fun EmbeddedTrailer(videoId: String, close: () -> Unit) = TabletTrailer(videoId, close)
    override val store: KeyValueStore = TabletStore(app)
    // A tablet is touched; a Chromebook or a tablet with a mouse still works, rows just have no arrows.
    override val hasMouse = app.packageManager.hasSystemFeature("android.hardware.type.pc")
    override val apps: AppCatalog = TabletApps(app, requestHome)
    override val auraAmp = no.aura.box.AndroidAuraAmpCompanion(app)
    // AuraBox integrations for AuraCore, AuraSync and video.
    override val extensions: AuraExtensions = JvmExtensions(AndroidEnv(app,
        if (app.resources.configuration.smallestScreenWidthDp >= 600) "AuraBox tablet" else "AuraBox phone",
        // Android AuraBox uses the existing AuraBox peer role at any screen size.
        Platform.ANDROID, localNetworkAccess, qrScanner))
    override val locationSupported = true
    private var permissionResult by mutableStateOf<Boolean?>(null)
    override val locationPermissionResult: Boolean? get() = permissionResult
    override fun requestLocationPermission(): Boolean {
        if (hasLocationPermission) { permissionResult = true; return true }
        permissionResult = null
        requestLocation()
        return false
    }
    fun onLocationPermission(granted: Boolean) { permissionResult = granted }
    override val notAvailable = listOf(
        t("Live and TV channels (the Android TV program guide does not exist on tablets)."),
        t("Multiple profiles (AuraBox has one profile)."),
    )

    val hasLocationPermission: Boolean
        get() = app.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override suspend fun deviceLocation(): Pair<Double, Double>? {
        if (!hasLocationPermission) return null
        val lm = app.getSystemService(LocationManager::class.java) ?: return null
        val providers = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }?.let { return it.latitude to it.longitude }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val provider = providers.firstOrNull { it == LocationManager.NETWORK_PROVIDER || it == "fused" } ?: return null
        return withTimeoutOrNull(8_000) {
            suspendCancellableCoroutine { cont ->
                val cancel = android.os.CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                runCatching {
                    lm.getCurrentLocation(provider, cancel, app.mainExecutor) { loc ->
                        if (cont.isActive) cont.resume(loc?.let { it.latitude to it.longitude })
                    }
                }.onFailure { if (cont.isActive) cont.resume(null) }
            }
        }
    }

    // The same Android system fonts as on the TV.
    override fun genreFont(typeface: String, bold: Boolean, italic: Boolean): FontFamily = FontFamily(
        Typeface.create(typeface, when {
            bold && italic -> Typeface.BOLD_ITALIC
            bold -> Typeface.BOLD
            italic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }),
    )
}
