package no.aura.box.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.box.t

class AuraHomeOptions private constructor(
    private val mode: String?, private val modes: List<String>,
    private val fan: String?, private val fans: List<String>,
    private val track: String, private val volume: Int?,
) {
    companion object {
        fun parse(device: Map<*, *>): AuraHomeOptions {
            val media = device["media"] as? Map<*, *>
            return AuraHomeOptions(device["mode"] as? String, options(device["modes"]),
                device["fan"] as? String, options(device["fans"]),
                listOfNotNull(media?.get("title") as? String, media?.get("artist") as? String)
                    .filter(String::isNotBlank).joinToString(" · ").take(180),
                (media?.get("volume") as? Number)?.toInt()?.takeIf { it in 0..100 })
        }

        private fun options(value: Any?) = (value as? List<*>).orEmpty().filterIsInstance<String>()
            .filter { it.length in 1..32 }.distinct().take(12)
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    fun Controls(id: String, onAction: (String, Double?, String?) -> Unit) {
        if (modes.isNotEmpty()) Choices(t("Mode"), modes, mode) { onAction("mode", null, it) }
        if (fans.isNotEmpty()) Choices(t("Fan speed"), fans, fan) { onAction("fan", null, it) }
        if (track.isNotEmpty()) Text(track, color = Color.LightGray, fontSize = 12.sp)
        val sonos = id.startsWith("sonos:")
        if (sonos || id.startsWith("cast:")) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (sonos) {
                    FilterButton(t("Previous"), false) { onAction("previous", null, null) }
                    FilterButton(t("Next"), false) { onAction("next", null, null) }
                }
                volume?.let { level ->
                    FilterButton(t("Volume −"), false) { onAction("volume", (level - 5).coerceAtLeast(0).toDouble(), null) }
                    FilterButton(t("Volume +"), false) { onAction("volume", (level + 5).coerceAtMost(100).toDouble(), null) }
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun Choices(label: String, values: List<String>, selected: String?, choose: (String) -> Unit) {
        Text(label, color = Color.LightGray, fontSize = 12.sp)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            values.forEach { value -> FilterButton(t(value), value == selected) { choose(value) } }
        }
    }
}

