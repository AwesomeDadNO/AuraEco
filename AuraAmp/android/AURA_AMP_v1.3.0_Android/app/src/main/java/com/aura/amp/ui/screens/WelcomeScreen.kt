package com.aura.amp.ui.screens

import com.aura.amp.i18n.tr

import androidx.compose.foundation.Canvas
import com.aura.amp.ui.theme.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.ui.theme.AuraBorderGlass
import com.aura.amp.ui.theme.AuraOrangeAccent
import com.aura.amp.ui.theme.auraBackground
import com.aura.amp.util.GreetingUtils

@Composable
fun WelcomeScreen(
    onContinue: () -> Unit,
    userName: String,
    quote: String,
    quoteAuthor: String,
) {
    val uriHandler = LocalUriHandler.current
    Box(
        modifier = Modifier.fillMaxSize().auraBackground().padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            modifier = Modifier.widthIn(max = 430.dp).fillMaxWidth(),
            shape = RoundedCornerShape(32.dp),
            color = Color(0xE61B2221),
            border = androidx.compose.foundation.BorderStroke(1.dp, AuraBorderGlass)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 28.dp),
                horizontalAlignment = Alignment.Start,
                verticalArrangement = Arrangement.Center
            ) {
                HeadphonesArtwork(
                    modifier = Modifier.align(Alignment.CenterHorizontally).size(164.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = "${GreetingUtils.getGreeting().removeSuffix("!")},\n$userName",
                    style = TextStyle(fontSize = 26.sp, lineHeight = 31.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = tr("YOUR QUOTE OF THE DAY"),
                    style = TextStyle(fontSize = 11.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.SemiBold, color = AuraOrangeAccent)
                )
                Spacer(Modifier.height(7.dp))
                Text(
                    text = "“$quote”",
                    style = TextStyle(fontSize = 17.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium, color = AuraTextPrimary.copy(alpha = 0.92f)),
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(5.dp))
                Text(
                    text = "— $quoteAuthor",
                    style = TextStyle(fontSize = 12.sp, color = AuraTextPrimary.copy(alpha = 0.68f))
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tr("Inspirational quotes provided by ZenQuotes"),
                    modifier = Modifier.clickable { uriHandler.openUri("https://zenquotes.io/") },
                    style = TextStyle(fontSize = 10.sp, color = AuraTextPrimary.copy(alpha = 0.5f))
                )
                Spacer(Modifier.height(16.dp))
                Button(
                    onClick = onContinue,
                    modifier = Modifier.fillMaxWidth().height(50.dp).clip(RoundedCornerShape(28.dp))
                        .border(1.dp, Color.White.copy(alpha = 0.28f), RoundedCornerShape(28.dp)),
                    shape = RoundedCornerShape(28.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF222927))
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Aura", color = AuraTextPrimary, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                            Text("Amp", color = AuraOrangeAccent, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        }
                        Text(tr("Start listening"), color = AuraTextPrimary.copy(alpha = 0.88f), fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

@Composable
private fun HeadphonesArtwork(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val line = Color.White.copy(alpha = 0.25f)
        val thin = Stroke(width = size.minDimension * 0.009f)
        drawArc(
            color = line,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(size.width * 0.22f, size.height * 0.09f),
            size = Size(size.width * 0.56f, size.height * 0.62f),
            style = Stroke(width = size.minDimension * 0.012f)
        )
        drawArc(
            color = line.copy(alpha = 0.7f),
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(size.width * 0.28f, size.height * 0.16f),
            size = Size(size.width * 0.44f, size.height * 0.52f),
            style = thin
        )

        val leftCup = androidx.compose.ui.geometry.Rect(
            size.width * 0.13f, size.height * 0.48f, size.width * 0.32f, size.height * 0.81f
        )
        val rightCup = androidx.compose.ui.geometry.Rect(
            size.width * 0.68f, size.height * 0.48f, size.width * 0.87f, size.height * 0.81f
        )
        listOf(leftCup, rightCup).forEach { rect ->
            drawRoundRect(line, rect.topLeft, rect.size, CornerRadius(size.minDimension * 0.08f), style = thin)
            drawRoundRect(
                line.copy(alpha = 0.7f),
                Offset(rect.left + rect.width * 0.19f, rect.top + rect.height * 0.12f),
                Size(rect.width * 0.62f, rect.height * 0.76f),
                CornerRadius(size.minDimension * 0.06f),
                style = thin
            )
        }
        val connector = Path().apply {
            moveTo(size.width * 0.22f, size.height * 0.46f)
            lineTo(size.width * 0.19f, size.height * 0.56f)
            moveTo(size.width * 0.78f, size.height * 0.46f)
            lineTo(size.width * 0.81f, size.height * 0.56f)
        }
        drawPath(connector, line, style = thin)
    }
}
