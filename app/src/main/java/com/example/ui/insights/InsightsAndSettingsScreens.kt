package com.example.ui.insights

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.*
import com.example.security.LauncherAlias
import com.example.security.PasswordStrengthEvaluator
import com.example.security.VaultConfigSnapshot
import com.example.ui.SecurityAuditReport
import com.example.ui.components.LocalSuppressNextStopLock
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.ThemePreset
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun InsightsScreen(
    dailyRollups: List<DailyRollupEntity>,
    weeklyRollups: List<WeeklyRollupEntity>,
    histogramBins: List<TimingHistogramBinEntity>,
    techniqueStats: List<TechniqueStatsEntity>,
    coachModel: CoachModelEntity?,
    programs: List<ProgramProgressEntity>,
    completedSessions: List<EdgeSessionEntity>,
    isEdgeModeHidden: Boolean
) {
    val bestTimeOfDay = remember(completedSessions) {
        if (completedSessions.isEmpty()) "Insufficient data"
        else {
            val buckets = completedSessions.groupBy { s ->
                val hr = Calendar.getInstance().apply { timeInMillis = s.startedAt }.get(Calendar.HOUR_OF_DAY)
                when (hr) {
                    in 5..11 -> "Morning"
                    in 12..17 -> "Afternoon"
                    in 18..22 -> "Evening"
                    else -> "Late Night"
                }
            }
            val top = buckets.maxByOrNull { (_, list) -> list.map { it.controlScore }.average() }
            if (top == null) "Insufficient data"
            else "${top.key} (avg ${top.value.map { it.controlScore }.average().toInt()}/100)"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Text("Precomputed Insights", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Calculated incrementally inside SQLCipher",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        item {
            val totalEntries = dailyRollups.sumOf { it.entryCount }
            val activeDays = dailyRollups.count { it.entryCount > 0 }
            val totalKegels = dailyRollups.sumOf { it.kegelCount }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Card(modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("$totalEntries", style = MaterialTheme.typography.displayMedium, color = MaterialTheme.colorScheme.primary)
                        Text("Logged Entries", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Card(modifier = Modifier.weight(1f)) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text("$activeDays", style = MaterialTheme.typography.displayMedium)
                        Text("Active Days", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                if (!isEdgeModeHidden) {
                    Card(modifier = Modifier.weight(1f)) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Text("$totalKegels", style = MaterialTheme.typography.displayMedium)
                            Text("Kegel Routines", style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }

        if (!isEdgeModeHidden) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Control Score Trajectory", style = MaterialTheme.typography.titleMedium)
                        if (weeklyRollups.isEmpty()) {
                            Text("Complete Edge Mode sessions to chart weekly control trajectory.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            WeeklyScoreChart(
                                weeks = weeklyRollups,
                                lineColor = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.fillMaxWidth().height(120.dp)
                            )
                            val nextLevel = programs.firstOrNull { it.isUnlocked && !it.isCompleted }
                            if (nextLevel != null) {
                                val avgScore = weeklyRollups.map { it.avgControlScore }.average()
                                val estDays = if (avgScore >= 75) 5 else 12
                                val targetDate = SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(System.currentTimeMillis() + estDays * 86_400_000L))
                                Text(
                                    "Next Program target: ${nextLevel.programName} • Estimated level-up ~$targetDate",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Time-to-Edge Distribution", style = MaterialTheme.typography.titleMedium)
                        HistogramBarChart(
                            bins = histogramBins,
                            barColor = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.fillMaxWidth().height(120.dp)
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            histogramBins.forEach { b ->
                                Text(b.label, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Recovery & Timing Trend", style = MaterialTheme.typography.titleMedium)
                        if (coachModel != null && coachModel.sampleCount > 0) {
                            Text("Rolling Median Time-to-Edge: ${coachModel.medianTimeToEdgeSec}s (±${coachModel.spreadTimeToEdgeSec}s)")
                            Text("Rolling Median Recovery: ${coachModel.medianRecoverySec}s")
                        } else {
                            Text("No timing samples recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        val allowed = weeklyRollups.sumOf { it.allowedCount }
                        val denied = weeklyRollups.sumOf { it.deniedCount }
                        val lost = weeklyRollups.sumOf { it.lostCount }
                        Text(
                            "Finish Outcome Mix: Allowed $allowed • Denied $denied • Lost Control $lost",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                }
            }

            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Technique Effectiveness & Best Conditions", style = MaterialTheme.typography.titleMedium)
                        Text("Best Time Window: $bestTimeOfDay", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                        if (techniqueStats.isEmpty()) {
                            Text("No protocol or tempo comparisons yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else {
                            techniqueStats.forEach { ts ->
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("${ts.label} (${ts.sessionCount}x)", style = MaterialTheme.typography.bodyMedium)
                                    Text("Avg ${ts.avgControlScore.toInt()}/100", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WeeklyScoreChart(
    weeks: List<WeeklyRollupEntity>,
    lineColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.drawWithCache {
            val path = Path()
            onDrawBehind {
                if (weeks.size == 1) {
                    val y = size.height - ((weeks[0].avgControlScore / 100f) * (size.height - 16f)) - 8f
                    drawCircle(lineColor, radius = 6.dp.toPx(), center = Offset(size.width / 2f, y))
                    return@onDrawBehind
                }
                path.reset()
                weeks.forEachIndexed { idx, w ->
                    val x = (idx.toFloat() / (weeks.size - 1)) * (size.width - 16f) + 8f
                    val y = size.height - ((w.avgControlScore / 100f) * (size.height - 16f)) - 8f
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = lineColor, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round))
            }
        }
    )
}

@Composable
private fun HistogramBarChart(
    bins: List<TimingHistogramBinEntity>,
    barColor: Color,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier.drawWithCache {
            onDrawBehind {
                if (bins.isEmpty()) return@onDrawBehind
                val maxCount = (bins.maxOfOrNull { it.count } ?: 1).coerceAtLeast(1).toFloat()
                val slotW = size.width / bins.size
                bins.forEachIndexed { idx, bin ->
                    val barH = (bin.count / maxCount) * (size.height - 12f)
                    val left = idx * slotW + slotW * 0.2f
                    val barW = slotW * 0.6f
                    drawRect(
                        color = if (bin.count > 0) barColor else barColor.copy(alpha = 0.2f),
                        topLeft = Offset(left, size.height - barH.coerceAtLeast(4f)),
                        size = Size(barW, barH.coerceAtLeast(4f))
                    )
                }
            }
        }
    )
}

@Composable
fun SettingsAndSecurityScreen(
    config: VaultConfigSnapshot,
    featureSettings: VaultFeatureSettingsEntity,
    activeChallenge: ChallengeEntity?,
    auditReport: SecurityAuditReport,
    isBusy: Boolean,
    onUpdateTheme: (ThemePreset, AccentPalette) -> Unit,
    onSwitchAlias: (LauncherAlias) -> Unit,
    onUpdateFeatureSettings: ((VaultFeatureSettingsEntity) -> VaultFeatureSettingsEntity) -> Unit,
    onConfigureStrictMode: (enable: Boolean, passphrase: String?, wipeAfter: Int) -> Unit,
    onEndChallengeEscapeHatch: (ChallengeEntity) -> Unit,
    onExportArchive: (Uri, String) -> Unit,
    onImportArchive: (Uri, String) -> Unit,
    onLockNow: () -> Unit
) {
    var exportPassword by remember { mutableStateOf("") }
    var importPassword by remember { mutableStateOf("") }
    var strictPassphrase by remember { mutableStateOf("") }
    var wipeThreshold by remember(config.wipeAfterFailures) { mutableIntStateOf(config.wipeAfterFailures) }
    val exportStrength = remember(exportPassword) { PasswordStrengthEvaluator.evaluate(exportPassword) }
    val suppressNextStopLock = LocalSuppressNextStopLock.current

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null && exportPassword.isNotEmpty()) {
            onExportArchive(uri, exportPassword)
            exportPassword = ""
        }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && importPassword.isNotEmpty()) {
            onImportArchive(uri, importPassword)
            importPassword = ""
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Vault & Theme Studio", style = MaterialTheme.typography.headlineMedium)
                Button(onClick = onLockNow) { Text("Lock Now") }
            }
        }

        // Live Security Audit Panel
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Live Security Audit", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    AuditRow("INTERNET permission absent", auditReport.hasNoInternetPermission)
                    AuditRow("Cloud auto-backup disabled", auditReport.allowBackupDisabled)
                    AuditRow("FLAG_SECURE (Recents blocked)", auditReport.flagSecureActive)
                    AuditRow("Keystore hardware-backed", auditReport.keystoreHardwareBacked)
                    AuditRow("StrongBox secure element", auditReport.keystoreStrongBoxBacked)
                    AuditRow("Strict Mode (Argon2id + Keystore)", auditReport.strictModeEnabled)
                    Text("SQLCipher Engine: ${auditReport.sqlCipherVersion}", style = MaterialTheme.typography.labelMedium)
                    Text(
                        "Manifest permissions: ${auditReport.requestedPermissions.joinToString { it.substringAfterLast('.') }.ifEmpty { "None" }}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        // Customizable Theme Studio
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Theme & Accent", style = MaterialTheme.typography.titleMedium)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ThemePreset.entries.forEach { preset ->
                            FilterChip(
                                selected = config.themePreset == preset,
                                onClick = { onUpdateTheme(preset, config.accentPalette) },
                                label = { Text(preset.label) }
                            )
                        }
                    }
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AccentPalette.entries.forEach { acc ->
                            FilterChip(
                                selected = config.accentPalette == acc,
                                onClick = { onUpdateTheme(config.themePreset, acc) },
                                label = { Text(acc.label) }
                            )
                        }
                    }
                }
            }
        }

        // Discreet Launcher Alias Switcher
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Discreet Launcher Icon & Name", style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        LauncherAlias.entries.forEach { alias ->
                            FilterChip(
                                selected = config.activeAlias == alias,
                                onClick = { onSwitchAlias(alias) },
                                label = { Text(alias.displayName) }
                            )
                        }
                    }
                }
            }
        }

        // Edge Mode Privacy & Guardrail Settings
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Edge Mode Controls & Discretion", style = MaterialTheme.typography.titleMedium)
                    SettingSwitchRow(
                        title = "Hide Edge Mode",
                        subtitle = "Hides the Edge tab, Insights charts, and session filters while keeping data encrypted.",
                        checked = featureSettings.isEdgeModeHidden,
                        onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(isEdgeModeHidden = v) } },
                        modifier = Modifier.testTag("hide_edge_mode_switch")
                    )
                    SettingSwitchRow(
                        title = "Volume Buttons Control Session",
                        subtitle = "Volume Up = Edge, Volume Down = Pause/Resume in foreground.",
                        checked = featureSettings.enableVolumeButtonInput,
                        onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(enableVolumeButtonInput = v) } }
                    )
                    SettingSwitchRow(
                        title = "Rest-Day Streak Awareness",
                        subtitle = "Counts planned rest days as valid so streaks never push daily sessions.",
                        checked = featureSettings.allowRestDaysInStreak,
                        onCheckedChange = { v -> onUpdateFeatureSettings { it.copy(allowRestDaysInStreak = v) } }
                    )
                    Text("Max Session Length: ${featureSettings.maxSessionMinutes} min")
                    Slider(
                        value = featureSettings.maxSessionMinutes.toFloat(),
                        onValueChange = { m -> onUpdateFeatureSettings { it.copy(maxSessionMinutes = m.toInt()) } },
                        valueRange = 15f..120f
                    )
                    if (activeChallenge != null) {
                        OutlinedButton(
                            onClick = { onEndChallengeEscapeHatch(activeChallenge) },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Challenge Escape Hatch (End Early Without Penalty)")
                        }
                    }
                }
            }
        }

        // Strict Mode & N-Strike Wipe
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Strict Mode & Auto-Wipe", style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (config.isStrictModeEnabled) "Strict Mode is ACTIVE (Keystore + Argon2id Passphrase)"
                        else "Standard Mode (Keystore biometric/PIN only)",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    OutlinedTextField(
                        value = strictPassphrase,
                        onValueChange = { strictPassphrase = it },
                        label = { Text(if (config.isStrictModeEnabled) "New Vault Passphrase (optional)" else "Set Strict Mode Passphrase (min 8 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Wipe after failed attempts: ${if (wipeThreshold == 0) "Off" else "$wipeThreshold attempts"}")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(0, 3, 5, 10).forEach { n ->
                            FilterChip(
                                selected = wipeThreshold == n,
                                onClick = { wipeThreshold = n },
                                label = { Text(if (n == 0) "Off" else "$n") }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                onConfigureStrictMode(true, strictPassphrase.takeIf { it.length >= 8 }, wipeThreshold)
                                strictPassphrase = ""
                            },
                            enabled = !isBusy && strictPassphrase.length >= 8
                        ) { Text(if (config.isStrictModeEnabled) "Rotate Strict Key" else "Enable Strict Mode") }
                        if (config.isStrictModeEnabled && !config.isDeviceCredentialOnlyFallback) {
                            OutlinedButton(
                                onClick = { onConfigureStrictMode(false, null, 0) },
                                enabled = !isBusy
                            ) { Text("Switch to Standard") }
                        }
                    }
                }
            }
        }

        // Password-Encrypted .pulsevault v3 Export / Import
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Manual Encrypted Archive (.pulsevault v3)", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Streaming Argon2id + chunked AES-256-GCM archive. No cloud backup.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = exportPassword,
                        onValueChange = { exportPassword = it },
                        label = { Text("Export Archive Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("export_password_input")
                    )
                    LinearProgressIndicator(progress = { (exportStrength.score + 1) / 5f }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Strength: ${exportStrength.label} (min Good required) • ${exportStrength.feedback}",
                        style = MaterialTheme.typography.labelSmall
                    )
                    Button(
                        onClick = {
                            suppressNextStopLock()
                            exportLauncher.launch("pulse_backup_${System.currentTimeMillis() / 1000}.pulsevault")
                        },
                        enabled = !isBusy && exportStrength.score >= 2,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("export_vault_button")
                    ) { Text(if (isBusy) "Encrypting Archive…" else "Export .pulsevault") }

                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

                    OutlinedTextField(
                        value = importPassword,
                        onValueChange = { importPassword = it },
                        label = { Text("Import Archive Password") },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedButton(
                        onClick = {
                            suppressNextStopLock()
                            importLauncher.launch(arrayOf("*/*"))
                        },
                        enabled = !isBusy && importPassword.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) { Text("Restore from .pulsevault (v1 / v2 / v3)") }
                }
            }
        }
    }
}

@Composable
private fun AuditRow(label: String, passed: Boolean) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Text(
            if (passed) "VERIFIED" else "CHECK",
            style = MaterialTheme.typography.labelMedium,
            color = if (passed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
        )
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, modifier = modifier)
    }
}
