package no.aura.box

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun ProfileDangerZone(delete: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().background(Color(0xFF8F2029), RoundedCornerShape(14.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(t("Danger zone"), color = Color.White, fontWeight = FontWeight.Bold)
        TextButton(onClick = { confirmation = ""; confirming = true }) {
            Text(t("Delete my account"), color = Color.White)
        }
    }
    if (confirming) AlertDialog(onDismissRequest = { confirming = false }, title = { Text(t("Delete my account")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("This deletes your profile and its local data from this device. Type delete to confirm."))
                OutlinedTextField(confirmation, { confirmation = it.take(12) }, singleLine = true, label = { Text("delete") })
            }
        },
        confirmButton = { TextButton(enabled = confirmation == "delete", onClick = { confirming = false; delete() }) {
            Text(t("Delete my account"))
        } }, dismissButton = { TextButton(onClick = { confirming = false }) { Text(t("Cancel")) } })
}
