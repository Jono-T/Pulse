package com.example.ui.lock

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.security.PasswordStrengthEvaluator
import com.example.security.VaultConfigSnapshot

@Composable
fun VaultLockGateScreen(
    config: VaultConfigSnapshot,
    isDerivingKey: Boolean,
    errorMessage: String?,
    keyInvalidated: Boolean,
    noDeviceLockAvailable: Boolean,
    onSetupVault: (strictMode: Boolean, passphrase: String) -> Unit,
    onUnlockVault: (passphrase: String?) -> Unit,
    onRecoverVault: (recoveryCode: String, passphrase: String?) -> Unit
) {
    val bgBrush = Brush.radialGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
            MaterialTheme.colorScheme.background
        )
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(bgBrush)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 460.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.primaryContainer,
                tonalElevation = 2.dp
            ) {
                Box(
                    modifier = Modifier.padding(18.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Pulse cryptographic lock",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            if (!config.isInitialized) {
                VaultInitialSetupCard(
                    isDerivingKey = isDerivingKey,
                    noDeviceLockAvailable = noDeviceLockAvailable,
                    errorMessage = errorMessage,
                    onSetupVault = onSetupVault
                )
            } else if (keyInvalidated) {
                VaultRecoveryCard(
                    isStrict = config.isStrictModeEnabled || config.isDeviceCredentialOnlyFallback,
                    isDerivingKey = isDerivingKey,
                    errorMessage = errorMessage,
                    onRecover = onRecoverVault
                )
            } else {
                VaultUnlockCard(
                    config = config,
                    isDerivingKey = isDerivingKey,
                    errorMessage = errorMessage,
                    onUnlock = onUnlockVault,
                    onSwitchToRecovery = onRecoverVault
                )
            }
        }
    }
}

@Composable
private fun VaultInitialSetupCard(
    isDerivingKey: Boolean,
    noDeviceLockAvailable: Boolean,
    errorMessage: String?,
    onSetupVault: (strictMode: Boolean, passphrase: String) -> Unit
) {
    var strictMode by remember { mutableStateOf(noDeviceLockAvailable) }
    var passphrase by remember { mutableStateOf("") }
    var confirmPassphrase by remember { mutableStateOf("") }
    val strength = remember(passphrase) { PasswordStrengthEvaluator.evaluate(passphrase) }

    Text(
        text = "Initialize Pulse Vault",
        style = MaterialTheme.typography.headlineMedium,
        textAlign = TextAlign.Center
    )
    Text(
        text = "Zero network permissions. Hardware-bound SQLCipher database & encrypted media storage.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Strict Mode Passphrase", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (noDeviceLockAvailable) "Required because no device lock screen is enrolled."
                        else "Require Keystore biometric + an app-specific Argon2id passphrase.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = strictMode,
                    onCheckedChange = { if (!noDeviceLockAvailable) strictMode = it },
                    modifier = Modifier.testTag("setup_strict_switch")
                )
            }

            if (strictMode) {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Vault Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("setup_passphrase_input")
                )
                LinearProgressIndicator(
                    progress = { (strength.score + 1) / 5f },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Strength: ${strength.label} • ${strength.feedback}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = confirmPassphrase,
                    onValueChange = { confirmPassphrase = it },
                    label = { Text("Confirm Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            Button(
                onClick = { onSetupVault(strictMode, passphrase) },
                enabled = !isDerivingKey && (!strictMode || (passphrase.length >= 8 && passphrase == confirmPassphrase)),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("initialize_vault_button")
            ) {
                if (isDerivingKey) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Deriving Argon2id Vault Keys…")
                } else {
                    Text(if (noDeviceLockAvailable) "Create Passphrase Vault" else "Bind Keystore & Unlock")
                }
            }
        }
    }
}

@Composable
private fun VaultUnlockCard(
    config: VaultConfigSnapshot,
    isDerivingKey: Boolean,
    errorMessage: String?,
    onUnlock: (passphrase: String?) -> Unit,
    onSwitchToRecovery: (recoveryCode: String, passphrase: String?) -> Unit
) {
    var passphrase by remember { mutableStateOf("") }
    var showRecovery by remember { mutableStateOf(false) }

    if (showRecovery) {
        VaultRecoveryCard(
            isStrict = config.isStrictModeEnabled || config.isDeviceCredentialOnlyFallback,
            isDerivingKey = isDerivingKey,
            errorMessage = errorMessage,
            onRecover = onSwitchToRecovery,
            onCancel = { showRecovery = false }
        )
        return
    }

    Text("Pulse Vault Locked", style = MaterialTheme.typography.headlineMedium)
    Text(
        if (config.isStrictModeEnabled) "Strict Mode: Hardware Keystore + Argon2id Passphrase required"
        else "Cryptographic unlock via hardware Keystore",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (config.isStrictModeEnabled || config.isDeviceCredentialOnlyFallback) {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Vault Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false
                    ),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("unlock_passphrase_input")
                )
            }

            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }

            Button(
                onClick = {
                    val pw = passphrase
                    passphrase = ""
                    onUnlock(pw.ifEmpty { null })
                },
                enabled = !isDerivingKey && (!(config.isStrictModeEnabled || config.isDeviceCredentialOnlyFallback) || passphrase.isNotEmpty()),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("unlock_vault_button")
            ) {
                if (isDerivingKey) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Deriving Key (Argon2id)…")
                } else {
                    Text(if (config.isDeviceCredentialOnlyFallback) "Unlock with Passphrase" else "Unlock Vault")
                }
            }

            TextButton(
                onClick = { showRecovery = true },
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
            ) {
                Text("Recovery Code")
            }
        }
    }
}

@Composable
private fun VaultRecoveryCard(
    isStrict: Boolean,
    isDerivingKey: Boolean,
    errorMessage: String?,
    onRecover: (recoveryCode: String, passphrase: String?) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    var recoveryCode by remember { mutableStateOf("") }
    var passphrase by remember { mutableStateOf("") }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
        Text("Vault Key Recovery", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    }
    Text(
        "Enter your 32-character Recovery Code to restore your vault and bind a fresh Keystore key.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = recoveryCode,
                onValueChange = { recoveryCode = it },
                label = { Text("Recovery Code (XXXX-XXXX-…)") },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().testTag("recovery_code_input")
            )
            if (isStrict) {
                OutlinedTextField(
                    value = passphrase,
                    onValueChange = { passphrase = it },
                    label = { Text("Vault Passphrase") },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = { onRecover(recoveryCode, passphrase.ifEmpty { null }) },
                enabled = !isDerivingKey && recoveryCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("recover_vault_button")
            ) {
                Text(if (isDerivingKey) "Recovering…" else "Recover & Re-Bind Vault")
            }
            if (onCancel != null) {
                TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text("Back to Unlock")
                }
            }
        }
    }
}
