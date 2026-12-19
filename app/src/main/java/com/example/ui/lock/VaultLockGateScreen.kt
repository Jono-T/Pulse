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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.security.BiometricAvailability
import com.example.security.VaultConfigSnapshot
import com.example.ui.LockGateMode

/**
 * Biometric-only lock gate. There is no passphrase field anywhere: unlock is
 * BiometricPrompt(CryptoObject), and the Recovery Key is only for a Keystore key that was
 * invalidated by a biometric enrollment change.
 */
@Composable
fun VaultLockGateScreen(
    config: VaultConfigSnapshot,
    mode: LockGateMode,
    biometricAvailability: BiometricAvailability,
    isDerivingKey: Boolean,
    errorMessage: String?,
    keyInvalidated: Boolean,
    canPromptNow: Boolean,
    onSetupVault: () -> Unit,
    onAutoUnlock: () -> Unit,
    onUnlockVault: () -> Unit,
    onShowRecovery: (Boolean) -> Unit,
    onRecoverVault: (recoveryCode: String) -> Unit,
    onResetVault: () -> Unit
) {
    val bgBrush = Brush.radialGradient(
        colors = listOf(
            MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
            MaterialTheme.colorScheme.background
        )
    )

    // Prompt by itself so unlock is a single touch, but only once the user can actually see
    // Pulse: the screen is on, the phone's own lock screen is gone and Pulse is in front.
    // The gate appears the moment the screen turns off (that's when the vault locks), and
    // prompting then made the biometric sheet pop up while the phone was asleep.
    val canAutoPrompt = config.isInitialized && mode == LockGateMode.UNLOCK && !keyInvalidated &&
        biometricAvailability == BiometricAvailability.Available
    LaunchedEffect(canAutoPrompt, canPromptNow) {
        if (canAutoPrompt && canPromptNow) onAutoUnlock()
    }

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
                Box(modifier = Modifier.padding(18.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = "Pulse lock",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(34.dp)
                    )
                }
            }

            when {
                config.isLegacyPassphraseVault || mode == LockGateMode.LEGACY_UNSUPPORTED ->
                    LegacyVaultCard(isBusy = isDerivingKey, onResetVault = onResetVault)
                !config.isInitialized -> VaultInitialSetupCard(
                    biometricAvailability = biometricAvailability,
                    isDerivingKey = isDerivingKey,
                    errorMessage = errorMessage,
                    onSetupVault = onSetupVault
                )
                mode == LockGateMode.RECOVERY || keyInvalidated -> VaultRecoveryCard(
                    isDerivingKey = isDerivingKey,
                    errorMessage = errorMessage,
                    onRecover = onRecoverVault,
                    onCancel = if (keyInvalidated) null else ({ onShowRecovery(false) }),
                    onResetVault = onResetVault
                )
                else -> VaultUnlockCard(
                    biometricAvailability = biometricAvailability,
                    isDerivingKey = isDerivingKey,
                    errorMessage = errorMessage,
                    onUnlock = onUnlockVault,
                    onShowRecovery = { onShowRecovery(true) }
                )
            }
        }
    }
}

@Composable
private fun VaultInitialSetupCard(
    biometricAvailability: BiometricAvailability,
    isDerivingKey: Boolean,
    errorMessage: String?,
    onSetupVault: () -> Unit
) {
    Text("Create your Pulse vault", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(
        "No network access. Your journal is encrypted with a hardware key that only your fingerprint or face can release.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val blocker = biometricBlockerText(biometricAvailability)
            if (blocker != null) {
                Text(blocker, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            } else {
                Text(
                    "After setup you'll get a one-time Recovery Key. Keep it offline: it's the only way back in if your enrolled biometrics change.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = onSetupVault,
                enabled = !isDerivingKey && blocker == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("initialize_vault_button")
            ) {
                if (isDerivingKey) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Creating vault…")
                } else {
                    Text("Set up with biometrics")
                }
            }
        }
    }
}

@Composable
private fun VaultUnlockCard(
    biometricAvailability: BiometricAvailability,
    isDerivingKey: Boolean,
    errorMessage: String?,
    onUnlock: () -> Unit,
    onShowRecovery: () -> Unit
) {
    Text("Pulse is locked", style = MaterialTheme.typography.headlineMedium)
    Text(
        "Touch the sensor or look at your phone to unlock.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val blocker = biometricBlockerText(biometricAvailability)
            if (blocker != null) {
                Text(blocker, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = onUnlock,
                enabled = !isDerivingKey && blocker == null,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("unlock_vault_button")
            ) {
                if (isDerivingKey) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("Unlocking…")
                } else {
                    Text("Unlock with biometrics")
                }
            }
            TextButton(
                onClick = onShowRecovery,
                modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
            ) {
                Text("Use Recovery Key")
            }
        }
    }
}

