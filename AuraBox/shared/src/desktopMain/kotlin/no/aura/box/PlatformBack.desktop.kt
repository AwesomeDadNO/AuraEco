package no.aura.box

import androidx.compose.runtime.Composable

// No system back here: the UI has back buttons, and Esc works with a keyboard.
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {}

@Composable
actual fun KeepPinDialogPosition() = Unit
