package com.aura.amp.repository

import com.aura.amp.i18n.tr

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import com.aura.amp.data.UserPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Photo backup: the phone's photos and videos go to AuraCore, into this profile, where AuraGuard encrypts them and
 * the TV can show them. New pictures are sent by a background job (on Wi-Fi unless the user allows mobile data).
 * Each picture's id is the SHA-256 of its bytes, so nothing is sent twice and AuraCore checks it arrived whole.
 */
object PhotoBackup {
    data class Status(val running: Boolean = false, val sent: Int = 0, val pending: Int = 0, val lastRunAt: Long = 0, val message: String? = null)

    private const val PREFS = "aura_photo_backup"
    private const val JOB_ID = 47_133
    private const val MAX_BYTES = 64L shl 20
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var running: Job? = null

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun isEnabled(c: Context) = prefs(c).getBoolean("enabled", false)
    fun wifiOnly(c: Context) = prefs(c).getBoolean("wifi_only", true)

    val permissions: Array<String> get() = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

    fun hasPermission(c: Context) = permissions.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED } ||
        (Build.VERSION.SDK_INT >= 34 && c.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == PackageManager.PERMISSION_GRANTED)

    fun setEnabled(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("enabled", on).apply()
        schedule(c)
        if (on) runNow(c)
    }

    fun setWifiOnly(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("wifi_only", on).apply()
        schedule(c)
    }

    /** The background job: every hour while the phone has the right network. */
    fun schedule(c: Context) {
        val jobs = c.getSystemService(JobScheduler::class.java) ?: return
        if (!isEnabled(c)) { jobs.cancel(JOB_ID); return }
        val info = JobInfo.Builder(JOB_ID, ComponentName(c, PhotoBackupJob::class.java))
            .setRequiredNetworkType(if (wifiOnly(c)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(TimeUnit.HOURS.toMillis(1))
            .setPersisted(c.checkSelfPermission("android.permission.RECEIVE_BOOT_COMPLETED") == PackageManager.PERMISSION_GRANTED)
            .build()
        runCatching { jobs.schedule(info) }
    }

    fun runNow(c: Context, done: (() -> Unit)? = null) {
        val app = c.applicationContext
        scope.launch { runOnce(app); done?.invoke() }
    }

    private data class Item(val uri: Uri, val added: Long, val taken: Long, val name: String, val mime: String, val size: Long, val video: Boolean)

    /** Sends every picture added since the last run. Safe to call often; only one run at a time. */
    suspend fun runOnce(c: Context): Boolean = lock.withLock {
        if (!isEnabled(c)) return@withLock true
        val base = UserPreferences.getAuraCoreServerUrl(c).trim().trimEnd('/')
        val token = UserPreferences.getAuraCoreAccessToken(c)
        if (base.isBlank() || token.isBlank()) { _status.value = _status.value.copy(message = tr("Connect to AuraCore first.")); return@withLock false }
        if (!hasPermission(c)) { _status.value = _status.value.copy(message = tr("AuraAmp needs access to your photos.")); return@withLock false }
        if (wifiOnly(c) && c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false) {
            _status.value = _status.value.copy(message = tr("Waiting for Wi-Fi.")); return@withLock true
        }
        AuraCoreTls.load(c)
        val since = prefs(c).getLong("cursor", 0)
        val items = (query(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false, since) +
            query(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, since)).sortedBy { it.added }
        var sent = 0
        _status.value = Status(running = true, pending = items.size, lastRunAt = _status.value.lastRunAt)
        for ((i, item) in items.withIndex()) {
            val ok = runCatching { send(c, base, token, item) }.getOrDefault(false)
            if (!ok) {
                _status.value = Status(false, sent, items.size - i, System.currentTimeMillis(), "Stopped: AuraCore does not answer. Trying again later.")
                return@withLock false
            }
            sent++
            prefs(c).edit().putLong("cursor", item.added).apply()
            _status.value = _status.value.copy(sent = sent, pending = items.size - i - 1)
        }
        val total = prefs(c).getInt("total", 0) + sent
        prefs(c).edit().putInt("total", total).apply()
        _status.value = Status(false, total, 0, System.currentTimeMillis(), if (items.isEmpty()) "Everything is backed up." else tr("%s new sent.", sent))
        true
    }

    fun totalSent(c: Context) = prefs(c).getInt("total", 0)

    private fun query(c: Context, collection: Uri, video: Boolean, since: Long): List<Item> {
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.SIZE)
        val out = mutableListOf<Item>()
        runCatching {
            c.contentResolver.query(collection, cols, "${MediaStore.MediaColumns.DATE_ADDED} > ?", arrayOf(since.toString()),
                "${MediaStore.MediaColumns.DATE_ADDED} ASC")?.use { cur ->
                while (cur.moveToNext()) {
                    val size = cur.getLong(5)
                    val mime = cur.getString(4).orEmpty().lowercase()
                    if (size <= 0 || size > MAX_BYTES || mime !in SUPPORTED) continue
                    out += Item(ContentUris.withAppendedId(collection, cur.getLong(0)), cur.getLong(1), cur.getLong(2),
                        cur.getString(3).orEmpty(), mime, size, video)
                }
            }
        }
        return out
    }

    private val SUPPORTED = setOf("image/jpeg", "image/png", "image/heic", "image/heif", "image/webp", "image/gif", "video/mp4", "video/quicktime")

    private fun send(c: Context, base: String, token: String, item: Item): Boolean {
        val bytes = c.contentResolver.openInputStream(item.uri)?.use { it.readBytes() } ?: return true // gone since: skip
        val id = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val profileId = UserPreferences.getAuraCoreProfileId(c)
        val conn = (URL("$base/api/v1/photos").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 60_000
            doOutput = true
            setFixedLengthStreamingMode(bytes.size)
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", profileId)
            setRequestProperty("Content-Type", item.mime)
            setRequestProperty("X-Aura-Photo-Id", id)
            setRequestProperty("X-Aura-Taken-At", (if (item.taken > 0) item.taken else item.added * 1000).toString())
            setRequestProperty("X-Aura-Name", item.name.take(200))
        }
        conn.outputStream.use { it.write(bytes) }
        val code = conn.responseCode
        val reply = runCatching { (if (code < 400) conn.inputStream else conn.errorStream)?.bufferedReader()?.readText() }.getOrNull().orEmpty()
        conn.disconnect()
        if (code == 415 || code == 413) return true // AuraCore will not keep it: move on
        if (code !in 200..299) return false
        // AuraCore cannot read HEIC, WebP or video: send the phone's own thumbnail for the TV's grid.
        if (code == 201 && reply.contains("\"thumb\":false")) runCatching { sendThumb(c, base, token, id, item) }
        return true
    }

    private fun sendThumb(c: Context, base: String, token: String, id: String, item: Item) {
        if (Build.VERSION.SDK_INT < 29) return
        val bitmap = c.contentResolver.loadThumbnail(item.uri, Size(360, 360), null)
        val jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 78, it) }.toByteArray()
        val conn = (URL("$base/api/v1/photos/$id/thumb").openConnection() as HttpURLConnection).apply {
            requestMethod = "PUT"
            connectTimeout = 8_000
            readTimeout = 15_000
            doOutput = true
            setRequestProperty("Authorization", "Bearer $token")
            setRequestProperty("X-Profile-ID", UserPreferences.getAuraCoreProfileId(c))
            setRequestProperty("Content-Type", "image/jpeg")
        }
        conn.outputStream.use { it.write(jpeg) }
        conn.responseCode
        conn.disconnect()
    }
}

/** The hourly background run of [PhotoBackup]. */
class PhotoBackupJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            val ok = PhotoBackup.runOnce(applicationContext)
            jobFinished(params, !ok)
        }
        return true
    }
    override fun onStopJob(params: JobParameters) = true
}
