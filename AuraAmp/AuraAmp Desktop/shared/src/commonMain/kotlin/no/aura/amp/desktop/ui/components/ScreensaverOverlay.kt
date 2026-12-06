package no.aura.amp.desktop.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.model.TrackItem
import no.aura.amp.desktop.model.formatDuration
import no.aura.amp.desktop.theme.AuraColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal expect fun currentClockDisplay(): Pair<String, String>
internal expect suspend fun fetchScreensaverWeather(): ScreensaverWeather?

enum class ScreensaverSelectionMode(val id: String, val labelEn: String) {
    RANDOM("random", "Random"),
    SELECTED("selected", "Selected"),
    PHOTO_SLIDESHOW("photos", "Photo Slideshow");

    companion object {
        fun fromId(raw: String?): ScreensaverSelectionMode =
            entries.firstOrNull { it.id == raw } ?: RANDOM
    }
}

enum class ScreensaverWallpaper(
    val id: String,
    val label: String,
    val assetPath: String?,
) {
    SUNSET_TRAIN("sunset_train", "Sunset Train", "wallpapers/orange-train-at-sunset.3840x2160.mp4"),
    CITYSCAPE("cityscape", "Cityscape Silhouette", "wallpapers/cityscape-silhouette.3840x2160.mp4"),
    BISON_WILD_WEST("bison_wild_west", "Wild West Bison", "wallpapers/bison-in-the-wild-west.3840x2160.mp4"),
    HYDRANGEAS_RAIN("hydrangeas_rain", "Hydrangeas in Rain", "wallpapers/hydrangeas-rain.3840x2160.mp4"),
    SILHOUETTE_DUSK("silhouette_dusk", "Silhouette at Dusk", "wallpapers/silhouette-at-dusk.3840x2160.mp4"),
    SNOWFALL_FOREST("snowfall_forest", "Forest Snowfall", "wallpapers/snowfall-in-forest.3840x2160.mp4"),
    STORMLIGHT_FIELDS("stormlight_fields", "Stormlight Over Fields", "wallpapers/stormlight-over-fields.3840x2160.mp4"),
    WINTER_LAKE_SUNRISE("winter_lake_sunrise", "Winter Lake Sunrise", "wallpapers/winter-lake-sunrise.3840x2160.mp4");

    fun next(): ScreensaverWallpaper {
        val list = entries
        return list[(list.indexOf(this) + 1) % list.size]
    }

    companion object {
        fun fromId(raw: String?): ScreensaverWallpaper =
            entries.firstOrNull { it.id == raw } ?: SUNSET_TRAIN
    }
}

enum class ScreensaverWeatherKind(val labelEn: String) {
    CLEAR("Clear"),
    PARTLY_CLOUDY("Partly cloudy"),
    CLOUDY("Cloudy"),
    FOG("Fog"),
    DRIZZLE("Drizzle"),
    RAIN("Rain"),
    SNOW("Snow"),
    THUNDER("Thunder"),
}

internal fun screensaverWeatherKind(code: Int): ScreensaverWeatherKind = when (code) {
    0 -> ScreensaverWeatherKind.CLEAR
    1, 2 -> ScreensaverWeatherKind.PARTLY_CLOUDY
    45, 48 -> ScreensaverWeatherKind.FOG
    in 51..57 -> ScreensaverWeatherKind.DRIZZLE
    in 61..67, in 80..82 -> ScreensaverWeatherKind.RAIN
    in 71..77, 85, 86 -> ScreensaverWeatherKind.SNOW
    in 95..99 -> ScreensaverWeatherKind.THUNDER
    else -> ScreensaverWeatherKind.CLOUDY
}

data class ScreensaverWeather(
    val tempC: Int,
    val kind: ScreensaverWeatherKind,
    val isDay: Boolean,
    val place: String = "",
)

