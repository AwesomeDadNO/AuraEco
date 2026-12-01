package no.aura.launcher

import no.aura.box.t

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.LinearProgressIndicator
import no.aura.plugins.iptv.IptvChannelWithEpg
import no.aura.plugins.iptv.IptvRepository
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/** An app on the TV with the 16:9 banner it shows in Google TV (from its Play Store listing). */
internal class TvApp(val label: String, val packageName: String, val banner: Drawable?, val icon: Drawable?,
    val cardColors: AppCardColors = fallbackAppCardColors, val logo: Drawable? = icon,
)

internal data class AppCardColors(val top: Color, val bottom: Color, val text: Color) {
    fun background() = Brush.verticalGradient(listOf(top, bottom))
}

private val fallbackAppCardColors = AppCardColors(Color(0xFF1A211F), Color(0xFF111615), Color.White)

private fun appCardColors(drawable: Drawable?): AppCardColors {
    if (drawable == null) return fallbackAppCardColors
    val size = 32
    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(size * size)
    val bounds = Rect(drawable.bounds)
    try {
        drawable.setBounds(0, 0, size, size)
        drawable.draw(Canvas(bitmap))
        bitmap.getPixels(pixels, 0, size, 0, 0, size, size)
    } catch (_: RuntimeException) {
        return fallbackAppCardColors
    } finally {
        drawable.bounds = bounds
        bitmap.recycle()
    }
    val opaque = pixels.filter { android.graphics.Color.alpha(it) >= 200 }
    if (opaque.isEmpty()) return fallbackAppCardColors

    val hsv = FloatArray(3)
    val accents = opaque.filter {
        android.graphics.Color.colorToHSV(it, hsv)
        hsv[1] >= .38f && hsv[2] >= .23f
    }
    val samples = accents.takeIf { it.size >= opaque.size * .10f } ?: opaque
    val group = samples.groupBy {
        android.graphics.Color.colorToHSV(it, hsv)
        if (hsv[1] < .24f) 12 + (hsv[2] * 4).toInt() else (hsv[0] / 30).toInt()
    }.values.maxBy { it.size }
    val top = Color(
        red = group.map(android.graphics.Color::red).average().toFloat() / 255f,
        green = group.map(android.graphics.Color::green).average().toFloat() / 255f,
        blue = group.map(android.graphics.Color::blue).average().toFloat() / 255f,
    )
    var bottom = Color(top.red * .75f, top.green * .75f, top.blue * .75f)
    // Use the weakest contrast along the gradient. Lift its darker end when
    // the blend would otherwise put both text colours below WCAG AA.
    if (1.05f / (top.luminance() + .05f) >= 4.5f) return AppCardColors(top, bottom, Color.White)
    if ((bottom.luminance() + .05f) / .05f < 4.5f) bottom = top
    return AppCardColors(top, bottom, Color.Black)
}

private val liveAppNames = listOf("NRK", "TV 2 Play", "Viaplay", "TOD", "Max", "Discovery+", "DAZN", "YouTube TV", "Pluto TV")

/** Is this one of the live TV apps shown on the Live page? */
internal fun isLiveApp(label: String): Boolean =
    liveAppNames.any { label.equals(it, ignoreCase = true) || label.startsWith("$it ", ignoreCase = true) }

/** Every app with a TV launcher entry, A–Å, without AuraOS itself. Loaded off the main thread. */
internal suspend fun loadTvApps(context: Context, filter: (String) -> Boolean = { true }): List<TvApp> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER)
    pm.queryIntentActivities(launcher, 0)
        .filter { it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .mapNotNull { info ->
            val label = info.loadLabel(pm).toString()
            if (!filter(label)) return@mapNotNull null
            val banner = runCatching { info.activityInfo.loadBanner(pm) }.getOrNull()
                ?: runCatching { pm.getApplicationBanner(info.activityInfo.packageName) }.getOrNull()
            val icon = runCatching { info.loadIcon(pm) }.getOrNull()
            val foreground = (icon as? AdaptiveIconDrawable)?.foreground
            TvApp(label, info.activityInfo.packageName, banner, icon, appCardColors(banner ?: icon), foreground ?: icon)
        }
        .sortedBy { it.label.lowercase(Locale.ROOT) }
}

