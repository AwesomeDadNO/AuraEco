package com.aura.amp.data

import com.aura.amp.i18n.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.aura.amp.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Foreground service that works through [DownloadManager]'s queue one song at a time, showing progress in a
 * notification. Running as a foreground service keeps downloads going while the user is elsewhere in the app or
 * has left it; it stops itself when the queue is empty.
 */
class DownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var worker: Job? = null
    private var batchDone = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification("Preparing downloads…", null, 0f), type)
        if (worker?.isActive != true) {
            DownloadManager.init(this)
            batchDone = 0
            worker = scope.launch { runQueue() }
        }
        return START_STICKY
    }

    private suspend fun runQueue() {
        while (true) {
            val track = DownloadManager.nextQueued() ?: break
            val remaining = DownloadManager.queue.value.size
            val label = "${track.title} – ${track.artist}"
            notify(label, "${batchDone + 1} of ${batchDone + remaining}", 0f)
            DownloadManager.setProgress(track.id, 0f)
            var lastPct = -1
            val ok = DownloadManager.performDownload(this, track) { f ->
                DownloadManager.setProgress(track.id, f)
                val pct = (f * 100).toInt()
                if (pct != lastPct && pct % 5 == 0) {
                    lastPct = pct
                    notify(label, "${batchDone + 1} of ${batchDone + DownloadManager.queue.value.size}", f)
                }
            }
            DownloadManager.trackFinished(this, track.id, ok)
            batchDone++
        }
        // Decide on the main thread (where onStartCommand runs) so a download queued right now is never dropped.
        withContext(Dispatchers.Main) {
            if (DownloadManager.nextQueued() != null) {
                worker = scope.launch { runQueue() }
            } else {
                val failed = DownloadManager.failed.value.size
                ServiceCompat.stopForeground(this@DownloadService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                if (batchDone > 0) showDone(batchDone - failed, failed)
                stopSelf()
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // --- Notifications -----------------------------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
                        description = tr("Progress of songs downloading for offline listening")
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun buildNotification(title: String, counter: String?, progress: Float): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (counter != null) "Downloading $counter" else "AURA AMP")
            .setContentText(title)
            .setProgress(100, (progress * 100).toInt(), counter == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .build()

    private fun notify(title: String, counter: String, progress: Float) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try { nm.notify(NOTIFICATION_ID, buildNotification(title, counter, progress)) } catch (_: SecurityException) {}
    }

    private fun showDone(ok: Int, failed: Int) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val text = if (failed > 0) tr("%s downloaded, %s failed", ok, failed) else "$ok ${if (ok == 1) "song" else "songs"} ready offline"
        val n = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(tr("Downloads complete"))
            .setContentText(text)
            .setAutoCancel(true)
            .setSilent(true)
            .setContentIntent(openAppIntent())
            .build()
        try { nm.notify(DONE_NOTIFICATION_ID, n) } catch (_: SecurityException) {}
    }

    companion object {
        private const val CHANNEL_ID = "aura_downloads"
        private const val NOTIFICATION_ID = 4711
        private const val DONE_NOTIFICATION_ID = 4712
    }
}
