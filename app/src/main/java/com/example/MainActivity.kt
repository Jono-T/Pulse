package com.example

import android.Manifest
import android.app.KeyguardManager
import android.content.pm.PackageManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
import com.example.data.EntryWithDetails
import com.example.data.PulseEntryEntity
import com.example.security.BiometricAuthHelper
import com.example.ui.VaultViewModel
import com.example.ui.components.LocalSuppressNextStopLock
import com.example.ui.composer.EntryComposerDialog
import com.example.ui.edge.ActiveSessionScreen
import com.example.ui.edge.EdgeModeHubScreen
import com.example.ui.edge.EdgeSessionViewModel
import com.example.ui.insights.InsightsScreen
import com.example.ui.insights.SettingsAndSecurityScreen
import com.example.ui.lock.VaultLockGateScreen
import com.example.ui.overview.EntryDetailDialog
import com.example.ui.overview.HistoryScreen
import com.example.ui.overview.OverviewScreen
import com.example.ui.theme.LocalPulseIsDark
import com.example.ui.theme.PulseTheme
import kotlinx.coroutines.launch

private enum class PulseTab(val label: String) {
    OVERVIEW("Overview"),
    HISTORY("History"),
    EDGE("Edge Mode"),
    INSIGHTS("Insights"),
    SETTINGS("Settings")
}

class MainActivity : FragmentActivity() {

    private val vaultVm: VaultViewModel by viewModels()
    private val edgeVm: EdgeSessionViewModel by viewModels()

    private var expectingExternalPickerStop = false
    private var awaitingExternalPickerReturn = false
    private var externalPickerLaunchedAtMonoMs = 0L

    /** True while Pulse is resumed; tracked here because the lifecycle state lags onPause. */
    private var isResumedNow = false

    /**
     * Whether the user can see Pulse right now: resumed, focused, screen on and the phone's
     * own lock screen dismissed. The lock gate only shows the biometric prompt by itself then.
     */
    private val canPromptNow = mutableStateOf(false)

