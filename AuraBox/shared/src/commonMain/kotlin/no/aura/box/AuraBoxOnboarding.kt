package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import no.aura.box.ui.Night
import no.aura.box.ui.Orange
import no.aura.box.ui.Pill
import no.aura.box.ui.SurfaceColor
import no.aura.connect.handoff.InstalledAuraApp

private enum class BoxOnboardingStep { CHOOSE, RESTORE_CORE, TRANSFER, FRESH }

/**
 * First-run onboarding overlay in AuraBox's native design (`Night`, `SurfaceColor`, `Orange`, `Poppins`).
 * Defaults to English with the full 15-language pill picker at the top.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AuraBoxOnboardingGate(
    platform: AuraPlatform,
    content: @Composable () -> Unit,
) {
    val store = platform.store
    val alreadyDone = remember(store, platform.extensions?.auraSyncServer) {
        store.get("onboarding.completed") == "true" ||
            platform.extensions?.auraSyncServer != null ||
            !store.get("local_profiles").isNullOrBlank()
    }
    var completed by remember { mutableStateOf(alreadyDone) }

    // Ensure saved language is loaded (English default)
    LaunchedEffect(store) {
        val saved = store.get("language")
        I18n.language = if (saved.isNullOrBlank()) Language.EN else Language.fromCode(saved)
    }

    if (completed) {
        content()
        return
    }

    val scope = rememberCoroutineScope()
    val jvmExt = platform.extensions as? no.aura.box.jvm.JvmExtensions
    var step by remember { mutableStateOf(BoxOnboardingStep.CHOOSE) }
    var coreAddress by remember { mutableStateOf("http://192.168.10.239:8989") }
    var corePin by remember { mutableStateOf("") }
    var localApps by remember { mutableStateOf<List<InstalledAuraApp>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var feedback by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(jvmExt) {
        if (jvmExt != null) {
            localApps = runCatching { jvmExt.amp.node.handoff.discoverLocalApps() }.getOrDefault(emptyList())
        }
    }

    fun finish() {
        store.put("onboarding.completed", "true")
        completed = true
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Night)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(horizontal = 28.dp, vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 780.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("AURABOX", color = Orange, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)
                Text(t("Welcome to AuraBox"), color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text(t("Choose how you want to set up this device."), color = Color(0xFFB7C0C5), fontSize = 14.sp)
            }

            // 15-language selector (exact screenshot design)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(SurfaceColor)
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(t("Language"), color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Language.entries.forEach { lang ->
                        val active = I18n.language == lang
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(if (active) Color(0xFF8BE2BC) else Color.White.copy(alpha = 0.06f))
                                .clickable {
                                    I18n.language = lang
                                    store.put("language", lang.code)
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = lang.native,
                                color = if (active) Color(0xFF0A1F18) else Color.White,
                                fontSize = 13.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            )
                        }
                    }
                }
            }

            when (step) {
                BoxOnboardingStep.CHOOSE -> {
                    BoxOnboardingOption(
                        title = t("Restore from AuraCore"),
                        subtitle = t("Restore profiles, settings, and library state from your AuraCore server."),
                        highlighted = true,
                        onClick = { step = BoxOnboardingStep.RESTORE_CORE },
                    )
                    BoxOnboardingOption(
                        title = t("Transfer from Aura App or Device"),
                        subtitle = if (localApps.isNotEmpty()) {
                            localApps.joinToString(" • ") { t("Transfer from %s", it.displayName) }
                        } else {
                            t("Copy your profile and settings from another installed Aura app or paired device.")
                        },
                        highlighted = localApps.isNotEmpty(),
                        onClick = { step = BoxOnboardingStep.TRANSFER },
                    )
                    BoxOnboardingOption(
                        title = t("Start Fresh"),
                        subtitle = t("Create a new Main Profile locally and set up your sources manually."),
                        highlighted = false,
                        onClick = { finish() },
                    )
                }

                BoxOnboardingStep.RESTORE_CORE -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(SurfaceColor)
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(t("Restore from AuraCore"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        OutlinedTextField(
                            value = coreAddress,
                            onValueChange = { coreAddress = it },
                            label = { Text("AuraCore URL") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = corePin,
                            onValueChange = { corePin = it.filter { c -> c.isDigit() }.take(6) },
                            label = { Text(t("Pairing code")) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Pill(t("Back")) { step = BoxOnboardingStep.CHOOSE }
                            Pill(if (busy) t("Syncing …") else t("Pair"), primary = true) {
                                if (busy || jvmExt == null || corePin.length != 6) return@Pill
                                scope.launch {
                                    busy = true
                                    val res = jvmExt.auraCore.pair(coreAddress.trim(), corePin)
                                    busy = false
                                    if (res is no.aura.corelink.CoreResult.Ok) {
                                        finish()
                                    } else {
                                        feedback = (res as? no.aura.corelink.CoreResult.Error)?.description ?: "Pairing failed."
                                    }
                                }
                            }
                        }
                    }
                }

                BoxOnboardingStep.TRANSFER -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(SurfaceColor)
                            .padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(t("Transfer from…"), color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                        if (localApps.isEmpty()) {
                            Text(t("No other Aura apps or devices found yet."), color = Color(0xFFB7C0C5), fontSize = 13.sp)
                        } else {
                            localApps.forEach { app ->
                                Pill(t("Transfer from %s", app.displayName), primary = true) {
                                    if (busy || jvmExt == null) return@Pill
                                    scope.launch {
                                        busy = true
                                        val snap = jvmExt.amp.node.handoff.importFromApp(app.packageId).getOrNull()
                                        if (snap != null) {
                                            jvmExt.amp.applyImportedHandoffSnapshot(snap)
                                            val lang = snap.core.globalPreferences.language
                                            if (lang.isNotBlank()) {
                                                I18n.language = Language.fromCode(lang)
                                                store.put("language", I18n.language.code)
                                            }
                                            finish()
                                        } else {
                                            feedback = "Transfer failed."
                                        }
                                        busy = false
                                    }
                                }
                            }
                        }
                        Pill(t("Back")) { step = BoxOnboardingStep.CHOOSE }
                    }
                }

                BoxOnboardingStep.FRESH -> finish()
            }

            feedback?.let { Text(it, color = Orange, fontSize = 13.sp) }
        }
    }
}

@Composable
private fun BoxOnboardingOption(
    title: String,
    subtitle: String,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(SurfaceColor)
            .then(if (highlighted) Modifier.border(1.5.dp, Orange, RoundedCornerShape(18.dp)) else Modifier)
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(subtitle, color = Color(0xFFB7C0C5), fontSize = 13.sp)
    }
}