@Composable
fun ScreensaverOverlay(
    track: TrackItem,
    audioFormatLabel: String,
    activeLyricLine: String?,
    isPlaying: Boolean,
    progress: Float,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDismiss: () -> Unit,
    selectedWallpaper: ScreensaverWallpaper = ScreensaverWallpaper.SUNSET_TRAIN,
    onCycleWallpaper: () -> Unit = {},
    wallpaperBackground: (@Composable (ScreensaverWallpaper) -> Unit)? = null,
    isTvMode: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var clock by remember { mutableStateOf(currentClockDisplay()) }
    var weather by remember { mutableStateOf<ScreensaverWeather?>(null) }

    LaunchedEffect(Unit) {
        while (true) {
            clock = currentClockDisplay()
            delay(1_000L)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            fetchScreensaverWeather()?.let { weather = it }
            delay(15 * 60_000L)
        }
    }

    val infinite = rememberInfiniteTransition(label = "screensaverAura")
    val phase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing), RepeatMode.Restart),
        label = "auroraPhase",
    )
    val weatherAnim by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_800, easing = LinearEasing), RepeatMode.Restart),
        label = "weatherAnim",
    )

    val totalSec = if (durationMs > 0L) (durationMs / 1000L).toInt() else track.durationSec
    val currentSec = if (durationMs > 0L) (positionMs.coerceIn(0L, durationMs) / 1000L).toInt()
    else (totalSec * progress.coerceIn(0f, 1f)).roundToInt()

    val hasLiveVideo = wallpaperBackground != null && selectedWallpaper.assetPath != null

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF070A0A))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onDismiss,
            ),
    ) {
        if (hasLiveVideo) {
            Box(modifier = Modifier.fillMaxSize()) {
                wallpaperBackground.invoke(selectedWallpaper)
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colorStops = arrayOf(
                                0.0f to Color(0xFF070A0A).copy(alpha = 0.44f),
                                0.42f to Color(0xFF070A0A).copy(alpha = 0.28f),
                                0.78f to Color(0xFF070A0A).copy(alpha = 0.56f),
                                1.0f to Color(0xFF070A0A).copy(alpha = 0.78f),
                            )
                        )
                    )
            )
        } else {
            AuraArtworkImage(
                imageUrl = track.coverUrl,
                palette = track.artwork,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(0.22f),
            )

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFF062922).copy(alpha = 0.72f),
                            Color(0xFF0A0D0E).copy(alpha = 0.84f),
                            Color(0xFF0D0D0F).copy(alpha = 0.96f),
                        )
                    )
                )
                val orb1 = Offset(
                    x = w * (0.28f + 0.12f * cos(phase)),
                    y = h * (0.34f + 0.10f * sin(phase)),
                )
                val orb2 = Offset(
                    x = w * (0.72f + 0.14f * sin(phase * 0.8f)),
                    y = h * (0.62f + 0.10f * cos(phase * 0.8f)),
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(AuraColors.Accent.copy(alpha = 0.24f), Color.Transparent),
                        center = orb1,
                        radius = w * 0.45f,
                    ),
                    radius = w * 0.45f,
                    center = orb1,
                )
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(track.artwork.secondary.copy(alpha = 0.30f), Color.Transparent),
                        center = orb2,
                        radius = w * 0.48f,
                    ),
                    radius = w * 0.48f,
                    center = orb2,
                )
            }
        }

        // Top Bar: Brand emblem + live clock + animated local weather underneath clock + dismiss button
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(horizontal = 44.dp, vertical = 34.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                AuraAmpIcon(size = 40.dp, showBackground = false)
                Column {
                    Text(
                        text = "AURAAMP",
                        color = AuraColors.TextPrimary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = 2.2.sp,
                    )
                    Text(
                        text = audioFormatLabel.ifBlank { track.qualityLabel }.uppercase(),
                        color = AuraColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.0.sp,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = RoundedCornerShape(99.dp),
                            focusScale = 1.07f,
                            onClick = onCycleWallpaper,
                        )
                        .background(AuraColors.CardSurface.copy(alpha = 0.56f), RoundedCornerShape(99.dp))
                        .border(1.dp, AuraColors.Hairline, RoundedCornerShape(99.dp))
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wallpaper,
                        contentDescription = t("Switch wallpaper"),
                        tint = AuraColors.Accent,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = t(selectedWallpaper.label),
                        color = Color.White,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false,
                    )
                }

                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = clock.first,
                        color = AuraColors.TextPrimary,
                        fontSize = 42.sp,
                        fontWeight = FontWeight.ExtraBold,
                        letterSpacing = (-1.2).sp,
                    )
                    Text(
                        text = clock.second.uppercase(),
                        color = AuraColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 1.1.sp,
                    )
                    // Local Open-Meteo weather with animated icon right below the clock
                    weather?.let { w ->
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp),
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.34f), RoundedCornerShape(99.dp))
                                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(99.dp))
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            AnimatedWeatherIcon(
                                kind = w.kind,
                                isDay = w.isDay,
                                progress = weatherAnim,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = "${w.tempC}°C",
                                color = Color.White,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = listOfNotNull(
                                    t(w.kind.labelEn),
                                    w.place.takeIf { it.isNotBlank() },
                                ).joinToString(" · "),
                                color = AuraColors.TextSecondary,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .size(36.dp)
                        .auraTvFocusable(
                            isTvMode = isTvMode,
                            shape = CircleShape,
                            focusScale = 1.08f,
                            onClick = onDismiss,
                        )
                        .background(AuraColors.CardSurface.copy(alpha = 0.52f), CircleShape)
                        .border(1.dp, AuraColors.Hairline, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = t("Close screensaver"),
                        tint = Color.White,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }

        // Center Showcase
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 76.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(40.dp),
        ) {
            AuraArtworkImage(
                imageUrl = track.coverUrl,
                palette = track.artwork,
                contentDescription = track.title,
                modifier = Modifier
                    .size(218.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .border(1.dp, Color(0x32FFFFFF), RoundedCornerShape(16.dp)),
            )

            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    EqualizerBars(isPlaying = isPlaying, color = AuraColors.Accent, height = 14.dp)
                    Text(
                        text = if (isPlaying) t("NOW PLAYING").uppercase() else t("PAUSED").uppercase(),
                        color = AuraColors.Accent,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.3.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    text = track.title,
                    color = AuraColors.TextPrimary,
                    fontSize = 39.sp,
                    fontWeight = FontWeight.ExtraBold,
                    lineHeight = 43.sp,
                    letterSpacing = (-1.2).sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = track.artist,
                    color = AuraColors.TextPrimary.copy(alpha = 0.88f),
                    fontSize = 18.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (track.album.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = track.album,
                        color = AuraColors.TextSecondary,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!activeLyricLine.isNullOrBlank()) {
                    Spacer(Modifier.height(22.dp))
                    Text(
                        text = "“$activeLyricLine”",
                        color = AuraColors.AccentSoft,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 24.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Bottom minimal transport + progress bar
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(0.56f)
                .padding(bottom = 42.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {},
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(22.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onPrevious),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = t("Previous"), tint = AuraColors.TextPrimary, modifier = Modifier.size(26.dp))
                }
                ScrobblerPlayButton(
                    isPlaying = isPlaying,
                    progress = progress,
                    onToggle = onTogglePlay,
                    size = 54.dp,
                )
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onNext),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = t("Next"), tint = AuraColors.TextPrimary, modifier = Modifier.size(26.dp))
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(formatDuration(currentSec), color = AuraColors.TextSecondary, fontSize = 11.5.sp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(3.dp)
                        .clip(RoundedCornerShape(99.dp))
                        .background(AuraColors.ProgressTrack.copy(alpha = 0.6f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0f, 1f))
                            .height(3.dp)
                            .clip(RoundedCornerShape(99.dp))
                            .background(AuraColors.Accent),
                    )
                }
                Text(formatDuration(totalSec), color = AuraColors.TextSecondary, fontSize = 11.5.sp)
            }
        }
    }
}

