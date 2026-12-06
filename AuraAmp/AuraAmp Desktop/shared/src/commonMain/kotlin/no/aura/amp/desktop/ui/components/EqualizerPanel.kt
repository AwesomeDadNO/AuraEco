package no.aura.amp.desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import no.aura.amp.desktop.audio.EQ_BAND_LABELS
import no.aura.amp.desktop.audio.EqualizerState
import no.aura.amp.desktop.i18n.t
import no.aura.amp.desktop.theme.AuraColors
import kotlin.math.roundToInt

/**
 * Reusable 10-band studio Equalizer component powered by real libVLC DSP:
 *  - Used both as a floating popover from the bottom player bar (`compact = true`)
 *  - And full-width inside `ProfileScreen` (Brukerinnstillinger) (`compact = false`).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqualizerPanel(
    state: EqualizerState,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (String) -> Unit,
    onSetPreamp: (Float) -> Unit,
    onSetBand: (Int, Float) -> Unit,
    onSaveCustomPreset: (String) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onResetFlat: () -> Unit,
    compact: Boolean = false,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var presetNameInput by remember { mutableStateOf("") }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (compact) {
                    Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFA16181B))
                        .border(1.dp, AuraColors.AccentBorder, RoundedCornerShape(14.dp))
                        .padding(16.dp)
                } else {
                    Modifier
                }
            ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header row: Title + Active Toggle + Flat Reset + optional Close
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Equalizer,
                    contentDescription = null,
                    tint = if (state.enabled) AuraColors.Accent else AuraColors.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
                Column {
                    Text(
                        text = t("10-BAND EQUALIZER (DSP)"),
                        color = AuraColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                    )
                    Text(
                        text = if (state.enabled) t("Active • Real-time audio processing") else t("Off (Pass-through / Bit-perfect)"),
                        color = AuraColors.TextSecondary,
                        fontSize = 11.5.sp,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(if (state.enabled) AuraColors.Accent else Color.White.copy(alpha = 0.08f))
                        .clickable { onToggleEnabled(!state.enabled) }
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = if (state.enabled) t("EQ ON") else t("EQ OFF"),
                        color = if (state.enabled) Color.White else AuraColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White.copy(alpha = 0.07f))
                        .clickable(onClick = onResetFlat)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = t("Reset"), tint = AuraColors.TextSecondary, modifier = Modifier.size(13.dp))
                        Text("Flat", color = AuraColors.TextPrimary, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }

                if (onClose != null) {
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable(onClick = onClose),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = t("Close"), tint = AuraColors.TextSecondary, modifier = Modifier.size(15.dp))
                    }
                }
            }
        }

        // Preset pills (built-in + user saved)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            state.allPresets.forEach { preset ->
                val isSelected = state.activePresetId == preset.id
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            if (isSelected) AuraColors.Accent.copy(alpha = 0.22f)
                            else Color.White.copy(alpha = 0.06f)
                        )
                        .border(
                            1.dp,
                            if (isSelected) AuraColors.Accent else Color.White.copy(alpha = 0.10f),
                            RoundedCornerShape(16.dp),
                        )
                        .clickable { onSelectPreset(preset.id) }
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = preset.name,
                        color = if (isSelected) AuraColors.Accent else AuraColors.TextPrimary,
                        fontSize = 11.5.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                    )
                    if (!preset.isBuiltIn) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Slett preset",
                            tint = AuraColors.TextMuted,
                            modifier = Modifier
                                .size(13.dp)
                                .clickable { onDeleteCustomPreset(preset.id) },
                        )
                    }
                }
            }
        }

        // Preamp slider
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "PREAMP",
                color = AuraColors.TextSecondary,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.width(56.dp),
            )
            Slider(
                value = state.preampDb,
                onValueChange = onSetPreamp,
                valueRange = -12f..12f,
                modifier = Modifier.weight(1f).height(24.dp),
                colors = SliderDefaults.colors(
                    thumbColor = AuraColors.Accent,
                    activeTrackColor = AuraColors.Accent,
                    inactiveTrackColor = AuraColors.ProgressTrack,
                ),
            )
            Text(
                text = formatDb(state.preampDb),
                color = AuraColors.TextPrimary,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.width(46.dp),
            )
        }

        // 10 frequency bands in a clean 2-column grid (5 bands left, 5 bands right) for smooth desktop dragging
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in 0..4) {
                    EqBandRow(
                        label = EQ_BAND_LABELS[i],
                        value = state.bands.getOrElse(i) { 0f },
                        onChange = { onSetBand(i, it) },
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (i in 5..9) {
                    EqBandRow(
                        label = EQ_BAND_LABELS[i],
                        value = state.bands.getOrElse(i) { 0f },
                        onChange = { onSetBand(i, it) },
                    )
                }
            }
        }

        // Save custom named preset row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(34.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(AuraColors.CardSurfaceSubtle)
                    .border(1.dp, AuraColors.Hairline, RoundedCornerShape(8.dp))
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (presetNameInput.isEmpty()) {
                    Text(t("Save custom preset (e.g. Headphones, Living Room)…"), color = AuraColors.TextMuted, fontSize = 12.sp)
                }
                BasicTextField(
                    value = presetNameInput,
                    onValueChange = { presetNameInput = it },
                    singleLine = true,
                    textStyle = TextStyle(color = AuraColors.TextPrimary, fontSize = 12.5.sp),
                    cursorBrush = SolidColor(AuraColors.Accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(
                modifier = Modifier
                    .height(34.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(AuraColors.Accent)
                    .clickable {
                        if (presetNameInput.isNotBlank()) {
                            onSaveCustomPreset(presetNameInput.trim())
                            presetNameInput = ""
                        }
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                Text(t("Save Preset"), color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun EqBandRow(
    label: String,
    value: Float,
    onChange: (Float) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            color = AuraColors.TextSecondary,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.width(42.dp),
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = -12f..12f,
            modifier = Modifier.weight(1f).height(22.dp),
            colors = SliderDefaults.colors(
                thumbColor = AuraColors.Accent,
                activeTrackColor = AuraColors.Accent,
                inactiveTrackColor = AuraColors.ProgressTrack,
            ),
        )
        Text(
            text = formatDb(value),
            color = if (value != 0f) AuraColors.AccentSoft else AuraColors.TextMuted,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.width(42.dp),
        )
    }
}

private fun formatDb(v: Float): String {
    val rounded = (v * 10f).roundToInt() / 10f
    return if (rounded > 0f) "+${rounded}dB" else "${rounded}dB"
}
