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
import javax.crypto.Cipher

data class SecurityAuditReport(
    val hasNoInternetPermission: Boolean,
    val allowBackupDisabled: Boolean,
    val flagSecureActive: Boolean,
    val sqlCipherVersion: String,
    val keystoreHardwareBacked: Boolean,
    val keystoreStrongBoxBacked: Boolean,
    val strictModeEnabled: Boolean,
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

    private val _completedSessions = MutableStateFlow<List<EdgeSessionEntity>>(emptyList())
    val completedSessions: StateFlow<List<EdgeSessionEntity>> = _completedSessions.asStateFlow()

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

    fun beginInitialSetup(
        activity: FragmentActivity,
        strictMode: Boolean,
        passphraseChars: CharArray?
    ) {
        _lockError.value = null
        val cipherInit = keystoreManager.initEncryptCipher()
        when (cipherInit) {
            is CipherInitResult.Ready -> {
                BiometricAuthHelper.authenticateWithCrypto(
                    activity = activity,
                    title = "Create Pulse Hardware Vault",
                    subtitle = "Bind encryption key to your biometric / device credential",
                    cipher = cipherInit.cipher,
                    onSuccess = { authedCipher ->
                        completeInitialSetup(authedCipher, strictMode, passphraseChars, fallbackOnly = false)
                    },
                    onError = { err, _ ->
                        CryptoPrimitives.zeroize(passphraseChars)
                        _lockError.value = err
                    }
                )
            }
            CipherInitResult.NoDeviceLockEnrolled -> {
                if (passphraseChars == null || passphraseChars.isEmpty()) {
                    _lockError.value = "No device lock screen detected. Enter a Vault Passphrase to protect your vault."
                    return
                }
                completeInitialSetup(null, strictMode = true, passphraseChars = passphraseChars, fallbackOnly = true)
            }
            is CipherInitResult.Error -> {
                CryptoPrimitives.zeroize(passphraseChars)
                _lockError.value = cipherInit.message
            }
            else -> {
                CryptoPrimitives.zeroize(passphraseChars)
                _lockError.value = "Unable to initialize Keystore key"
            }
        }
    }

    private fun completeInitialSetup(
        cipher: Cipher?,
        strictMode: Boolean,
        passphraseChars: CharArray?,
        fallbackOnly: Boolean
    ) {
        viewModelScope.launch {
            _isDerivingKey.value = true
            try {
                val recCode = keySession.initializeVault(cipher, passphraseChars, strictMode, fallbackOnly)
                _justGeneratedRecoveryCode.value = recCode
                onUnlockedInternal()
            } catch (e: Exception) {
                _lockError.value = e.message ?: "Setup failed"
            } finally {
                _isDerivingKey.value = false
            }
        }
    }

    fun dismissRecoveryCodeBanner() {
        _justGeneratedRecoveryCode.value = null
        _promptExportAfterRecovery.value = false
    }

    fun beginUnlock(activity: FragmentActivity, passphraseChars: CharArray?) {
        _lockError.value = null
        viewModelScope.launch {
            val snap = configStore.snapshot()
            if (snap.isDeviceCredentialOnlyFallback) {
                _isDerivingKey.value = true
                val res = keySession.unlockWithCrypto(null, passphraseChars)
                _isDerivingKey.value = false
                handleUnlockOutcome(res)
                return@launch
            }

            val ivB64 = snap.wrappedSecretIvB64
            if (ivB64 == null) {
                CryptoPrimitives.zeroize(passphraseChars)
                _lockError.value = "Missing wrapped key IV"
                return@launch
            }
            val iv = android.util.Base64.decode(ivB64, android.util.Base64.NO_WRAP)
            when (val init = keystoreManager.initDecryptCipher(iv, snap.activeKeyAlias)) {
                is CipherInitResult.Ready -> {
                    BiometricAuthHelper.authenticateWithCrypto(
                        activity = activity,
                        title = "Unlock Pulse",
                        subtitle = if (snap.isStrictModeEnabled) "Step 1: Biometric verification" else "Verify to unwrap vault key",
                        cipher = init.cipher,
                        onSuccess = { authedCipher ->
                            viewModelScope.launch {
                                _isDerivingKey.value = true
                                val res = keySession.unlockWithCrypto(authedCipher, passphraseChars)
                                _isDerivingKey.value = false
                                handleUnlockOutcome(res)
                            }
                        },
                        onError = { err, _ ->
                            CryptoPrimitives.zeroize(passphraseChars)
                            _lockError.value = err
                        }
                    )
                }
                CipherInitResult.KeyInvalidated, CipherInitResult.KeyMissing -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _keyInvalidated.value = true
                    _lockError.value = "Biometric enrollment changed and invalidated the hardware key. Recover using your Recovery Code."
                }
                CipherInitResult.NoDeviceLockEnrolled -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _keyInvalidated.value = true
                    _lockError.value = "Device lock removed. Use your Recovery Code to unlock and re-secure."
                }
                is CipherInitResult.Error -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _lockError.value = init.message
                }
            }
        }
    }

    fun recoverWithCode(
        activity: FragmentActivity,
        recoveryCode: String,
        passphraseChars: CharArray?
    ) {
        _lockError.value = null
        viewModelScope.launch {
            val currentAlias = configStore.snapshot().activeKeyAlias
            val pendingAlias = keystoreManager.standbyAlias(currentAlias)
            val encInit = keystoreManager.initEncryptCipher(pendingAlias)
            when (encInit) {
                is CipherInitResult.Ready -> {
                    BiometricAuthHelper.authenticateWithCrypto(
                        activity = activity,
                        title = "Re-bind Hardware Key",
                        subtitle = "Authenticate to re-wrap your recovered vault key",
                        cipher = encInit.cipher,
                        onSuccess = { authedCipher ->
                            viewModelScope.launch {
                                _isDerivingKey.value = true
                                val res = keySession.recoverWithCodeAndRewrap(
                                    recoveryCodeInput = recoveryCode,
                                    newEncryptCipher = authedCipher,
                                    passphraseChars = passphraseChars,
                                    passphraseOnlyFallback = false,
                                    newKeyAlias = pendingAlias
                                )
                                _isDerivingKey.value = false
                                if (res is UnlockOutcome.Unlocked) {
                                    _keyInvalidated.value = false
                                    _promptExportAfterRecovery.value = true
                                }
                                handleUnlockOutcome(res)
                            }
                        },
                        onError = { err, _ ->
                            keystoreManager.deleteWrapKey(pendingAlias)
                            CryptoPrimitives.zeroize(passphraseChars)
                            _lockError.value = err
                        }
                    )
                }
                CipherInitResult.NoDeviceLockEnrolled -> {
                    _isDerivingKey.value = true
                    val res = keySession.recoverWithCodeAndRewrap(
                        recoveryCodeInput = recoveryCode,
                        newEncryptCipher = null,
                        passphraseChars = passphraseChars,
                        passphraseOnlyFallback = true,
                        newKeyAlias = currentAlias
                    )
                    _isDerivingKey.value = false
                    if (res is UnlockOutcome.Unlocked) {
                        _keyInvalidated.value = false
                        _promptExportAfterRecovery.value = true
                    }
                    handleUnlockOutcome(res)
                }
                is CipherInitResult.Error -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _lockError.value = encInit.message
                }
                else -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _lockError.value = "Recovery initialization error"
                }
            }
        }
    }

    private suspend fun handleUnlockOutcome(outcome: UnlockOutcome) {
        when (outcome) {
            UnlockOutcome.Unlocked -> onUnlockedInternal()
            UnlockOutcome.KeyInvalidated -> {
                _keyInvalidated.value = true
                _lockError.value = "Hardware key invalidated after biometric enrollment change. Enter Recovery Code."
            }
            is UnlockOutcome.LockedOut -> {
                _lockError.value = "Too many failed attempts. Wait ${outcome.remainingSeconds}s before retrying."
            }
            UnlockOutcome.WipedAfterMaxAttempts -> {
                _lockError.value = "Maximum failed attempts reached. Vault keys and encrypted data have been crypto-shredded."
            }
            is UnlockOutcome.Failed -> {
                val extra = outcome.attemptsRemaining?.let { " ($it attempts remaining before wipe)" } ?: ""
                _lockError.value = "${outcome.message}$extra"
            }
        }
    }

    private suspend fun onUnlockedInternal() {
        val db = repository.ensureSeeded()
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
            launch { db.edgeDao().observeCompletedSessions().collect { _completedSessions.value = it } }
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
        _completedSessions.value = emptyList()
        _pendingCheckpointedSession.value = null
        _justGeneratedRecoveryCode.value = null
    }

    fun dismissCheckpointedSessionAsEnded() {
        val cp = _pendingCheckpointedSession.value ?: return
        _pendingCheckpointedSession.value = null
        viewModelScope.launch {
            val db = repository.ensureSeeded()
            val row = db.edgeDao().getSessionById(cp.sessionId)
            if (row != null) {
                db.edgeDao().upsertSession(row.copy(isCheckpointedActive = false, checkpointJson = null))
            }
        }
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

    fun configureStrictMode(
        activity: FragmentActivity,
        enable: Boolean,
        passphraseChars: CharArray?,
        wipeAfter: Int
    ) {
        viewModelScope.launch {
            val currentAlias = configStore.snapshot().activeKeyAlias
            val pendingAlias = keystoreManager.standbyAlias(currentAlias)
            when (val encInit = keystoreManager.initEncryptCipher(pendingAlias)) {
                is CipherInitResult.Ready -> {
                    BiometricAuthHelper.authenticateWithCrypto(
                        activity = activity,
                        title = if (enable) "Enable Strict Mode" else "Update Vault Security",
                        subtitle = "Re-wrap hardware key for updated mode",
                        cipher = encInit.cipher,
                        onSuccess = { cipher ->
                            runStrictModeRotation(enable, passphraseChars, wipeAfter, cipher, pendingAlias)
                        },
                        onError = { err, _ ->
                            keystoreManager.deleteWrapKey(pendingAlias)
                            CryptoPrimitives.zeroize(passphraseChars)
                            _statusMessage.value = err
                        }
                    )
                }
                CipherInitResult.NoDeviceLockEnrolled -> {
                    if (!enable || passphraseChars == null || passphraseChars.isEmpty()) {
                        CryptoPrimitives.zeroize(passphraseChars)
                        _statusMessage.value = "Enable a device lock screen / biometric before switching to Standard Mode."
                        return@launch
                    }
                    runStrictModeRotation(enable, passphraseChars, wipeAfter, null, currentAlias)
                }
                is CipherInitResult.Error -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _statusMessage.value = encInit.message
                }
                CipherInitResult.KeyInvalidated, CipherInitResult.KeyMissing -> {
                    CryptoPrimitives.zeroize(passphraseChars)
                    _statusMessage.value = "Hardware key unavailable or invalidated. Re-authenticate or recover with Recovery Code."
                }
            }
        }
    }

    private fun runStrictModeRotation(
        enable: Boolean,
        passphraseChars: CharArray?,
        wipeAfter: Int,
        cipher: Cipher?,
        targetKeyAlias: String
    ) {
        viewModelScope.launch {
            _isDerivingKey.value = true
            try {
                val newRec = keySession.configureStrictModeWhileUnlocked(
                    enable = enable,
                    newPassphraseChars = passphraseChars,
                    wipeAfterFailures = wipeAfter,
                    encryptCipherForRewrap = cipher,
                    newKeyAlias = targetKeyAlias,
                    onMasterKeyRotated = { oldM, newM ->
                        repository.rotateMasterKeyData(oldM, newM)
                    }
                )
                _justGeneratedRecoveryCode.value = newRec
                _statusMessage.value = if (enable) "Strict Mode enabled. Save your new Recovery Code." else "Strict Mode updated."
            } catch (e: Exception) {
                val currentAlias = runCatching { configStore.snapshot().activeKeyAlias }.getOrNull()
                if (cipher != null && targetKeyAlias != currentAlias) {
                    keystoreManager.deleteWrapKey(targetKeyAlias)
                }
                _statusMessage.value = e.message ?: "Failed to update Strict Mode"
            } finally {
                _isDerivingKey.value = false
            }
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

    fun runLiveSecurityAudit(activity: FragmentActivity?): SecurityAuditReport {
        val pm = app.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
        }
        val perms = pkgInfo.requestedPermissions?.toList() ?: emptyList()
        val noInternet = perms.none { it.contains("INTERNET") || it.contains("NETWORK_STATE") }
        val allowBackupOff = (app.applicationInfo.flags and ApplicationInfo.FLAG_ALLOW_BACKUP) == 0
        val flagSecure = activity?.window?.attributes?.flags?.let {
            (it and WindowManager.LayoutParams.FLAG_SECURE) != 0
        } ?: true
        val activeAlias = configFlow.value?.activeKeyAlias ?: KeystoreManager.KEY_ALIAS
        val ks = keystoreManager.inspectKeyStatus(activeAlias)
        val sqlVer = repository.dbManager.getCipherVersion()
        val strict = configFlow.value?.isStrictModeEnabled ?: false
        return SecurityAuditReport(
            hasNoInternetPermission = noInternet,
            allowBackupDisabled = allowBackupOff,
            flagSecureActive = flagSecure,
            sqlCipherVersion = sqlVer,
            keystoreHardwareBacked = ks.isHardwareBacked,
            keystoreStrongBoxBacked = ks.isStrongBoxBacked,
            strictModeEnabled = strict,
            requestedPermissions = perms
        )
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }
}

private data class Tuple5<A, B, C, D, E>(val a: A, val b: B, val c: C, val d: D, val e: E)
