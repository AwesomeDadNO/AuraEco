package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import android.app.Activity
import com.aura.amp.ui.theme.*
import android.app.AlarmManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Environment
import android.view.ViewGroup
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import coil.compose.AsyncImage
import com.aura.amp.player.AudioPlayerManager
import com.aura.amp.player.RepeatMode
import com.aura.amp.ui.theme.AuraBorderGlass
import com.aura.amp.ui.theme.AuraNavActiveBtn
import com.aura.amp.ui.theme.AuraNavPill
import com.aura.amp.ui.theme.AuraOrange
import kotlinx.coroutines.delay
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SleepIcon(tint: Color = Color.White, modifier: Modifier = Modifier.size(22.dp)) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val strokeWidth = 2.dp.toPx()

        // Bed frame
        val bedPath = androidx.compose.ui.graphics.Path().apply {
            moveTo(w * 0.10f, h * 0.75f)
            lineTo(w * 0.90f, h * 0.75f)
            moveTo(w * 0.20f, h * 0.75f)
            lineTo(w * 0.20f, h * 0.45f)
            quadraticTo(w * 0.35f, h * 0.38f, w * 0.50f, h * 0.48f)
            lineTo(w * 0.85f, h * 0.48f)
            lineTo(w * 0.85f, h * 0.75f)
        }
        drawPath(bedPath, color = tint, style = Stroke(width = strokeWidth, cap = StrokeCap.Round))

        // Crescent moon
        val moonCenter = Offset(w * 0.72f, h * 0.26f)
        drawCircle(color = tint, radius = 3.5.dp.toPx(), center = moonCenter)
    }
}

