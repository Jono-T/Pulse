package com.example.ui.insights

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.security.AiSettings

/**
 * Settings card for the opt-in Gemini pacing used by "Sync to audio". Off by default; the key
 * is stored encrypted under the vault key and the card spells out exactly what gets sent.
 */
@Composable
fun OnlinePacingCard(settings: AiSettings, onSave: (AiSettings) -> Unit) {
    var keyDraft by remember { mutableStateOf("") }
    var modelDraft by remember(settings.model) { mutableStateOf(settings.model) }
    val hasKey = settings.apiKey.isNotBlank()

    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Online pacing (Gemini)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (settings.enabled) "On" else "Off",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (settings.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.enabled,
                    onCheckedChange = { onSave(settings.copy(enabled = it)) },
                    modifier = Modifier.testTag("online_pacing_switch")
                )
            }
            Text(
                "When on, Sync to audio sends the track's transcript (text only, with rough loudness levels) to Google's Gemini API so it can understand the scene and set the pace. Audio, journal entries and anything else in your vault never leave the phone. Connections go over HTTPS to that one Google address only. Google's API terms apply to what you send.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                if (hasKey) "API key saved (ends ${settings.apiKey.takeLast(4)}), encrypted with your vault key." else "No API key yet. Create one in Google AI Studio and paste it here.",
                style = MaterialTheme.typography.labelMedium
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it.trim() },
                label = { Text(if (hasKey) "Replace API key" else "Gemini API key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth().testTag("gemini_key_field")
            )
            OutlinedTextField(
                value = modelDraft,
                onValueChange = { modelDraft = it.trim() },
                label = { Text("Model") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        onSave(
                            settings.copy(
                                apiKey = keyDraft.ifBlank { settings.apiKey },
                                model = modelDraft.ifBlank { AiSettings.DEFAULT_MODEL }
                            )
                        )
                        keyDraft = ""
                    },
                    enabled = keyDraft.isNotBlank() || modelDraft != settings.model
                ) { Text("Save") }
                if (hasKey) {
                    OutlinedButton(onClick = { onSave(settings.copy(apiKey = "", enabled = false)); keyDraft = "" }) {
                        Text("Remove key")
                    }
                }
            }
        }
    }
}
