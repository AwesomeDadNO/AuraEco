package com.aura.amp.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.aura.amp.i18n.tr
import com.aura.amp.player.AuraEqualizerManager
import com.aura.amp.player.EqPreset
import com.aura.amp.ui.theme.*
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EqualizerSheet(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { AuraEqualizerManager.init(context) }

    val eqState by AuraEqualizerManager.state.collectAsState()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)

    var showSavePresetDialog by remember { mutableStateOf(false) }
    var presetNameInput by remember { mutableStateOf("") }

    if (showSavePresetDialog) {
        AlertDialog(
            onDismissRequest = { showSavePresetDialog = false },
            containerColor = AuraCard,
            title = {
                Text("Lagre egen EQ-preset", color = AuraTextPrimary, fontWeight = FontWeight.Bold)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Gi lydprofilen et eget navn slik at du enkelt kan bytte til den senere:",
                        color = AuraTextSecondary,
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = presetNameInput,
                        onValueChange = { presetNameInput = it },
                        singleLine = true,
                        label = { Text("Navn på preset", color = AuraTextSecondary) },
                        placeholder = { Text("F.eks. Bilen, Sony XM5, Trance Bass", color = AuraTextSecondary) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = AuraOrangeAccent,
                            unfocusedBorderColor = AuraFieldBorder
                        )
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = presetNameInput.trim().isNotBlank(),
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    onClick = {
                        val saved = AuraEqualizerManager.saveCustomPreset(context, presetNameInput)
                        if (saved != null) {
                            Toast.makeText(context, "Lagret preset «${saved.name}»", Toast.LENGTH_SHORT).show()
                        }
                        presetNameInput = ""
                        showSavePresetDialog = false
                    }
                ) {
                    Text("Lagre", color = AuraOnAccent, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showSavePresetDialog = false }) {
                    Text(tr("Cancel"), color = AuraTextSecondary)
                }
            }
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = AuraCard,
        contentColor = AuraTextPrimary,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 6.dp)
                    .width(42.dp)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(AuraTextSecondary.copy(alpha = 0.6f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.92f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Header + Master Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(AuraOrangeAccent.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.GraphicEq,
                            contentDescription = "Equalizer",
                            tint = AuraOrangeAccent,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Column {
                        Text(
                            text = "Equalizer",
                            style = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = if (eqState.enabled) {
                                "Aktiv • ${eqState.activePresetName}" + if (eqState.attached) " • Live lyd" else " • Klar ved avspilling"
                            } else {
                                "Av • Trykk for å aktivere"
                            },
                            style = TextStyle(fontSize = 11.sp, color = if (eqState.enabled) AuraOrangeAccent else AuraTextSecondary)
                        )
                    }
                }

                Switch(
                    checked = eqState.enabled,
                    onCheckedChange = { AuraEqualizerManager.setEnabled(context, it) },
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = AuraOnAccent,
                        checkedTrackColor = AuraOrangeAccent,
                        uncheckedThumbColor = AuraTextSecondary,
                        uncheckedTrackColor = AuraSurfaceVariant
                    )
                )
            }

            HorizontalDivider(color = AuraBorderGlass, thickness = 1.dp)

            // Custom Presets Section
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Mine presets (${eqState.customPresets.size})",
                        style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                    )
                    Button(
                        onClick = {
                            presetNameInput = if (eqState.activePresetName == "Custom" || eqState.activePresetName == "Flat") "" else eqState.activePresetName
                            showSavePresetDialog = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                        shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, tint = AuraOnAccent, modifier = Modifier.size(14.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Lagre ny", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = AuraOnAccent)
                    }
                }

                if (eqState.customPresets.isEmpty()) {
                    Text(
                        text = "Juster båndene under og trykk «Lagre ny» for å lagre din egen lydprofil med valgfritt navn.",
                        style = TextStyle(fontSize = 11.sp, color = AuraTextSecondary)
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(eqState.customPresets, key = { "custom_${it.name}" }) { preset ->
                            EqPresetChip(
                                preset = preset,
                                selected = eqState.enabled && eqState.activePresetName.equals(preset.name, ignoreCase = true),
                                onSelect = { AuraEqualizerManager.applyPreset(context, preset) },
                                onDelete = {
                                    AuraEqualizerManager.deleteCustomPreset(context, preset.name)
                                    Toast.makeText(context, "Slettet «${preset.name}»", Toast.LENGTH_SHORT).show()
                                }
                            )
                        }
                    }
                }
            }

            // Built-in Presets Section
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Forhåndsinnstillinger",
                    style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(eqState.builtInPresets, key = { "builtin_${it.name}" }) { preset ->
                        EqPresetChip(
                            preset = preset,
                            selected = eqState.enabled && eqState.activePresetName.equals(preset.name, ignoreCase = true),
                            onSelect = { AuraEqualizerManager.applyPreset(context, preset) },
                            onDelete = null
                        )
                    }
                }
            }

            // Frequency Band Sliders Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = AuraSurfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Frekvensbånd (dB)",
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        TextButton(
                            onClick = { AuraEqualizerManager.resetFlat(context) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = null, tint = AuraOrangeAccent, modifier = Modifier.size(14.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Nullstill", color = AuraOrangeAccent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }

                    val minDb = eqState.minLevelMb / 100f
                    val maxDb = eqState.maxLevelMb / 100f

                    eqState.bands.forEach { band ->
                        val dbVal = band.levelMb / 100f
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = band.label,
                                    style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                                )
                                Text(
                                    text = String.format("%+.1f dB", dbVal),
                                    style = TextStyle(
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (band.levelMb != 0 && eqState.enabled) AuraOrangeAccent else AuraTextSecondary
                                    )
                                )
                            }
                            Slider(
                                value = dbVal.coerceIn(minDb, maxDb),
                                onValueChange = { newDb ->
                                    if (!eqState.enabled) AuraEqualizerManager.setEnabled(context, true)
                                    AuraEqualizerManager.setBandLevel(context, band.index, (newDb * 100f).roundToInt())
                                },
                                valueRange = minDb..maxDb,
                                colors = SliderDefaults.colors(
                                    thumbColor = AuraOrangeAccent,
                                    activeTrackColor = AuraOrangeAccent,
                                    inactiveTrackColor = Color(0x33FFFFFF)
                                )
                            )
                        }
                    }
                }
            }

            // Bass Boost Card
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, AuraBorderGlass, RoundedCornerShape(20.dp)),
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = AuraSurfaceVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Bass Boost",
                            style = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                        )
                        Text(
                            text = "${(eqState.bassBoostStrength / 10)}%",
                            style = TextStyle(
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (eqState.bassBoostStrength > 0 && eqState.enabled) AuraOrangeAccent else AuraTextSecondary
                            )
                        )
                    }
                    Slider(
                        value = eqState.bassBoostStrength.toFloat(),
                        onValueChange = { v ->
                            if (!eqState.enabled && v > 0f) AuraEqualizerManager.setEnabled(context, true)
                            AuraEqualizerManager.setBassBoost(context, v.roundToInt())
                        },
                        valueRange = 0f..1000f,
                        colors = SliderDefaults.colors(
                            thumbColor = AuraOrangeAccent,
                            activeTrackColor = AuraOrangeAccent,
                            inactiveTrackColor = Color(0x33FFFFFF)
                        )
                    )
                }
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun EqPresetChip(
    preset: EqPreset,
    selected: Boolean,
    onSelect: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) AuraOrangeAccent else AuraSurfaceVariant)
            .border(1.dp, if (selected) AuraOrangeAccent else AuraBorderGlass, RoundedCornerShape(18.dp))
            .clickable { onSelect() }
            .padding(
                start = 14.dp,
                end = if (onDelete != null) 8.dp else 14.dp,
                top = 8.dp,
                bottom = 8.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = preset.name,
            style = TextStyle(
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = if (selected) AuraOnAccent else AuraTextPrimary
            )
        )
        if (onDelete != null) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = "Slett preset",
                tint = if (selected) AuraOnAccent else AuraTextSecondary,
                modifier = Modifier
                    .size(15.dp)
                    .clip(CircleShape)
                    .clickable { onDelete() }
            )
        }
    }
}