@Composable
fun BedsideScreen(onClose: () -> Unit) {
    val context = LocalContext.current
    val activity = context as? Activity

    // Manage Screen Brightness (Full 1.0f at start, dim to 10% after 30 sec)
    var userTouchTick by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var isDimmed by remember { mutableStateOf(false) }

    LaunchedEffect(userTouchTick) {
        setActivityBrightness(activity, 1.0f)
        isDimmed = false
        delay(30000L) // 30 seconds
        setActivityBrightness(activity, 0.10f) // Dim to 10%
        isDimmed = true
    }

    // Lock screen in landscape orientation & keep screen on
    DisposableEffect(Unit) {
        val origOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity?.window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            activity?.requestedOrientation = origOrientation
            activity?.window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setActivityBrightness(activity, -1.0f) // Reset brightness to default
        }
    }

    BackHandler { onClose() }

    // Collect Audio State
    val currentTrack by AudioPlayerManager.currentTrack.collectAsState()
    val isPlaying by AudioPlayerManager.isPlaying.collectAsState()
    val isShuffle by AudioPlayerManager.shuffle.collectAsState()
    val repeatMode by AudioPlayerManager.repeatMode.collectAsState()

    // Find Video Screensavers
    val screensaverFiles = remember { findScreensaverVideos(context) }
    var currentVideoIndex by remember { mutableIntStateOf(0) }

    // Time & Alarm State
    var timeString by remember { mutableStateOf(getFormattedTime()) }
    var alarmString by remember { mutableStateOf(getUpcomingAlarm(context)) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            timeString = getFormattedTime()
            alarmString = getUpcomingAlarm(context)
        }
    }

    // Fullscreen Layout with Tap Detector for Brightness Reset
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectTapGestures {
                    userTouchTick = System.currentTimeMillis()
                }
            }
    ) {
        // Shuffled Video Background
        if (screensaverFiles.isNotEmpty()) {
            key(currentVideoIndex) {
                val videoFile = screensaverFiles[currentVideoIndex % screensaverFiles.size]
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setVideoPath(videoFile.absolutePath)
                            setOnPreparedListener { mp ->
                                mp.isLooping = true
                                mp.setVolume(0f, 0f)
                                start()
                            }
                            setOnCompletionListener {
                                currentVideoIndex = (currentVideoIndex + 1) % screensaverFiles.size
                            }
                        }
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Diffuse Blur / Dark Overlay for contrast & OLED burn-in prevention
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            Color.Black.copy(alpha = if (isDimmed) 0.75f else 0.45f),
                            Color.Black.copy(alpha = if (isDimmed) 0.90f else 0.70f)
                        )
                    )
                )
        )

        // Close Button (Top Right)
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(16.dp)
                .size(40.dp)
                .background(Color.Black.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(Icons.Default.Close, contentDescription = tr("Exit Bedside Mode"), tint = AuraTextPrimary)
        }

        // Main 2-Column Content (Left: Album Art & Track Info, Right: Clock, Alarm & Controls)
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 36.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // LEFT HALF: Album Art, Track Title, Artist Name
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val track = currentTrack
                val coverUrl = track?.coverUrl ?: ""

                Box(
                    modifier = Modifier
                        .size(190.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF1E1E2C))
                        .border(1.5.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(20.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    if (coverUrl.isNotBlank()) {
                        AsyncImage(
                            model = coverUrl,
                            contentDescription = tr("Album Art"),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Text("🎵", fontSize = 64.sp)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = track?.title ?: tr("Nothing is playing"),
                    color = AuraTextPrimary,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = track?.artist ?: tr("Pick a song to start"),
                    color = AuraTextPrimary.copy(alpha = 0.7f),
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            Spacer(modifier = Modifier.width(28.dp))

            // RIGHT HALF: Alternating Clock, Alarm & Music Controls Dock (Identical to PlayerControlsDock)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Alternating Digital Clock (White / Orange Numbers)
                AlternatingClockDisplay(timeString = timeString)

                // Alarm Status Display
                if (alarmString.isNotBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .padding(top = 8.dp, bottom = 20.dp)
                            .background(Color.White.copy(alpha = 0.12f), RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Icon(
                            Icons.Default.Alarm,
                            contentDescription = tr("Alarm"),
                            tint = AuraOrange,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = tr("Alarm: %s", alarmString),
                            color = AuraTextPrimary.copy(alpha = 0.95f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.height(20.dp))
                }

                // Music Controller Dock - Identical styling to PlayerControlsDock in MainScreen
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .border(1.dp, AuraBorderGlass, RoundedCornerShape(14.dp)),
                    color = AuraNavPill
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(64.dp)
                            .padding(horizontal = 8.dp),
                        horizontalArrangement = Arrangement.SpaceAround,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Shuffle Toggle
                        IconButton(onClick = {
                            userTouchTick = System.currentTimeMillis()
                            AudioPlayerManager.toggleShuffle()
                        }) {
                            Icon(
                                Icons.Default.Shuffle,
                                contentDescription = tr("Shuffle"),
                                tint = if (isShuffle) AuraNavActiveBtn else Color.White
                            )
                        }

                        // Skip Previous
                        IconButton(onClick = {
                            userTouchTick = System.currentTimeMillis()
                            AudioPlayerManager.previous()
                        }) {
                            Icon(Icons.Default.SkipPrevious, contentDescription = tr("Previous"), tint = AuraTextPrimary)
                        }

                        // Play / Pause Button (Orange Circle Accent)
                        IconButton(
                            onClick = {
                                userTouchTick = System.currentTimeMillis()
                                AudioPlayerManager.togglePlayPause()
                            },
                            modifier = Modifier
                                .size(48.dp)
                                .background(AuraOrange, CircleShape)
                        ) {
                            Icon(
                                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = Color.Black,
                                modifier = Modifier.size(28.dp)
                            )
                        }

                        // Skip Next
                        IconButton(onClick = {
                            userTouchTick = System.currentTimeMillis()
                            AudioPlayerManager.next()
                        }) {
                            Icon(Icons.Default.SkipNext, contentDescription = tr("Next"), tint = AuraTextPrimary)
                        }

                        // Repeat Toggle
                        IconButton(onClick = {
                            userTouchTick = System.currentTimeMillis()
                            AudioPlayerManager.cycleRepeat()
                        }) {
                            val icon = if (repeatMode == RepeatMode.ONE) Icons.Default.RepeatOne else Icons.Default.Repeat
                            Icon(
                                icon,
                                contentDescription = tr("Repeat"),
                                tint = if (repeatMode == RepeatMode.OFF) Color.White else AuraNavActiveBtn
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AlternatingClockDisplay(timeString: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        timeString.forEachIndexed { index, char ->
            val color = if (index % 2 == 0) Color.White else AuraOrange
            Text(
                text = char.toString(),
                color = color,
                fontSize = 52.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.sp
            )
        }
    }
}

private fun setActivityBrightness(activity: Activity?, brightness: Float) {
    try {
        val window = activity?.window ?: return
        val lp = window.attributes
        lp.screenBrightness = if (brightness < 0) android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else brightness.coerceIn(0.01f, 1.0f)
        window.attributes = lp
    } catch (_: Exception) {}
}

private fun getFormattedTime(): String {
    val sdf = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    return sdf.format(Date())
}

private fun getUpcomingAlarm(context: Context): String {
    return try {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val next = am?.nextAlarmClock
        if (next != null) {
            val sdf = SimpleDateFormat("HH:mm", Locale.getDefault())
            sdf.format(Date(next.triggerTime))
        } else ""
    } catch (_: Exception) { "" }
}

private fun findScreensaverVideos(context: Context): List<File> {
    val list = mutableListOf<File>()
    val knownNames = setOf(
        "city-skyline.3840x2160.mp4",
        "rainy-skyscrapers.1920x1080.mp4",
        "cyberpunk-night-city.1920x1080(1).mp4",
        "cyberpunk-night-city.1920x1080.mp4",
        "orange-train-at-sunset.3840x2160.mp4",
        "night-railway.3840x2160.mp4",
        "twilight-at-mount-fuji.3840x2160.mp4",
        "chasing-freedom-at-sunset.3840x2160.mp4",
        "anime-train-at-sunset.3840x2160.mp4",
        "colorful-sunset-on-street.3840x2160.mp4",
        "sakura-street.1920x1080.mp4",
        "hydrangeas-rain.3840x2160.mp4",
        "mist-over-the-pines.3840x2160.mp4"
    )

    val candidateDirs = listOf(
        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
        File("/storage/emulated/0/Download"),
        File("/storage/emulated/0/Downloads"),
        File("/sdcard/Download"),
        File("/sdcard/Downloads"),
        File(context.filesDir, "screensavers"),
        context.getExternalFilesDir(Environment.DIRECTORY_MOVIES),
        context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)
    )

    for (dir in candidateDirs) {
        if (dir != null && dir.exists() && dir.isDirectory) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile && (file.name in knownNames || file.extension.lowercase(Locale.ROOT) == "mp4")) {
                    list.add(file)
                }
            }
        }
    }

    return list.distinctBy { it.absolutePath }.shuffled()
}
