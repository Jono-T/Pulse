package com.example.ui

import android.app.Application
import android.content.ComponentName
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.view.WindowManager
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.profileinstaller.ProfileInstaller
import com.example.PulseApp
import com.example.archive.ArchiveImportSummary
import com.example.archive.PulseVaultArchiveService
import com.example.data.*
import com.example.engine.SessionCheckpoint
import com.example.security.*
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.ThemePreset
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

enum class LockGateMode { UNLOCK, RECOVERY, LEGACY_UNSUPPORTED }

data class SecurityAuditReport(
    val checks: List<SecurityCheck>,
    val overall: CheckLevel,
    val sqlCipherVersion: String,
    val requestedPermissions: List<String>
)

@OptIn(ExperimentalCoroutinesApi::class)
class VaultViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as PulseApp
    val configStore = app.vaultConfigStore
    val keystoreManager = app.keystoreManager
    val keySession = app.keySession
    val repository = app.repository
    val photoVault = app.photoVaultManager
    val archiveService = PulseVaultArchiveService(app, repository, photoVault)

    val configFlow: StateFlow<VaultConfigSnapshot?> = configStore.configFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _isUnlocked = MutableStateFlow(false)
    val isUnlocked: StateFlow<Boolean> = _isUnlocked.asStateFlow()

    private val _isDerivingKey = MutableStateFlow(false)
    val isDerivingKey: StateFlow<Boolean> = _isDerivingKey.asStateFlow()

    private val _lockError = MutableStateFlow<String?>(null)
    val lockError: StateFlow<String?> = _lockError.asStateFlow()

    private val _keyInvalidated = MutableStateFlow(false)
    val keyInvalidated: StateFlow<Boolean> = _keyInvalidated.asStateFlow()

    private val _justGeneratedRecoveryCode = MutableStateFlow<String?>(null)
    val justGeneratedRecoveryCode: StateFlow<String?> = _justGeneratedRecoveryCode.asStateFlow()

    private val _promptExportAfterRecovery = MutableStateFlow(false)
    val promptExportAfterRecovery: StateFlow<Boolean> = _promptExportAfterRecovery.asStateFlow()

    private val _pendingCheckpointedSession = MutableStateFlow<SessionCheckpoint?>(null)
    val pendingCheckpointedSession: StateFlow<SessionCheckpoint?> = _pendingCheckpointedSession.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    // Decrypted live data streams (cleared on lock)
    private val _featureSettings = MutableStateFlow(VaultFeatureSettingsEntity())
    val featureSettings: StateFlow<VaultFeatureSettingsEntity> = _featureSettings.asStateFlow()

    private val _tags = MutableStateFlow<List<TagEntity>>(emptyList())
    val tags: StateFlow<List<TagEntity>> = _tags.asStateFlow()

    private val _dailyRollups = MutableStateFlow<List<DailyRollupEntity>>(emptyList())
    val dailyRollups: StateFlow<List<DailyRollupEntity>> = _dailyRollups.asStateFlow()

    private val _weeklyRollups = MutableStateFlow<List<WeeklyRollupEntity>>(emptyList())
    val weeklyRollups: StateFlow<List<WeeklyRollupEntity>> = _weeklyRollups.asStateFlow()

    private val _histogramBins = MutableStateFlow<List<TimingHistogramBinEntity>>(emptyList())
    val histogramBins: StateFlow<List<TimingHistogramBinEntity>> = _histogramBins.asStateFlow()

    private val _techniqueStats = MutableStateFlow<List<TechniqueStatsEntity>>(emptyList())
    val techniqueStats: StateFlow<List<TechniqueStatsEntity>> = _techniqueStats.asStateFlow()

    private val _pinnedRoutines = MutableStateFlow<List<RoutineTemplateEntity>>(emptyList())
    val pinnedRoutines: StateFlow<List<RoutineTemplateEntity>> = _pinnedRoutines.asStateFlow()

    private val _allRoutines = MutableStateFlow<List<RoutineTemplateEntity>>(emptyList())
    val allRoutines: StateFlow<List<RoutineTemplateEntity>> = _allRoutines.asStateFlow()

    private val _coachModel = MutableStateFlow<CoachModelEntity?>(null)
    val coachModel: StateFlow<CoachModelEntity?> = _coachModel.asStateFlow()

    private val _programs = MutableStateFlow<List<ProgramProgressEntity>>(emptyList())
    val programs: StateFlow<List<ProgramProgressEntity>> = _programs.asStateFlow()

    private val _achievements = MutableStateFlow<List<AchievementEntity>>(emptyList())
    val achievements: StateFlow<List<AchievementEntity>> = _achievements.asStateFlow()

    private val _cards = MutableStateFlow<List<ChallengeCardEntity>>(emptyList())
    val cards: StateFlow<List<ChallengeCardEntity>> = _cards.asStateFlow()

    private val _activeChallenge = MutableStateFlow<ChallengeEntity?>(null)
    val activeChallenge: StateFlow<ChallengeEntity?> = _activeChallenge.asStateFlow()

    private val _quests = MutableStateFlow<List<QuestEntity>>(emptyList())
    val quests: StateFlow<List<QuestEntity>> = _quests.asStateFlow()

    private val _kegels = MutableStateFlow<List<KegelSessionEntity>>(emptyList())
    val kegels: StateFlow<List<KegelSessionEntity>> = _kegels.asStateFlow()

    /** The few latest sessions, for the post-session comparison picker. */
    private val _recentSessions = MutableStateFlow<List<EdgeSessionEntity>>(emptyList())
    val recentSessions: StateFlow<List<EdgeSessionEntity>> = _recentSessions.asStateFlow()

    private val _hourOfDayStats = MutableStateFlow<List<HourOfDayStat>>(emptyList())
    val hourOfDayStats: StateFlow<List<HourOfDayStat>> = _hourOfDayStats.asStateFlow()

    // History filter state
    val searchQuery = MutableStateFlow("")
    val selectedTagFilter = MutableStateFlow<String?>(null)
    val selectedContextFilter = MutableStateFlow<String?>(null)

    val pagedHistory: Flow<PagingData<EntrySummaryProjection>> = combine(
        isUnlocked,
        featureSettings,
        selectedContextFilter,
        selectedTagFilter,
        searchQuery
    ) { unlocked, settings, ctx, tag, query ->
        Tuple5(unlocked, !settings.isEdgeModeHidden, ctx, tag, query)
    }.flatMapLatest { (unlocked, includeEdge, ctx, tag, query) ->
        if (!unlocked) {
            flowOf(PagingData.empty())
        } else {
            repository.pagedEntries(includeEdge, ctx, tag, query)
        }
    }.cachedIn(viewModelScope)

    private var collectionJob: kotlinx.coroutines.Job? = null
    private val json = Json { ignoreUnknownKeys = true }

    /** Lock-gate screen the user should see; drives the biometric-only flow. */
    private val _lockGateMode = MutableStateFlow(LockGateMode.UNLOCK)
    val lockGateMode: StateFlow<LockGateMode> = _lockGateMode.asStateFlow()

    fun biometricAvailability(): BiometricAvailability = keystoreManager.biometricAvailability()

    fun beginInitialSetup(activity: FragmentActivity) {
        _lockError.value = null
        when (val cipherInit = keystoreManager.initEncryptCipher()) {
            is CipherInitResult.Ready -> BiometricAuthHelper.authenticateWithCrypto(
                activity = activity,
                title = "Create your Pulse vault",
                subtitle = "Bind the vault key to your fingerprint or face",
                negativeButtonText = "Cancel",
                cipher = cipherInit.cipher,
                onSuccess = { authedCipher ->
                    viewModelScope.launch {
                        _isDerivingKey.value = true
                        try {
                            val code = try {
                                keySession.initializeVault(authedCipher)
                            } catch (e: Exception) {
                                // Nothing was created yet, so the half-made key can go.
                                keystoreManager.deleteWrapKey()
                                _lockError.value = e.message ?: "Setup failed"
                                return@launch
                            }
                            _justGeneratedRecoveryCode.value = code
                            // The vault now exists; a database problem must not delete its key.
                            openVaultAfterUnlock()
                        } finally {
                            _isDerivingKey.value = false
                        }
                    }
                },
                onFailure = { failure ->
                    keystoreManager.deleteWrapKey()
                    _lockError.value = describe(failure)
                }
            )
            CipherInitResult.NoDeviceLockEnrolled ->
                _lockError.value = "Enroll a fingerprint or face (Class 3) in system Settings to create your vault."
            is CipherInitResult.Error -> _lockError.value = cipherInit.message
            else -> _lockError.value = "Unable to create the hardware key"
        }
    }

    fun dismissRecoveryCodeBanner() {
        _justGeneratedRecoveryCode.value = null
        _promptExportAfterRecovery.value = false
    }

    fun showRecoveryEntry(show: Boolean) {
        _lockError.value = null
        _lockGateMode.value = if (show) LockGateMode.RECOVERY else LockGateMode.UNLOCK
    }

    /**
     * The lock gate shows the biometric prompt by itself once per lock (when the app comes back
     * to the front, awake and past the phone's own lock screen). After that, a dismissed prompt
     * stays dismissed until the user taps Unlock, instead of reappearing on every focus change.
     */
    private var autoPromptArmed = true

    /** Re-arms the automatic prompt: called when the app leaves the screen or the screen turns off. */
    fun rearmAutoPrompt() {
        autoPromptArmed = true
    }

    /** Shows the prompt automatically if it hasn't been shown since the last lock. */
    fun autoUnlockIfArmed(activity: FragmentActivity) {
        if (!autoPromptArmed || _isUnlocked.value) return
        autoPromptArmed = false
        beginUnlock(activity)
    }

    fun beginUnlock(activity: FragmentActivity) {
        if (_isDerivingKey.value) return
        _lockError.value = null
        viewModelScope.launch {
            val snap = configStore.snapshot()
            if (snap.isLegacyPassphraseVault) {
                _lockGateMode.value = LockGateMode.LEGACY_UNSUPPORTED
                return@launch
            }
            val iv = snap.wrappedSecretIvB64?.let { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }
            if (iv == null) {
                _lockError.value = "Missing wrapped key IV"
                return@launch
            }
            when (val init = keystoreManager.initDecryptCipher(iv, snap.activeKeyAlias)) {
                is CipherInitResult.Ready -> BiometricAuthHelper.authenticateWithCrypto(
                    activity = activity,
                    title = "Unlock Pulse",
                    subtitle = "Verify to unwrap your vault key",
                    negativeButtonText = "Use Recovery Key",
                    cipher = init.cipher,
                    onSuccess = { authedCipher ->
                        viewModelScope.launch {
                            _isDerivingKey.value = true
                            val res = keySession.unlockWithBiometricCipher(authedCipher)
                            _isDerivingKey.value = false
                            handleUnlockOutcome(res)
                        }
                    },
                    onFailure = { failure ->
                        if (failure is BiometricFailure.UseRecovery) {
                            showRecoveryEntry(true)
                        } else {
                            _lockError.value = describe(failure)
                        }
                    }
                )
                CipherInitResult.KeyInvalidated -> {
                    _keyInvalidated.value = true
                    _lockGateMode.value = LockGateMode.RECOVERY
                    _lockError.value = "Your biometric enrollment changed (a fingerprint or face was added or removed), " +
                        "which invalidated the hardware key. Enter your Recovery Key, or erase the vault and start over."
                }
                CipherInitResult.KeyMissing -> {
                    // The vault settings exist but the Keystore key does not: app data was kept or
                    // restored while the key was deleted (reinstall, data migration, or a failed setup).
                    _keyInvalidated.value = true
                    _lockGateMode.value = LockGateMode.RECOVERY
                    _lockError.value = "This phone no longer has the hardware key for this vault (it can happen after " +
                        "a reinstall or a data restore). Enter your Recovery Key, or erase the vault and start over."
                }
                CipherInitResult.NoDeviceLockEnrolled -> {
                    _keyInvalidated.value = true
                    _lockGateMode.value = LockGateMode.RECOVERY
                    _lockError.value = "No Class 3 biometric is enrolled. Re-enroll, then enter your Recovery Key to re-bind the vault."
                }
                is CipherInitResult.Error -> _lockError.value = init.message
            }
        }
    }

    fun recoverWithCode(activity: FragmentActivity, recoveryCode: String) {
        _lockError.value = null
        if (RecoveryCodeUtil.normalizeCode(recoveryCode).length != RecoveryCodeUtil.CODE_LENGTH) {
            _lockError.value = "A Recovery Key has ${RecoveryCodeUtil.CODE_LENGTH} letters and digits."
            return
        }
        viewModelScope.launch {
            val currentAlias = configStore.snapshot().activeKeyAlias
            val pendingAlias = keystoreManager.standbyAlias(currentAlias)
            when (val encInit = keystoreManager.initEncryptCipher(pendingAlias)) {
                is CipherInitResult.Ready -> BiometricAuthHelper.authenticateWithCrypto(
                    activity = activity,
                    title = "Re-bind hardware key",
                    subtitle = "Verify to protect your recovered vault with your current biometrics",
                    negativeButtonText = "Cancel",
                    cipher = encInit.cipher,
                    onSuccess = { authedCipher ->
                        viewModelScope.launch {
                            _isDerivingKey.value = true
                            val res = keySession.recoverWithCodeAndRewrap(
                                recoveryCodeInput = recoveryCode,
                                newEncryptCipher = authedCipher,
                                newKeyAlias = pendingAlias
                            )
                            _isDerivingKey.value = false
                            if (res is UnlockOutcome.Unlocked) {
                                _keyInvalidated.value = false
                                _promptExportAfterRecovery.value = true
                            } else {
                                keystoreManager.deleteWrapKey(pendingAlias)
                            }
                            handleUnlockOutcome(res)
                        }
                    },
                    onFailure = { failure ->
                        keystoreManager.deleteWrapKey(pendingAlias)
                        _lockError.value = describe(failure)
                    }
                )
                CipherInitResult.NoDeviceLockEnrolled ->
                    _lockError.value = "Enroll a fingerprint or face (Class 3) first. The recovered vault is re-bound to it."
                is CipherInitResult.Error -> _lockError.value = encInit.message
                else -> _lockError.value = "Recovery initialization error"
            }
        }
    }

    /**
     * Irreversible: destroys keys, database and photos. Offered for unsupported legacy vaults and
     * on the recovery screen when the hardware key is gone and the Recovery Key isn't available.
     */
    fun resetVault() {
        viewModelScope.launch {
            lockVaultNow()
            keySession.cryptoShredVault()
            _keyInvalidated.value = false
            _lockError.value = null
            _lockGateMode.value = LockGateMode.UNLOCK
        }
    }

    private fun describe(failure: BiometricFailure): String? = when (failure) {
        BiometricFailure.Cancelled -> null
        BiometricFailure.UseRecovery -> null
        is BiometricFailure.LockedOut ->
            if (failure.permanent) "Biometrics are locked. Unlock your phone with its screen lock to re-enable them, or use your Recovery Key."
            else "Too many attempts. Try again in a moment."
        is BiometricFailure.Error -> failure.message
    }

    private suspend fun handleUnlockOutcome(outcome: UnlockOutcome) {
        when (outcome) {
            is UnlockOutcome.Unlocked -> {
                outcome.rotatedRecoveryCode?.let { _justGeneratedRecoveryCode.value = it }
                _lockGateMode.value = LockGateMode.UNLOCK
                openVaultAfterUnlock()
            }
            UnlockOutcome.KeyInvalidated -> {
                _keyInvalidated.value = true
                _lockGateMode.value = LockGateMode.RECOVERY
                _lockError.value = "Hardware key invalidated after a biometric enrollment change. Enter your Recovery Key."
            }
            is UnlockOutcome.LockedOut ->
                _lockError.value = "Too many incorrect Recovery Keys. Wait ${outcome.remainingSeconds}s before retrying."
            UnlockOutcome.LegacyPassphraseVault -> _lockGateMode.value = LockGateMode.LEGACY_UNSUPPORTED
            is UnlockOutcome.Failed -> _lockError.value = outcome.message
        }
    }

    /**
     * Opens the database and starts the data streams after a successful unlock. A failure here
     * (for example the database refusing to open) locks the vault again and shows the reason,
     * instead of escaping the coroutine and crashing the app. Keys and data are left untouched.
     */
    private suspend fun openVaultAfterUnlock() {
        try {
            onUnlockedInternal()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            lockVaultNow()
            _lockError.value = "Couldn't open the vault (${e.javaClass.simpleName}: ${e.message ?: "no details"}). " +
                "Your data is untouched. Try again, and if it keeps happening, send this message to support."
        }
    }

    private suspend fun onUnlockedInternal() {
        val db = repository.ensureSeeded()
        // Expire a challenge whose last day passed while the app was closed.
        runCatching { repository.activeChallengeForSession() }
        val checkpointRow = db.edgeDao().getCheckpointedActiveSession()
        if (checkpointRow?.checkpointJson != null) {
            _pendingCheckpointedSession.value = runCatching {
                json.decodeFromString<SessionCheckpoint>(checkpointRow.checkpointJson)
            }.getOrNull()
        } else {
            _pendingCheckpointedSession.value = null
        }

        collectionJob?.cancel()
        collectionJob = viewModelScope.launch {
            launch { db.settingsAndRollupDao().observeSettings().collect { if (it != null) _featureSettings.value = it } }
            launch { db.entryDao().observeAllTags().collect { _tags.value = it } }
            launch { db.settingsAndRollupDao().observeDailyRollups().collect { _dailyRollups.value = it } }
            launch { db.settingsAndRollupDao().observeWeeklyRollups().collect { _weeklyRollups.value = it } }
            launch { db.settingsAndRollupDao().observeHistogramBins().collect { _histogramBins.value = it } }
            launch { db.settingsAndRollupDao().observeTechniqueStats().collect { _techniqueStats.value = it } }
            launch { db.edgeDao().observePinnedRoutines().collect { _pinnedRoutines.value = it } }
            launch { db.edgeDao().observeRoutines().collect { _allRoutines.value = it } }
            launch { db.edgeDao().observeCoachModel().collect { _coachModel.value = it } }
            launch { db.edgeDao().observePrograms().collect { _programs.value = it } }
            launch { db.edgeDao().observeAchievements().collect { _achievements.value = it } }
            launch { db.edgeDao().observeCards().collect { _cards.value = it } }
            launch { db.edgeDao().observeActiveChallenge().collect { _activeChallenge.value = it } }
            launch { db.edgeDao().observeQuestsForWeek(SeedData.currentWeekKey()).collect { _quests.value = it } }
            launch { db.edgeDao().observeKegelSessions().collect { _kegels.value = it } }
            launch { db.edgeDao().observeRecentCompletedSessions(RECENT_SESSION_LIMIT).collect { _recentSessions.value = it } }
            launch { db.edgeDao().observeHourOfDayStats().collect { _hourOfDayStats.value = it } }
        }

        _isUnlocked.value = true
        _lockError.value = null

        if (!app.profileWritten) {
            app.profileWritten = true
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { ProfileInstaller.writeProfile(app) }
            }
        }
    }

    fun lockVaultNow() {
        collectionJob?.cancel()
        collectionJob = null
        keySession.lockNow()
        _isUnlocked.value = false
        _tags.value = emptyList()
        _dailyRollups.value = emptyList()
        _weeklyRollups.value = emptyList()
        _histogramBins.value = emptyList()
        _techniqueStats.value = emptyList()
        _pinnedRoutines.value = emptyList()
        _allRoutines.value = emptyList()
        _coachModel.value = null
        _programs.value = emptyList()
        _achievements.value = emptyList()
        _cards.value = emptyList()
        _activeChallenge.value = null
        _quests.value = emptyList()
        _kegels.value = emptyList()
        _recentSessions.value = emptyList()
        _hourOfDayStats.value = emptyList()
        _pendingCheckpointedSession.value = null
        _justGeneratedRecoveryCode.value = null
    }

    fun clearPendingCheckpointBanner() {
        _pendingCheckpointedSession.value = null
    }

    fun updateTheme(preset: ThemePreset, accent: AccentPalette) {
        viewModelScope.launch { configStore.updateTheme(preset, accent) }
    }

    fun updateFeatureSettings(transform: (VaultFeatureSettingsEntity) -> VaultFeatureSettingsEntity) {
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            val updated = transform(_featureSettings.value)
            db.settingsAndRollupDao().upsertSettings(updated)
        }
    }

    fun switchLauncherAlias(alias: LauncherAlias) {
        viewModelScope.launch {
            val pm = app.packageManager
            val pkg = app.packageName
            LauncherAlias.entries.forEach { candidate ->
                val state = if (candidate == alias) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                pm.setComponentEnabledSetting(
                    ComponentName(pkg, "com.example${candidate.componentSuffix}"),
                    state,
                    PackageManager.DONT_KILL_APP
                )
            }
            configStore.updateLauncherAlias(alias)
            _statusMessage.value = "Launcher icon updated to ${alias.displayName}"
        }
    }

    fun exportArchive(uri: Uri, passwordChars: CharArray) {
        viewModelScope.launch {
            _isDerivingKey.value = true
            try {
                val count = archiveService.exportVaultToUri(uri, passwordChars)
                _promptExportAfterRecovery.value = false
                _statusMessage.value = "Exported $count encrypted entries to .pulsevault"
            } catch (e: Exception) {
                _statusMessage.value = "Export failed: ${e.message}"
            } finally {
                _isDerivingKey.value = false
            }
        }
    }

    fun importArchive(uri: Uri, passwordChars: CharArray) {
        viewModelScope.launch {
            _isDerivingKey.value = true
            try {
                val res: ArchiveImportSummary = archiveService.importVaultFromUri(uri, passwordChars)
                _statusMessage.value = "Restored ${res.entriesImported} entries, ${res.photosImported} photos, ${res.sessionsImported} sessions (v${res.sourceSchemaVersion})"
            } catch (e: Exception) {
                _statusMessage.value = "Import failed: ${e.message}"
            } finally {
                _isDerivingKey.value = false
            }
        }
    }

    private val _securityReport = MutableStateFlow<SecurityAuditReport?>(null)
    val securityReport: StateFlow<SecurityAuditReport?> = _securityReport.asStateFlow()

    /**
     * Rebuilds Security Status. Window flags are read here on the main thread; package info,
     * the keystore and the SQLCipher PRAGMA are queried on Dispatchers.IO.
     */
    fun refreshSecurityStatus(activity: FragmentActivity?) {
        val screenshotsAllowed = activity?.window?.attributes?.flags?.let {
            (it and WindowManager.LayoutParams.FLAG_SECURE) == 0
        } ?: true
        val overlayProtection = activity?.window?.decorView?.filterTouchesWhenObscured ?: false
        val snap = configFlow.value
        viewModelScope.launch(Dispatchers.IO) {
            val pm = app.packageManager
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
            }
            val perms = pkgInfo.requestedPermissions?.toList() ?: emptyList()
            val flags = app.applicationInfo.flags
            val ks = keystoreManager.inspectKeyStatus(snap?.activeKeyAlias ?: KeystoreManager.KEY_ALIAS)
            val sqlVer = repository.dbManager.getCipherVersion()
            val onlineAi = runCatching { com.example.security.AiSettingsStore(app, keySession).load().enabled }.getOrDefault(false)
            val checks = SecurityStatus.evaluate(
                SecurityInputs(
                    requestedPermissions = perms,
                    allowBackupDisabled = (flags and ApplicationInfo.FLAG_ALLOW_BACKUP) == 0,
                    debuggable = (flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
                    overlayProtection = overlayProtection,
                    screenshotsAllowed = screenshotsAllowed,
                    keyExists = ks.keyExists,
                    keyHardwareBacked = ks.isHardwareBacked,
                    keyStrongBox = ks.isStrongBoxBacked,
                    strongBiometricEnrolled = ks.authenticatorsAvailable,
                    keyHierarchyVersion = snap?.keyHierarchyVersion ?: 0,
                    hasRecoveryKey = snap?.recoveryWrappedSecretB64 != null,
                    sqlCipherVersion = sqlVer,
                    onlineAiEnabled = onlineAi
                )
            )
            _securityReport.value = SecurityAuditReport(checks, SecurityStatus.overall(checks), sqlVer, perms)
        }
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    private companion object {
        /** Post-session comparison offers up to 5 earlier sessions plus the one just saved. */
        const val RECENT_SESSION_LIMIT = 6
    }
}

private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
