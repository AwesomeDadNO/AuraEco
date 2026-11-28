package no.aura.box.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlin.math.sin
import no.aura.box.resources.Res
import no.aura.box.resources.aurabox_film_mark
import no.aura.box.t
import org.jetbrains.compose.resources.painterResource

@Composable
fun BrandSplash(brand: String, progress: Float, background: Brush, artwork: String? = null, animateLetters: Boolean = false) {
    Box(Modifier.fillMaxSize().background(background), contentAlignment = Alignment.Center) {
        if (artwork != null) {
            AsyncImage(artwork, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
                listOf(Color.Black.copy(alpha = .55f), Color.Black.copy(alpha = .72f)))))
        }
        Icon(painterResource(Res.drawable.aurabox_film_mark), null,
            Modifier.offset(x = (-110 * progress).dp).size(58.dp), tint = Color.Unspecified)
        val label = Modifier.offset(x = (44 + 24 * (1 - progress)).dp).alpha(progress)
        if (animateLetters) {
            val wave = rememberInfiniteTransition(label = "Video loading")
                .animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "Wordmark")
            val description = "$brand · ${t("Starting …")}"
            Row(label.clearAndSetSemantics { contentDescription = description }) {
                brand.forEachIndexed { index, letter ->
                    Text(letter.toString(), Modifier.graphicsLayer {
                        translationY = (-4f * sin((wave.value * 6.2832f - index * .5f).toDouble()).toFloat()).dp.toPx()
                    }, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else Text(brand, label, color = Color.White, fontSize = 48.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun VideoLoadingSplash(brand: String, artwork: String?) {
    val intro = remember(brand) { Animatable(0f) }
    LaunchedEffect(intro) { intro.animateTo(1f, tween(480)) }
    BrandSplash(brand, intro.value, SolidColor(Color.Black), artwork, animateLetters = true)
}