internal fun launchTvApp(context: Context, packageName: String): Boolean {
    val intent = context.packageManager.getLeanbackLaunchIntentForPackage(packageName)
        ?: context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
    return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
}

/** A 16:9 card with the app's banner; apps without one get their icon and name. */
@Composable
internal fun AppBannerCard(
    app: TvApp,
    modifier: Modifier = Modifier,
    width: Dp? = HomeCardWidth,
    onFocused: (FocusRequester) -> Unit = {},
    onClick: () -> Unit,
) {
    val target = remember { FocusRequester() }
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.then(if (width != null) Modifier.width(width) else Modifier.fillMaxWidth())
        .aspectRatio(16f / 9f).clip(shape).background(app.cardColors.background())
        .focusRequester(target)
        .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused(target) }
        .clickable(onClickLabel = "Åpne ${app.label}", onClick = onClick)
        .border(if (focused) 3.dp else 1.dp, if (focused) Orange else Color(0x35FFFFFF), shape),
        contentAlignment = Alignment.Center) {
        if (app.banner != null) {
            AsyncImage(app.banner, app.label, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (app.icon != null) AsyncImage(app.icon, null, Modifier.size(46.dp))
                Text(app.label, color = app.cardColors.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
    }
}

/**
 * A plain top-bar action (Søk, Alle apper): no box or circle, orange when
 * focused or open, like the menu.
 */
@Composable
internal fun TopBarAction(
    label: String?,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    description: String = label ?: t("All apps"),
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val tint = if (focused || active) Orange else Color.White
    Row(modifier.height(33.dp).onFocusChanged { focused = it.isFocused }
        .clickable(onClickLabel = description, interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null, onClick = onClick)
        .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        androidx.compose.material3.Icon(icon, if (label == null) description else null, Modifier.size(20.dp), tint = tint)
        if (label != null) Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** Every app on the TV as 16:9 banner cards. */
@Composable
internal fun AllAppsPage(menu: FocusRequester, entry: FocusRequester, onFocused: (FocusRequester) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<TvApp>?>(null) }
    LaunchedEffect(Unit) { apps = loadTvApps(context) }
    var failed by remember { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(onBack = onBack)
    LazyVerticalGrid(GridCells.Fixed(4), horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp), contentPadding = PaddingValues(top = 4.dp, bottom = 28.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(t("All apps"), fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Text(failed?.let { t("Could not open %s.", it) } ?: when (val list = apps) {
                    null -> t("Loading apps …")
                    else -> "${list.size} apper"
                }, color = if (failed != null) Orange else Color.LightGray)
            }
        }
        itemsIndexed(apps.orEmpty(), key = { _, app -> app.packageName }) { index, app ->
            AppBannerCard(app, width = null, modifier = Modifier
                .then(if (index == 0) Modifier.focusRequester(entry) else Modifier)
                .focusProperties { if (index % 4 == 0) left = menu }, onFocused = onFocused) {
                failed = if (launchTvApp(context, app.packageName)) null else app.label
            }
        }
    }
    LaunchedEffect(apps != null) { if (apps?.isNotEmpty() == true) { withFrameNanos { }; runCatching { entry.requestFocus() } } }
}

/** Live: the live TV apps on this TV and BYO-IPTV channels. */
@Composable
internal fun LivePage(menu: FocusRequester, entry: FocusRequester, repository: IptvRepository, onSettings: (() -> Unit)? = null) {
    val context = LocalContext.current
    var apps by remember { mutableStateOf<List<TvApp>?>(null) }
    LaunchedEffect(Unit) { apps = loadTvApps(context, ::isLiveApp) }

    val iptvChannels = repository.channels
    val iptvCategories = repository.categories
    val iptvLoading = repository.isLoading
    val iptvError = repository.lastError
    val liveLauncher = LocalLiveChannelLauncher.current

    var selectedCategory by remember(repository) { mutableStateOf("Alle") }
    var failure by remember { mutableStateOf(false) }

    val filteredChannels = remember(iptvChannels, selectedCategory) {
        if (selectedCategory == "Alle") iptvChannels
        else iptvChannels.filter { it.channel.group == selectedCategory }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Live TV", fontSize = 38.sp, fontWeight = FontWeight.Bold, color = Color.White)
            if (onSettings != null) {
                Pill(t("Settings"), modifier = if (iptvChannels.isEmpty() && apps.isNullOrEmpty()) Modifier.focusRequester(entry) else Modifier,
                    onClick = onSettings)
            } else if (iptvLoading) {
                Text(t("Laster kanaler …"), color = IptvOrange, fontSize = 14.sp)
            }
        }

        if (iptvChannels.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                iptvCategories.forEach { category ->
                    FilterButton(
                        category,
                        selected = selectedCategory == category
                    ) {
                        selectedCategory = category
                    }
                }
            }

            Text("${t("Kanaler")} (${filteredChannels.size})", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Color.White)

            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(filteredChannels, key = { _, item -> item.channel.id + item.channel.streamUrl }) { index, item ->
                    LiveChannelCard(
                        item = item,
                        modifier = if (index == 0) Modifier.focusRequester(entry).focusProperties { left = menu } else Modifier,
                        onClick = { liveLauncher(item) }
                    )
                }
            }
        } else {
            Text(t("Live nå"), fontSize = 21.sp, color = Color.White)
            if (iptvLoading) {
                Text(t("Henter spilleliste og programguide …"), color = Color.LightGray)
            } else {
                Row(
                    Modifier.fillMaxWidth().background(IptvSurface, RoundedCornerShape(14.dp)).padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(t("Ingen IPTV-spilleliste tilkoblet"), color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(t("Legg til din M3U, Xtream Codes eller HDHomeRun i AuraStore for å se direktesendt TV her."), color = Color.LightGray, fontSize = 13.sp)
                        if (iptvError != null) Text(iptvError, color = IptvOrange, fontSize = 12.sp)
                    }
                }
            }
        }

        val list = apps
        if (!list.isNullOrEmpty()) {
            Text(t("Live-apper"), fontSize = 21.sp, color = Color.White)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(list, key = { _, app -> app.packageName }) { index, app ->
                    val isFirst = iptvChannels.isEmpty() && index == 0
                    AppBannerCard(
                        app,
                        modifier = if (isFirst) Modifier.focusRequester(entry).focusProperties { left = menu } else Modifier
                    ) {
                        failure = !launchTvApp(context, app.packageName)
                    }
                }
            }
            if (failure) Text(t("Could not open the app."), color = IptvOrange)
        }
    }

    LaunchedEffect(apps != null, iptvChannels.isNotEmpty()) {
        if (apps != null || iptvChannels.isNotEmpty()) {
            withFrameNanos { }; runCatching { entry.requestFocus() }
        }
    }
}

