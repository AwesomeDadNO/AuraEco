package com.aura.amp

import com.aura.amp.i18n.tr

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Foreground service active while AuraPlay is casting to a TV or other Aura device.
 *
 * When the phone hands playback off to the TV, local audio pauses — without this service Android's
 * power-saving / Doze / Cached App Freezer quickly suspends the process and Wi-Fi radio, breaking
 * [AuraPlayMediaServer] (local file streaming) and AuraConnect's control/state channel.
 *
 * Holding a foreground notification + PARTIAL_WAKE_LOCK + low-latency WifiLock keeps local streaming
 * and AuraPlay sync rock-solid even with the screen off, and releases everything immediately when
 * casting stops.
 */
class AuraPlayCastService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observer: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY -> {
                AuraConnectManager.togglePlay()
                return START_STICKY
            }
            ACTION_NEXT -> {
                AuraConnectManager.next()
                return START_STICKY
            }
            ACTION_STOP -> {
                AuraConnectManager.playOnPhone()
                stopSelfCleanly()
                return START_NOT_STICKY
            }
        }

        createChannel()
        val device = AuraConnectManager.connectedTo.value
        val remote = AuraConnectManager.remote.value
        val notification = buildNotification(device?.name ?: "TV", remote)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        } else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!AuraConnectManager.isCasting) {
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        acquireLocks()
        startObserving()
        return START_STICKY
    }

    private fun startObserving() {
        if (observer?.isActive == true) return
        observer = scope.launch {
            combine(AuraConnectManager.connectedTo, AuraConnectManager.remote) { dev, state -> dev to state }
                .collect { (dev, state) ->
                    if (dev == null) {
                        stopSelfCleanly()
                    } else {
                        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                        try {
                            nm.notify(NOTIFICATION_ID, buildNotification(dev.name, state))
                        } catch (_: SecurityException) {}
                    }
                }
        }
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AuraAmp:AuraPlayCast")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching {
            if (wakeLock?.isHeld != true) wakeLock?.acquire()
        }

        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "AuraAmp:AuraPlayWifi")?.apply {
                setReferenceCounted(false)
            }
        }
        runCatching {
            if (wifiLock?.isHeld != true) wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        runCatching { if (wifiLock?.isHeld == true) wifiLock?.release() }
    }

    private fun stopSelfCleanly() {
        observer?.cancel()
        observer = null
        releaseLocks()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        observer?.cancel()
        scope.cancel()
        releaseLocks()
        super.onDestroy()
    }

    // --- Notification ------------------------------------------------------------------------------------------

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "AuraPlay Casting", NotificationManager.IMPORTANCE_LOW).apply {
                        description = tr("Keeps AuraPlay connected and streams local files to your TV")
                        setShowBadge(false)
                    }
                )
            }
        }
    }

    private fun openAppIntent(): PendingIntent = PendingIntent.getActivity(
        this, 0,
        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun serviceAction(action: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this, requestCode,
        Intent(this, AuraPlayCastService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun buildNotification(deviceName: String, state: AuraConnectManager.RemoteState?): Notification {
        val trackText = when {
            state != null && state.title.isNotBlank() && state.artist.isNotBlank() -> "${state.title} – ${state.artist}"
            state != null && state.title.isNotBlank() -> state.title
            else -> tr("Connected · streaming local files")
        }
        val playing = state?.playing == true
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle(tr("AuraPlay · %s", deviceName))
            .setContentText(trackText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent())
            .addAction(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                serviceAction(ACTION_TOGGLE_PLAY, 1),
            )
            .addAction(
                android.R.drawable.ic_media_next,
                "Next",
                serviceAction(ACTION_NEXT, 2),
            )
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Stop",
                serviceAction(ACTION_STOP, 3),
            )
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "aura_play_cast"
        private const val NOTIFICATION_ID = 4721
        private const val ACTION_TOGGLE_PLAY = "com.aura.amp.action.AURAPLAY_TOGGLE_PLAY"
        private const val ACTION_NEXT = "com.aura.amp.action.AURAPLAY_NEXT"
        private const val ACTION_STOP = "com.aura.amp.action.AURAPLAY_STOP"

        fun start(context: Context) {
            val app = context.applicationContext
            runCatching {
                ContextCompat.startForegroundService(app, Intent(app, AuraPlayCastService::class.java))
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            runCatching {
                app.stopService(Intent(app, AuraPlayCastService::class.java))
            }
        }
    }
}