    private fun refreshCanPromptNow() {
        val power = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val keyguard = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        canPromptNow.value = isResumedNow &&
            hasWindowFocus() &&
            (power?.isInteractive ?: true) &&
            !(keyguard?.isKeyguardLocked ?: false)
    }

    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    expectingExternalPickerStop = false
                    awaitingExternalPickerReturn = false
                    canPromptNow.value = false
                    // Withdraw any prompt so it can't sit waiting over the lock screen.
                    BiometricAuthHelper.cancelActive()
                    vaultVm.lockVaultNow()
                    vaultVm.rearmAutoPrompt()
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> refreshCanPromptNow()
            }
        }
    }

    private fun markExternalPickerLaunched() {
        expectingExternalPickerStop = true
        awaitingExternalPickerReturn = false
        externalPickerLaunchedAtMonoMs = SystemClock.elapsedRealtime()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Side-channel hardening WITHOUT screenshot restrictions: no FLAG_SECURE, and Recents
        // thumbnails stay enabled, so screenshots, recordings and app-switcher previews work.
        // Overlays/tapjacking, autofill and accessibility scraping are still blocked.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(true)
        }
        // HIDE_OVERLAY_WINDOWS is a normal (install-time) permission, so it is granted on real
        // devices; the window throws SecurityException if it isn't, so check first rather than
        // crash at launch (as happens under Robolectric, which doesn't grant it by default).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.HIDE_OVERLAY_WINDOWS) == PackageManager.PERMISSION_GRANTED
        ) {
            window.setHideOverlayWindows(true)
        }
        window.decorView.apply {
            filterTouchesWhenObscured = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
            }
        }

        ContextCompat.registerReceiver(
            this,
            screenStateReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        enableEdgeToEdge()

        setContent {
            val config by vaultVm.configFlow.collectAsStateWithLifecycle()
            val isUnlocked by vaultVm.isUnlocked.collectAsStateWithLifecycle()
            val isDerivingKey by vaultVm.isDerivingKey.collectAsStateWithLifecycle()
            val lockError by vaultVm.lockError.collectAsStateWithLifecycle()
            val keyInvalidated by vaultVm.keyInvalidated.collectAsStateWithLifecycle()

            val activeConfig = config
            PulseTheme(
                preset = activeConfig?.themePreset ?: com.example.ui.theme.ThemePreset.SYSTEM_AUTO,
                accent = activeConfig?.accentPalette ?: com.example.ui.theme.AccentPalette.DYNAMIC
            ) {
                // Status and navigation bar icons follow the app's own light/dark choice, which
                // can differ from the system's.
                val appIsDark = LocalPulseIsDark.current
                DisposableEffect(appIsDark) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { appIsDark },
                        navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { appIsDark }
                    )
                    onDispose {}
                }
                if (activeConfig == null) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
                } else if (!isUnlocked) {
                    val lockGateMode by vaultVm.lockGateMode.collectAsStateWithLifecycle()
                    // Re-checked each time the gate is shown (enrollment can change while away).
                    val biometricAvailability = remember(isUnlocked, lockError) { vaultVm.biometricAvailability() }
                    VaultLockGateScreen(
                        config = activeConfig,
                        mode = lockGateMode,
                        biometricAvailability = biometricAvailability,
                        isDerivingKey = isDerivingKey,
                        errorMessage = lockError,
                        keyInvalidated = keyInvalidated,
                        canPromptNow = canPromptNow.value,
                        onSetupVault = { vaultVm.beginInitialSetup(this@MainActivity) },
                        onAutoUnlock = { vaultVm.autoUnlockIfArmed(this@MainActivity) },
                        onUnlockVault = { vaultVm.beginUnlock(this@MainActivity) },
                        onShowRecovery = { vaultVm.showRecoveryEntry(it) },
                        onRecoverVault = { code -> vaultVm.recoverWithCode(this@MainActivity, code) },
                        onResetVault = { vaultVm.resetVault() }
                    )
                } else {
                    CompositionLocalProvider(LocalSuppressNextStopLock provides ::markExternalPickerLaunched) {
                        PulseUnlockedApp(
                            activity = this@MainActivity,
                            vaultVm = vaultVm,
                            edgeVm = edgeVm
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (awaitingExternalPickerReturn &&
            SystemClock.elapsedRealtime() - externalPickerLaunchedAtMonoMs >= 2 * 60_000L
        ) {
            awaitingExternalPickerReturn = false
            vaultVm.lockVaultNow()
        }
    }

    override fun onResume() {
        super.onResume()
        expectingExternalPickerStop = false
        awaitingExternalPickerReturn = false
        isResumedNow = true
        refreshCanPromptNow()
    }

    override fun onPause() {
        isResumedNow = false
        canPromptNow.value = false
        super.onPause()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        refreshCanPromptNow()
    }

    override fun onStop() {
        super.onStop()
        val elapsedSinceLaunch = SystemClock.elapsedRealtime() - externalPickerLaunchedAtMonoMs
        val shouldSuppress = expectingExternalPickerStop && elapsedSinceLaunch < 15_000L
        expectingExternalPickerStop = false
        if (shouldSuppress) {
            awaitingExternalPickerReturn = true
            return
        }
        awaitingExternalPickerReturn = false
        // Immediate unconditional cryptographic lock & memory zeroing on leave
        vaultVm.lockVaultNow()
        vaultVm.rearmAutoPrompt()
    }

    override fun onDestroy() {
        runCatching { unregisterReceiver(screenStateReceiver) }
        super.onDestroy()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val volEnabled = vaultVm.featureSettings.value.enableVolumeButtonInput
        if (edgeVm.handleHardwareKeyDown(keyCode, volEnabled, isRepeat = (event?.repeatCount ?: 0) > 0)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }
}

@Composable
private fun PulseUnlockedApp(
    activity: FragmentActivity,
    vaultVm: VaultViewModel,
    edgeVm: EdgeSessionViewModel
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val config by vaultVm.configFlow.collectAsStateWithLifecycle()
    val settings by vaultVm.featureSettings.collectAsStateWithLifecycle()
    val tags by vaultVm.tags.collectAsStateWithLifecycle()
    val dailyRollups by vaultVm.dailyRollups.collectAsStateWithLifecycle()
    val weeklyRollups by vaultVm.weeklyRollups.collectAsStateWithLifecycle()
    val histogramBins by vaultVm.histogramBins.collectAsStateWithLifecycle()
    val techniqueStats by vaultVm.techniqueStats.collectAsStateWithLifecycle()
    val pinnedRoutines by vaultVm.pinnedRoutines.collectAsStateWithLifecycle()
    val allRoutines by vaultVm.allRoutines.collectAsStateWithLifecycle()
    val coachModel by vaultVm.coachModel.collectAsStateWithLifecycle()
    val programs by vaultVm.programs.collectAsStateWithLifecycle()
    val achievements by vaultVm.achievements.collectAsStateWithLifecycle()
    val cards by vaultVm.cards.collectAsStateWithLifecycle()
    val activeChallenge by vaultVm.activeChallenge.collectAsStateWithLifecycle()
    val quests by vaultVm.quests.collectAsStateWithLifecycle()
    val kegels by vaultVm.kegels.collectAsStateWithLifecycle()
    val recentSessions by vaultVm.recentSessions.collectAsStateWithLifecycle()
    val hourOfDayStats by vaultVm.hourOfDayStats.collectAsStateWithLifecycle()

    val recoveryBanner by vaultVm.justGeneratedRecoveryCode.collectAsStateWithLifecycle()
    val promptExportBanner by vaultVm.promptExportAfterRecovery.collectAsStateWithLifecycle()
    val pendingCheckpoint by vaultVm.pendingCheckpointedSession.collectAsStateWithLifecycle()
    val vaultMsg by vaultVm.statusMessage.collectAsStateWithLifecycle()
    val edgeMsg by edgeVm.edgeActionMessage.collectAsStateWithLifecycle()
    val isBusy by vaultVm.isDerivingKey.collectAsStateWithLifecycle()

    val isSessionOpen by edgeVm.isSessionScreenOpen.collectAsStateWithLifecycle()
    val sessionState by edgeVm.sessionState.collectAsStateWithLifecycle()
    val elapsedSec by edgeVm.visibleElapsedSec.collectAsStateWithLifecycle()
    val phaseRemSec by edgeVm.visiblePhaseRemSec.collectAsStateWithLifecycle()
    val isBlackout by edgeVm.isBlackoutMode.collectAsStateWithLifecycle()
    val isLowLight by edgeVm.isLowLightMode.collectAsStateWithLifecycle()
    val headphonesConnected by edgeVm.cueController.headphonesConnected.collectAsStateWithLifecycle()
    val speakerOverride by edgeVm.speakerOverride.collectAsStateWithLifecycle()
    val audioCuesEnabled by edgeVm.audioCuesEnabled.collectAsStateWithLifecycle()
    val metronomeEnabled by edgeVm.metronomeEnabled.collectAsStateWithLifecycle()
    val hapticsMode by edgeVm.hapticsMode.collectAsStateWithLifecycle()
    val arousalPace by edgeVm.arousalPace.collectAsStateWithLifecycle()
    val edgeRestSec by edgeVm.edgeRestSec.collectAsStateWithLifecycle()
    val orgasmConfig by edgeVm.orgasmConfig.collectAsStateWithLifecycle()
    val linkedAudioPausedForRest by edgeVm.linkedAudioPausedForRest.collectAsStateWithLifecycle()
    val upcomingPhases by edgeVm.upcomingPhases.collectAsStateWithLifecycle()
    val isAudioSyncSession by edgeVm.isAudioSyncSession.collectAsStateWithLifecycle()
    val audioPositionSec by edgeVm.audioPositionSec.collectAsStateWithLifecycle()
    val audioDurationMs by edgeVm.audioDurationMs.collectAsStateWithLifecycle()
    val ambientSound by edgeVm.ambientSound.collectAsStateWithLifecycle()
    val awaitingPostSave by edgeVm.postSessionAwaitingSave.collectAsStateWithLifecycle()
    val replayEvents by edgeVm.replayEvents.collectAsStateWithLifecycle()
    val compareEvents by edgeVm.compareEvents.collectAsStateWithLifecycle()
    val audioSync by edgeVm.audioSync.collectAsStateWithLifecycle()
    val savedAnalyses by edgeVm.savedAnalyses.collectAsStateWithLifecycle()
    val audioSyncTrack by edgeVm.audioSyncTrackName.collectAsStateWithLifecycle()
    val audioSyncNotes by edgeVm.audioSyncNotes.collectAsStateWithLifecycle()

    val searchQuery by vaultVm.searchQuery.collectAsStateWithLifecycle()
    val selectedTag by vaultVm.selectedTagFilter.collectAsStateWithLifecycle()
    val selectedContext by vaultVm.selectedContextFilter.collectAsStateWithLifecycle()
    val pagingItems = vaultVm.pagedHistory.collectAsLazyPagingItems()

    var currentTab by rememberSaveable { mutableStateOf(PulseTab.OVERVIEW) }
    // Tabs visited before the current one, so system Back walks back through them instead of
    // closing the app (closing it also locks the vault, which made Back feel destructive).
    val tabHistory = remember { mutableStateListOf<PulseTab>() }
    fun goToTab(tab: PulseTab) {
        if (tab == currentTab) return
        tabHistory.remove(tab)
        tabHistory.add(currentTab)
        currentTab = tab
    }
    var showComposer by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<EntryWithDetails?>(null) }
    var viewingEntry by remember { mutableStateOf<EntryWithDetails?>(null) }

    LaunchedEffect(settings.isEdgeModeHidden) {
        if (settings.isEdgeModeHidden && currentTab == PulseTab.EDGE) {
            currentTab = PulseTab.OVERVIEW
        }
        if (settings.isEdgeModeHidden) tabHistory.remove(PulseTab.EDGE)
    }

    // Saved pacing is decrypted only while unlocked, and cleared on lock; reload on demand.
    LaunchedEffect(currentTab) {
        if (currentTab == PulseTab.SETTINGS) edgeVm.refreshSavedAnalyses()
    }

    LaunchedEffect(vaultMsg) {
        val m = vaultMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(m)
        vaultVm.clearStatusMessage()
    }
    LaunchedEffect(edgeMsg) {
        val m = edgeMsg ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(m)
        edgeVm.clearMessage()
    }

    if (isSessionOpen && !settings.isEdgeModeHidden) {
        ActiveSessionScreen(
            state = sessionState,
            elapsedSec = elapsedSec,
            phaseRemSec = phaseRemSec,
            isBlackout = isBlackout,
            isLowLight = isLowLight,
            headphonesConnected = headphonesConnected,
            speakerOverride = speakerOverride,
            audioCuesEnabled = audioCuesEnabled,
            ambientSound = ambientSound,
            awaitingPostSave = awaitingPostSave,
            completedSessions = recentSessions,
            replayEvents = replayEvents,
            compareEvents = compareEvents,
            onTapEdge = { edgeVm.onEdgeTap() },
            onTapCloseCall = { edgeVm.onCloseCallTap() },
            onPause = { edgeVm.onPauseTap() },
            onResume = { edgeVm.onResumeTap() },
            onArousalChange = { edgeVm.onArousalSliderChange(it) },
            onLostControl = { edgeVm.onLostControlTap() },
            onOrgasm = { edgeVm.onOrgasmTap() },
            onStop = { edgeVm.onStopSessionTap() },
            onDismissBreakNudge = { edgeVm.onDismissBreakNudge() },
            onToggleBlackout = { edgeVm.toggleBlackoutMode() },
            onToggleLowLight = { edgeVm.toggleLowLightMode() },
            onSetAmbient = { edgeVm.setAmbientSound(it) },
            onToggleAudioCues = { edgeVm.setAudioCuesEnabled(it) },
            onToggleSpeakerOverride = { edgeVm.setSpeakerOverride(it) },
            onSaveCompleted = { f, d, t, n -> edgeVm.saveCompletedSession(f, d, t, n) },
            onDiscardCompleted = { edgeVm.discardCompletedSession() },
            onSelectCompareSession = { edgeVm.loadCompareEvents(it) },
            onCloseFinished = { edgeVm.closeSessionScreen() },
            audioTrackName = audioSyncTrack,
            audioNotes = audioSyncNotes,
            metronomeEnabled = metronomeEnabled,
            hapticsMode = hapticsMode,
            isAudioSyncSession = isAudioSyncSession,
            edgeRestSec = edgeRestSec,
            onToggleMetronome = edgeVm::setMetronomeEnabled,
            onEndEdgeRest = edgeVm::endEdgeRestNow,
            audioPositionSec = audioPositionSec,
            audioDurationMs = audioDurationMs,
            onSeekAudio = edgeVm::seekAudio,
            onSkipAudio = edgeVm::skipAudio,
            onSetEdgeRest = edgeVm::setEdgeRest,
            onSetHapticsMode = edgeVm::setHapticsMode,
            arousalPace = arousalPace,
            onSetArousalPace = edgeVm::setArousalPace,
            linkedAudioPausedForRest = linkedAudioPausedForRest,
            onSkipToRelease = edgeVm::skipToRelease,
            onNudgeTempo = edgeVm::nudgeTempoScale,
            upcomingPhases = upcomingPhases
        )
        return
    }

    // Back: previous tab first, then Overview, and only then the default (leave the app).
    BackHandler(enabled = currentTab != PulseTab.OVERVIEW || tabHistory.isNotEmpty()) {
        currentTab = tabHistory.removeLastOrNull() ?: PulseTab.OVERVIEW
        if (currentTab == PulseTab.OVERVIEW) tabHistory.clear()
    }

    val visibleTabs = remember(settings.isEdgeModeHidden) {
        if (settings.isEdgeModeHidden) {
            listOf(PulseTab.OVERVIEW, PulseTab.HISTORY, PulseTab.INSIGHTS, PulseTab.SETTINGS)
        } else {
            PulseTab.entries
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            floatingActionButton = {
                if (currentTab == PulseTab.OVERVIEW || currentTab == PulseTab.HISTORY) {
                    ExtendedFloatingActionButton(
                        onClick = {
                            editingEntry = null
                            showComposer = true
                        },
                        icon = { Icon(Icons.Default.Add, contentDescription = null) },
                        text = { Text(stringResource(R.string.log_entry_cta)) },
                        modifier = Modifier.testTag("fab_new_entry")
                    )
                }
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        visibleTabs.forEach { tab ->
                            NavigationBarItem(
                                selected = currentTab == tab,
                                onClick = { goToTab(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail {
                        visibleTabs.forEach { tab ->
                            NavigationRailItem(
                                selected = currentTab == tab,
                                onClick = { goToTab(tab) },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    when (currentTab) {
                        PulseTab.OVERVIEW -> OverviewScreen(
                            dailyRollups = dailyRollups,
                            pinnedRoutines = pinnedRoutines,
                            activeChallenge = activeChallenge,
                            quests = quests,
                            settings = settings,
                            recoveryCodeBanner = recoveryBanner,
                            promptExportBanner = promptExportBanner,
                            pendingCheckpoint = pendingCheckpoint,
                            onDismissRecoveryBanner = { vaultVm.dismissRecoveryCodeBanner() },
                            onGoToExport = { goToTab(PulseTab.SETTINGS) },
                            onResumeCheckpoint = { cp ->
                                vaultVm.clearPendingCheckpointBanner()
                                edgeVm.resumeCheckpointedSession(cp, settings)
                            },
                            onDiscardCheckpoint = {
                                pendingCheckpoint?.let { cp ->
                                    vaultVm.clearPendingCheckpointBanner()
                                    edgeVm.endInterruptedSession(cp)
                                }
                            },
                            onStartPinnedRoutine = { r -> edgeVm.startRoutineSession(r, cards, -1, false, false, settings) },
                            onOpenComposer = {
                                editingEntry = null
                                showComposer = true
                            },
                            onLockNow = { vaultVm.lockVaultNow() }
                        )
                        PulseTab.HISTORY -> HistoryScreen(
                            pagingItems = pagingItems,
                            tags = tags,
                            searchQuery = searchQuery,
                            selectedTagId = selectedTag,
                            selectedContext = selectedContext,
                            isEdgeModeHidden = settings.isEdgeModeHidden,
                            photoVault = vaultVm.photoVault,
                            onSearchChange = { vaultVm.searchQuery.value = it },
                            onTagSelect = { vaultVm.selectedTagFilter.value = it },
                            onContextSelect = { vaultVm.selectedContextFilter.value = it },
                            onOpenEntryDetail = { id ->
                                scope.launch {
                                    viewingEntry = vaultVm.repository.ensureSeeded().entryDao().getEntryDetailsOnce(id)
                                }
                            }
                        )
                        PulseTab.EDGE -> EdgeModeHubScreen(
                            coachModel = coachModel,
                            cards = cards,
                            programs = programs,
                            achievements = achievements,
                            routines = allRoutines,
                            activeChallenge = activeChallenge,
                            kegels = kegels,
                            settings = settings,
                            onStartFree = { odds, hidden -> edgeVm.startFreeSession(odds, hidden, settings) },
                            onStartGuided = { preset, tempo, rounds, odds, hidden, proto, progId ->
                                edgeVm.startGuidedOrProtocol(preset, tempo, rounds, odds, hidden, proto, progId, settings)
                            },
                            onStartDeck = { odds, hidden -> edgeVm.startDeckSession(cards, odds, hidden, settings) },
                            onStartOrgasm = { pace, edges -> edgeVm.startOrgasmSession(pace, edges, settings) },
                            orgasmConfig = orgasmConfig,
                            onUpdateOrgasmConfig = edgeVm::updateOrgasmConfig,
                            onStartOrgasmWithConfig = { cfg -> edgeVm.startOrgasmSession(cfg, settings) },
                            onStartRoutine = { r, odds, hidden, partner ->
                                edgeVm.startRoutineSession(r, cards, odds, hidden, partner, settings)
                            },
                            onToggleCard = { edgeVm.toggleCardEnabled(it) },
                            onCreateCard = { t, d -> edgeVm.saveCustomCard(t, d) },
                            onResetPrograms = { edgeVm.resetPrograms() },
                            onSaveRoutine = { n, d, b -> edgeVm.saveRoutineTemplate(n, d, b) },
                            onTogglePinRoutine = { edgeVm.toggleRoutinePinned(it, allRoutines) },
                            onDeleteRoutine = { edgeVm.deleteRoutine(it) },
                            onExportRoutine = { uri, r, pw -> edgeVm.exportRoutine(uri, r, pw) },
                            onImportRoutine = { uri, pw -> edgeVm.importRoutine(uri, pw) },
                            onCompleteKegel = { name, dur, reps -> edgeVm.logKegelRoutine(name, dur, reps) },
                            onStartChallenge = { t, d, days, sess, odds, pin -> edgeVm.startChallenge(t, d, days, sess, odds, pin) },
                            onEndChallengeWithPin = { ch, pin, cb -> edgeVm.endChallengeEarly(ch, pin, cb) },
                            audioSync = audioSync,
                            onPickAudio = { uri, name -> edgeVm.analyzeAudioTrack(uri, name) },
                            onClearAudio = { edgeVm.clearAudioTrack() },
                            onStartAudioSync = { odds, hidden -> edgeVm.startAudioSyncSession(odds, hidden, settings) },
                            onRedoAudio = { edgeVm.redoAudioAnalysis() },
                            onImportAnalysis = { file, track, name -> edgeVm.importAnalysis(file, track, name) },
                            onImportPacingText = { text, track, name -> edgeVm.importPacingText(text, track, name) },
                            pacingEditor = remember(edgeVm) {
                                com.example.ui.edge.PacingEditorHooks(
                                    onSave = edgeVm::saveEditedPacing,
                                    onPreviewAt = edgeVm::previewTrackAt,
                                    onPausePreview = edgeVm::pauseTrackPreview,
                                    previewPosition = edgeVm::trackPreviewPosition,
                                    onPreviewPace = edgeVm::setPreviewPaceHaptics,
                                    onStopPreviewPace = edgeVm::stopPreviewPaceHaptics
                                )
                            },
                            onExportAnalysis = { edgeVm.exportAnalysis(it) }
                        )
                        PulseTab.INSIGHTS -> InsightsScreen(
                            dailyRollups = dailyRollups,
                            weeklyRollups = weeklyRollups,
                            histogramBins = histogramBins,
                            techniqueStats = techniqueStats,
                            coachModel = coachModel,
                            programs = programs,
                            hourOfDayStats = hourOfDayStats,
                            isEdgeModeHidden = settings.isEdgeModeHidden
                        )
                        PulseTab.SETTINGS -> {
                            val snap = config ?: return@Box
                            LaunchedEffect(settings, snap) { vaultVm.refreshSecurityStatus(activity) }
                            val audit by vaultVm.securityReport.collectAsStateWithLifecycle()
                            SettingsAndSecurityScreen(
                                config = snap,
                                featureSettings = settings,
                                activeChallenge = activeChallenge,
                                auditReport = audit,
                                isBusy = isBusy,
                                onUpdateTheme = { p, a -> vaultVm.updateTheme(p, a) },
                                onSwitchAlias = { vaultVm.switchLauncherAlias(it) },
                                onUpdateFeatureSettings = { vaultVm.updateFeatureSettings(it) },
                                onEndChallengeEscapeHatch = { edgeVm.forceEndChallengeFromSettings(it) },
                                onExportArchive = { uri, pw -> vaultVm.exportArchive(uri, pw.toCharArray()) },
                                onImportArchive = { uri, pw -> vaultVm.importArchive(uri, pw.toCharArray()) },
                                onLockNow = { vaultVm.lockVaultNow() },
                                savedAnalyses = savedAnalyses,
                                onDeleteSavedAnalysis = { edgeVm.deleteSavedAnalysis(it) },
                                onClearSavedAnalyses = { edgeVm.clearSavedAnalyses() },
                                onExportSavedAnalysis = { id, uri -> edgeVm.exportSavedAnalysis(id, uri) }
                            )
                        }
                    }
                }
            }
        }
    }

    if (showComposer) {
        EntryComposerDialog(
            initialDetails = editingEntry,
            allTags = tags,
            photoVault = vaultVm.photoVault,
            onCreateCustomTag = { name -> vaultVm.repository.createCustomTag(name) },
            onSave = { entry, tagIds, newPhotos, removedPhotos ->
                showComposer = false
                editingEntry = null
                scope.launch {
                    vaultVm.repository.saveEntryWithTagsAndPhotos(entry, tagIds, newPhotos, removedPhotos)
                }
            },
            onDismiss = {
                showComposer = false
                editingEntry = null
            },
            loadLastEntry = { vaultVm.repository.getLatestManualEntry() }
        )
    }

    val currentViewing = viewingEntry
    if (currentViewing != null) {
        EntryDetailDialog(
            details = currentViewing,
            photoVault = vaultVm.photoVault,
            onEdit = {
                viewingEntry = null
                editingEntry = currentViewing
                showComposer = true
            },
            onDelete = {
                viewingEntry = null
                scope.launch {
                    vaultVm.repository.deleteEntryAndCryptoShredPhotos(currentViewing.entry.id)
                }
            },
            onDismiss = { viewingEntry = null }
        )
    }
}

@Composable
private fun TabIcon(tab: PulseTab) {
    val icon = when (tab) {
        PulseTab.OVERVIEW -> Icons.Default.Home
        PulseTab.HISTORY -> Icons.Default.DateRange
        PulseTab.EDGE -> Icons.Default.PlayArrow
        PulseTab.INSIGHTS -> Icons.Default.Star
        PulseTab.SETTINGS -> Icons.Default.Settings
    }
    Icon(icon, contentDescription = tab.label)
}
