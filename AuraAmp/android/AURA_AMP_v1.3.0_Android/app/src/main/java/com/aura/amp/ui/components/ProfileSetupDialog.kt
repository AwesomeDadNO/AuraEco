package com.aura.amp.ui.components

import com.aura.amp.i18n.tr

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.window.Dialog
import com.aura.amp.data.UserPreferences
import com.aura.amp.ui.theme.*

@Composable
fun ProfileSetupDialog(
    onDismiss: () -> Unit,
    onProfileSaved: (name: String, avatar: String) -> Unit
) {
    val context = LocalContext.current

    var username by remember { mutableStateOf(UserPreferences.getUserName(context)) }
    var selectedAvatar by remember { mutableStateOf(UserPreferences.getUserAvatar(context)) }

    val avatarPlaceholders = listOf("🎧", "🎵", "🔥", "⚡", "😎", "🎤", "🚀")

    Dialog(onDismissRequest = { onDismiss() }) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, AuraBorderGlass, RoundedCornerShape(28.dp)),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = AuraCard) // #242424
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    text = tr("AURA Profile Setup"),
                    style = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, color = AuraTextPrimary)
                )

                Text(
                    text = tr("Enter your name and pick an avatar for your local profile."),
                    style = TextStyle(fontSize = 12.sp, color = AuraTextSecondary)
                )

                // Avatar Display
                Box(
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(AuraOrangeAccent),
                    contentAlignment = Alignment.Center
                ) {
                    Text(selectedAvatar, fontSize = 36.sp)
                }

                // Avatar Placeholders Selector
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(avatarPlaceholders) { emoji ->
                        val isSelected = emoji == selectedAvatar
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(if (isSelected) AuraOrangeAccent else AuraPill)
                                .clickable { selectedAvatar = emoji },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(emoji, fontSize = 20.sp)
                        }
                    }
                }

                // Username Input Field
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text(tr("Username"), color = AuraTextSecondary) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = AuraOrangeAccent,
                        unfocusedBorderColor = AuraFieldBorder
                    )
                )

                // Save Button
                Button(
                    onClick = {
                        val finalName = username.trim().ifBlank { UserPreferences.getUserName(context).ifBlank { "Aura User" } }
                        UserPreferences.setUserName(context, finalName)
                        UserPreferences.setUserAvatar(context, selectedAvatar)
                        UserPreferences.setFirstLaunchCompleted(context)
                        com.aura.amp.repository.AuraSyncManager.onLocalProfileUpdated(context, finalName, selectedAvatar)
                        onProfileSaved(finalName, selectedAvatar)
                        onDismiss()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = AuraOrangeAccent),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(tr("Save Profile"), fontWeight = FontWeight.Bold, color = AuraOnAccent)
                }
            }
        }
    }
}