@Composable
private fun AnimatedWeatherIcon(
    kind: ScreensaverWeatherKind,
    isDay: Boolean,
    progress: Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val cy = h * 0.5f
        val angle = (progress * 2.0 * PI).toFloat()
        val bob = sin(angle) * (h * 0.05f)

        fun drawSoftCloud(offsetX: Float, offsetY: Float, scale: Float, tint: Color) {
            val baseR = w * 0.18f * scale
            drawCircle(tint, baseR * 0.88f, Offset(offsetX - baseR * 0.9f, offsetY + baseR * 0.15f))
            drawCircle(tint, baseR * 1.15f, Offset(offsetX - baseR * 0.1f, offsetY - baseR * 0.2f))
            drawCircle(tint, baseR * 0.92f, Offset(offsetX + baseR * 0.85f, offsetY + baseR * 0.12f))
        }

        when (kind) {
            ScreensaverWeatherKind.CLEAR -> {
                if (isDay) {
                    val sunColor = Color(0xFFFFCA57)
                    drawCircle(sunColor, w * 0.22f, Offset(cx, cy))
                    for (i in 0 until 8) {
                        val a = angle + (i * PI / 4.0).toFloat()
                        val r1 = w * 0.30f
                        val r2 = w * 0.42f
                        drawLine(
                            color = sunColor,
                            start = Offset(cx + cos(a) * r1, cy + sin(a) * r1),
                            end = Offset(cx + cos(a) * r2, cy + sin(a) * r2),
                            strokeWidth = w * 0.07f,
                            cap = StrokeCap.Round,
                        )
                    }
                } else {
                    val moonColor = Color(0xFFD8E6FF)
                    val pulse = 0.82f + 0.18f * sin(angle)
                    drawCircle(moonColor.copy(alpha = pulse), w * 0.28f, Offset(cx, cy))
                    drawCircle(Color(0xFF0A0F12), w * 0.23f, Offset(cx + w * 0.11f, cy - h * 0.08f))
                }
            }
            ScreensaverWeatherKind.PARTLY_CLOUDY -> {
                val sunColor = if (isDay) Color(0xFFFFCA57) else Color(0xFFC9DBFF)
                drawCircle(sunColor, w * 0.19f, Offset(cx - w * 0.14f, cy - h * 0.14f))
                drawSoftCloud(cx + w * 0.06f + bob, cy + h * 0.08f, 1.0f, Color(0xFFE6EEF5))
            }
            ScreensaverWeatherKind.CLOUDY -> {
                drawSoftCloud(cx - w * 0.08f - bob * 0.7f, cy - h * 0.08f, 0.85f, Color(0xFF9FB0BE))
                drawSoftCloud(cx + w * 0.06f + bob, cy + h * 0.08f, 1.05f, Color(0xFFE3ECF2))
            }
            ScreensaverWeatherKind.FOG -> {
                val fogColor = Color(0xFFC5D2DC)
                for (row in 0..2) {
                    val shift = sin(angle + row * 1.3f) * w * 0.08f
                    val y = h * (0.30f + row * 0.20f)
                    drawLine(
                        color = fogColor.copy(alpha = 0.78f),
                        start = Offset(w * 0.16f + shift, y),
                        end = Offset(w * 0.84f + shift, y),
                        strokeWidth = w * 0.08f,
                        cap = StrokeCap.Round,
                    )
                }
            }
            ScreensaverWeatherKind.DRIZZLE, ScreensaverWeatherKind.RAIN -> {
                drawSoftCloud(cx, cy - h * 0.12f, 1.0f, Color(0xFFD5E1EA))
                val dropColor = Color(0xFF6CC4FF)
                for (i in 0..2) {
                    val dropP = (progress + i * 0.33f) % 1f
                    val x = w * (0.30f + i * 0.20f) - dropP * w * 0.06f
                    val y1 = h * 0.54f + dropP * h * 0.30f
                    drawLine(
                        color = dropColor.copy(alpha = 1f - dropP * 0.5f),
                        start = Offset(x, y1),
                        end = Offset(x - w * 0.04f, y1 + h * 0.13f),
                        strokeWidth = w * 0.065f,
                        cap = StrokeCap.Round,
                    )
                }
            }
            ScreensaverWeatherKind.SNOW -> {
                drawSoftCloud(cx, cy - h * 0.12f, 1.0f, Color(0xFFDDE7EF))
                for (i in 0..2) {
                    val flakeP = (progress + i * 0.33f) % 1f
                    val sway = sin((flakeP * 2 * PI + i).toFloat()) * w * 0.05f
                    val x = w * (0.28f + i * 0.22f) + sway
                    val y = h * 0.54f + flakeP * h * 0.32f
                    drawCircle(Color.White.copy(alpha = 1f - flakeP * 0.4f), w * 0.055f, Offset(x, y))
                }
            }
            ScreensaverWeatherKind.THUNDER -> {
                drawSoftCloud(cx, cy - h * 0.14f, 1.0f, Color(0xFFB5C4D0))
                val flashAlpha = 0.55f + 0.45f * sin(angle * 2f).coerceAtLeast(0f)
                val bolt = Path().apply {
                    moveTo(cx + w * 0.04f, cy + h * 0.02f)
                    lineTo(cx - w * 0.10f, cy + h * 0.24f)
                    lineTo(cx + w * 0.02f, cy + h * 0.24f)
                    lineTo(cx - w * 0.06f, cy + h * 0.46f)
                }
                drawPath(bolt, Color(0xFFFFB02E).copy(alpha = flashAlpha), style = Stroke(width = w * 0.08f, cap = StrokeCap.Round))
            }
        }
    }
}