@Composable
private fun LiveChannelCard(
    item: IptvChannelWithEpg,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier
            .width(220.dp)
            .height(130.dp)
            .clip(shape)
            .background(IptvSurface)
            .border(2.dp, if (focused) IptvOrange else Color.Transparent, shape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(onClick = onClick)
            .padding(12.dp),
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            val logo = item.channel.logoUrl
            Box(
                Modifier.size(36.dp).clip(RoundedCornerShape(8.dp)).background(IptvNight),
                contentAlignment = Alignment.Center
            ) {
                if (!logo.isNullOrBlank()) {
                    AsyncImage(
                        model = logo,
                        contentDescription = item.channel.name,
                        modifier = Modifier.fillMaxSize().padding(4.dp),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Text(item.channel.name.take(3).uppercase(), color = IptvOrange, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(item.channel.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
                Text(item.channel.group, color = Color.Gray, fontSize = 11.sp, maxLines = 1)
            }
        }

        val nowProg = item.currentProgram
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(nowProg?.title ?: "Direktesending", color = if (focused) Color.White else Color.LightGray, fontSize = 13.sp, maxLines = 1)
            if (nowProg != null && nowProg.progressFraction > 0f) {
                LinearProgressIndicator(
                    progress = { nowProg.progressFraction },
                    modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                    color = IptvOrange,
                    trackColor = Color(0x33FFFFFF)
                )
            }
        }
    }
}

internal val LocalIptvRepository = androidx.compose.runtime.staticCompositionLocalOf<IptvRepository?> { null }