@Composable
private fun VaultRecoveryCard(
    isDerivingKey: Boolean,
    errorMessage: String?,
    onRecover: (recoveryCode: String) -> Unit,
    onCancel: (() -> Unit)?,
    onResetVault: () -> Unit
) {
    var recoveryCode by remember { mutableStateOf("") }
    var showErase by remember { mutableStateOf(false) }
    var eraseConfirmed by remember { mutableStateOf(false) }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
        Text("Recover your vault", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
    }
    Text(
        "Enter the 32-character Recovery Key you saved at setup. You'll then confirm with your current biometrics to bind a fresh hardware key.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = recoveryCode,
                onValueChange = { recoveryCode = it },
                label = { Text("Recovery Key (XXXX-XXXX-…)") },
                // Password keyboard type: IMEs don't learn or suggest from this field.
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    capitalization = KeyboardCapitalization.Characters,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("recovery_code_input")
            )
            if (errorMessage != null) {
                Text(errorMessage, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            Button(
                onClick = {
                    val code = recoveryCode
                    recoveryCode = ""
                    onRecover(code)
                },
                enabled = !isDerivingKey && recoveryCode.isNotBlank(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("recover_vault_button")
            ) {
                Text(if (isDerivingKey) "Recovering…" else "Recover and re-bind")
            }
            if (onCancel != null) {
                TextButton(onClick = onCancel, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text("Back to biometric unlock")
                }
            }
        }
    }

    // Escape hatch: without the Recovery Key the vault can never be opened again, so let the
    // user crypto-shred it and set up a fresh one instead of being stuck on this screen.
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!showErase) {
                TextButton(
                    onClick = { showErase = true },
                    enabled = !isDerivingKey,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("show_erase_vault")
                ) {
                    Text("Don't have your Recovery Key?", color = MaterialTheme.colorScheme.error)
                }
            } else {
                Text(
                    "Without the Recovery Key this vault can't be opened. You can erase it and create a new one. " +
                        "Everything in it (entries, sessions and photos) is permanently deleted.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = eraseConfirmed,
                        onCheckedChange = { eraseConfirmed = it },
                        modifier = Modifier.testTag("erase_vault_confirm")
                    )
                    Text("I understand this permanently deletes every entry, session and photo.")
                }
                Button(
                    onClick = onResetVault,
                    enabled = eraseConfirmed && !isDerivingKey,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("erase_vault_button")
                ) {
                    Text("Erase and start over")
                }
                TextButton(
                    onClick = { showErase = false; eraseConfirmed = false },
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)
                ) {
                    Text("Cancel")
                }
            }
        }
    }
}

@Composable
private fun LegacyVaultCard(isBusy: Boolean, onResetVault: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    Text("Vault needs a reset", style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
    Text(
        "This vault was created with Strict Mode or a passphrase-only fallback, which Pulse no longer supports. " +
            "Its key includes that passphrase, so it can't be opened with biometrics alone. Export it from the previous build first, then reset here.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = confirm, onCheckedChange = { confirm = it })
                Text("I understand this permanently deletes every entry, session and photo.")
            }
            Button(
                onClick = onResetVault,
                enabled = confirm && !isBusy,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
            ) {
                Text("Erase and start over")
            }
        }
    }
}

private fun biometricBlockerText(availability: BiometricAvailability): String? = when (availability) {
    BiometricAvailability.Available -> null
    BiometricAvailability.NoneEnrolled ->
        "Enroll a fingerprint or face in system Settings. Pulse unlocks with Class 3 biometrics only."
    BiometricAvailability.NoHardware ->
        "This device has no Class 3 (strong) biometric sensor, which Pulse requires."
    BiometricAvailability.SecurityUpdateRequired ->
        "A security update is required before biometrics can be used."
    BiometricAvailability.TemporarilyUnavailable ->
        "Biometrics are temporarily unavailable. Try again shortly."
}
