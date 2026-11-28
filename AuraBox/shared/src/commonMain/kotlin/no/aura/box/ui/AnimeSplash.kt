package no.aura.box.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import no.aura.box.resources.Res
import no.aura.box.resources.anime_splash
import org.jetbrains.compose.resources.painterResource

val AnimeHeadIcon = ImageVector.Builder("Anime", 24.dp, 24.dp, 24f, 24f).apply {
    path(stroke = SolidColor(Color.White), strokeLineWidth = 1.7f, strokeLineCap = StrokeCap.Round,
        strokeLineJoin = StrokeJoin.Round) {
        moveTo(4.2f, 15.8f)
        curveTo(4.2f, 13f, 5.2f, 11.3f, 6.5f, 10.3f)
        lineTo(4.8f, 3.7f); lineTo(5.6f, 3.1f)
        lineTo(10f, 8.8f); lineTo(14f, 8.8f)
        lineTo(18.4f, 3.1f); lineTo(19.2f, 3.7f)
        lineTo(17.5f, 10.3f); curveTo(18.8f, 11.3f, 19.8f, 13f, 19.8f, 15.8f)
        curveTo(19.8f, 19f, 16.6f, 21f, 12f, 21f)
        curveTo(7.4f, 21f, 4.2f, 19f, 4.2f, 15.8f); close()
        moveTo(8.6f, 14.4f); lineTo(8.6f, 15.2f)
        moveTo(15.4f, 14.4f); lineTo(15.4f, 15.2f)
        moveTo(11f, 17.4f); lineTo(13f, 17.4f)
    }
}.build()

@Composable
fun AnimeSplash() {
    Image(painterResource(Res.drawable.anime_splash), "アニメ", Modifier.fillMaxWidth()
        .heightIn(max = 450.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(20.dp)),
        contentScale = ContentScale.Crop)
}
