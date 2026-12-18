package com.example.security

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.ui.theme.AccentPalette
import com.example.ui.theme.ThemePreset
import com.example.engine.ArousalTempoResponse
import com.example.ui.edge.SessionDisplayPrefs
import com.example.ui.edge.SessionVisualSize
import com.example.ui.edge.SessionVisualStyle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.vaultDataStore by preferencesDataStore(name = "pulse_vault_cfg")

enum class LauncherAlias(val componentSuffix: String, val displayName: String) {
    PULSE(".AliasPulse", "Pulse"),
    LEDGER(".AliasLedger", "Ledger"),
    NOTES(".AliasNotes", "Notes")
}

data class VaultConfigSnapshot(
    val isInitialized: Boolean,
    val keyHierarchyVersion: Int,
    val wrappedSecretB64: String?,
    val wrappedSecretIvB64: String?,
    val recoveryWrappedSecretB64: String?,
    val recoverySaltB64: String?,
    val installSaltB64: String?,
    /** Recovery Key attempt counter / backoff (biometric attempts are rate-limited by the OS). */
    val failedAttempts: Int,
    val lockoutUntilEpochMillis: Long,
    /** True for vaults created with the removed Strict Mode / passphrase-only fallback. */
    val isLegacyPassphraseVault: Boolean,
    val activeKeyAlias: String,
    val themePreset: ThemePreset,
    val accentPalette: AccentPalette,
    val activeAlias: LauncherAlias
)

/**
 * Stores strictly non-revealing key material, lockout state and visual preferences.
 * Never stores entry counts, activity timestamps, tags, Edge Mode usage, or any unlock KDF
 * parameters (there is no unlock passphrase).
 */
class VaultConfigStore(private val context: Context) {

    private object Keys {
        val INITIALIZED = booleanPreferencesKey("v_init")
        val HIERARCHY_VERSION = intPreferencesKey("v_kh_ver")
        val WRAPPED_SECRET = stringPreferencesKey("v_ws")
        val WRAPPED_IV = stringPreferencesKey("v_wiv")
        val RECOVERY_WRAPPED = stringPreferencesKey("v_rws")
        val RECOVERY_SALT = stringPreferencesKey("v_rsalt")
        val INSTALL_SALT = stringPreferencesKey("v_isalt")
        val FAILED_ATTEMPTS = intPreferencesKey("v_fail")
        val LOCKOUT_UNTIL = longPreferencesKey("v_lock_until")
        val ACTIVE_KEY_ALIAS = stringPreferencesKey("v_key_alias")
        val THEME_PRESET = stringPreferencesKey("ui_theme")
        val ACCENT_PALETTE = stringPreferencesKey("ui_accent")
        val ACTIVE_ALIAS = stringPreferencesKey("ui_alias")
        val SESSION_VISUAL = stringPreferencesKey("ui_sess_visual")
        val SESSION_SIZE = stringPreferencesKey("ui_sess_size")
        val SESSION_AROUSAL_COLORS = booleanPreferencesKey("ui_sess_colors")
        val SESSION_AROUSAL_TEMPO = stringPreferencesKey("ui_sess_tempo")
        val SESSION_ZONE_HAPTICS = booleanPreferencesKey("ui_sess_zone_haptics")
        val SESSION_ZONE_PROMPTS = booleanPreferencesKey("ui_sess_zone_prompts")
        val SESSION_SPARKLINE = booleanPreferencesKey("ui_sess_sparkline")
        val SESSION_COMPACT = booleanPreferencesKey("ui_sess_compact")

        // Written only by pre-v2 builds; read for detection and removed on reset.
        val LEGACY_STRICT_MODE = booleanPreferencesKey("v_strict")
        val LEGACY_PASSPHRASE_ONLY = booleanPreferencesKey("v_pass_only")
        val LEGACY_KEYS = listOf(
            LEGACY_STRICT_MODE, LEGACY_PASSPHRASE_ONLY,
            stringPreferencesKey("v_ssalt"), stringPreferencesKey("v_sver"),
            intPreferencesKey("v_sm"), intPreferencesKey("v_st"), intPreferencesKey("v_sp"),
            intPreferencesKey("v_wipe_n")
        )
    }

    val configFlow: Flow<VaultConfigSnapshot> = context.vaultDataStore.data.map { prefs ->
        VaultConfigSnapshot(
            isInitialized = prefs[Keys.INITIALIZED] ?: false,
            keyHierarchyVersion = prefs[Keys.HIERARCHY_VERSION] ?: 1,
            wrappedSecretB64 = prefs[Keys.WRAPPED_SECRET],
            wrappedSecretIvB64 = prefs[Keys.WRAPPED_IV],
            recoveryWrappedSecretB64 = prefs[Keys.RECOVERY_WRAPPED],
            recoverySaltB64 = prefs[Keys.RECOVERY_SALT],
            installSaltB64 = prefs[Keys.INSTALL_SALT],
            failedAttempts = prefs[Keys.FAILED_ATTEMPTS] ?: 0,
            lockoutUntilEpochMillis = prefs[Keys.LOCKOUT_UNTIL] ?: 0L,
            isLegacyPassphraseVault = (prefs[Keys.LEGACY_STRICT_MODE] ?: false) ||
                (prefs[Keys.LEGACY_PASSPHRASE_ONLY] ?: false),
            activeKeyAlias = prefs[Keys.ACTIVE_KEY_ALIAS] ?: KeystoreManager.KEY_ALIAS,
            themePreset = prefs[Keys.THEME_PRESET]?.let { runCatching { ThemePreset.valueOf(it) }.getOrNull() }
                ?: ThemePreset.OBSIDIAN_VAULT,
            accentPalette = prefs[Keys.ACCENT_PALETTE]?.let { runCatching { AccentPalette.valueOf(it) }.getOrNull() }
                ?: AccentPalette.SURGICAL_TEAL,
            activeAlias = prefs[Keys.ACTIVE_ALIAS]?.let { runCatching { LauncherAlias.valueOf(it) }.getOrNull() }
                ?: LauncherAlias.PULSE
        )
    }

    suspend fun snapshot(): VaultConfigSnapshot = configFlow.first()

    /** Separate from [configFlow] so a display tweak doesn't look like a vault config change. */
    val sessionDisplayFlow: Flow<SessionDisplayPrefs> = context.vaultDataStore.data.map { p ->
        val d = SessionDisplayPrefs()
        SessionDisplayPrefs(
            visualStyle = p[Keys.SESSION_VISUAL]?.let { runCatching { SessionVisualStyle.valueOf(it) }.getOrNull() } ?: d.visualStyle,
            visualSize = p[Keys.SESSION_SIZE]?.let { runCatching { SessionVisualSize.valueOf(it) }.getOrNull() } ?: d.visualSize,
            arousalColors = p[Keys.SESSION_AROUSAL_COLORS] ?: d.arousalColors,
            arousalTempo = p[Keys.SESSION_AROUSAL_TEMPO]?.let { runCatching { ArousalTempoResponse.valueOf(it) }.getOrNull() } ?: d.arousalTempo,
            zoneHaptics = p[Keys.SESSION_ZONE_HAPTICS] ?: d.zoneHaptics,
            zonePrompts = p[Keys.SESSION_ZONE_PROMPTS] ?: d.zonePrompts,
            showSparkline = p[Keys.SESSION_SPARKLINE] ?: d.showSparkline,
            compactControls = p[Keys.SESSION_COMPACT] ?: d.compactControls
        )
    }.distinctUntilChanged()

    suspend fun updateSessionDisplay(prefs: SessionDisplayPrefs) {
        context.vaultDataStore.edit { p ->
            p[Keys.SESSION_VISUAL] = prefs.visualStyle.name
            p[Keys.SESSION_SIZE] = prefs.visualSize.name
            p[Keys.SESSION_AROUSAL_COLORS] = prefs.arousalColors
            p[Keys.SESSION_AROUSAL_TEMPO] = prefs.arousalTempo.name
            p[Keys.SESSION_ZONE_HAPTICS] = prefs.zoneHaptics
            p[Keys.SESSION_ZONE_PROMPTS] = prefs.zonePrompts
            p[Keys.SESSION_SPARKLINE] = prefs.showSparkline
            p[Keys.SESSION_COMPACT] = prefs.compactControls
        }
    }

    suspend fun saveInitialVault(
        wrappedSecret: ByteArray,
        wrappedIv: ByteArray,
        recoveryWrappedBlob: ByteArray,
        recoverySalt: ByteArray,
        installSalt: ByteArray,
        activeKeyAlias: String = KeystoreManager.KEY_ALIAS
    ) {
        context.vaultDataStore.edit { p ->
            Keys.LEGACY_KEYS.forEach { p.remove(it) }
            p[Keys.INITIALIZED] = true
            p[Keys.HIERARCHY_VERSION] = KeyHierarchy.VERSION
            p[Keys.WRAPPED_SECRET] = wrappedSecret.b64()
            p[Keys.WRAPPED_IV] = wrappedIv.b64()
            p[Keys.RECOVERY_WRAPPED] = recoveryWrappedBlob.b64()
            p[Keys.RECOVERY_SALT] = recoverySalt.b64()
            p[Keys.INSTALL_SALT] = installSalt.b64()
            p[Keys.FAILED_ATTEMPTS] = 0
            p[Keys.LOCKOUT_UNTIL] = 0L
            p[Keys.ACTIVE_KEY_ALIAS] = activeKeyAlias
        }
    }

    suspend fun updateWrappedSecret(
        wrappedSecret: ByteArray,
        wrappedIv: ByteArray,
        activeKeyAlias: String? = null
    ) {
        context.vaultDataStore.edit { p ->
            p[Keys.WRAPPED_SECRET] = wrappedSecret.b64()
            p[Keys.WRAPPED_IV] = wrappedIv.b64()
            if (activeKeyAlias != null) {
                p[Keys.ACTIVE_KEY_ALIAS] = activeKeyAlias
            }
        }
    }

    suspend fun updateRecoveryBlob(blob: ByteArray, salt: ByteArray, hierarchyVersion: Int) {
        context.vaultDataStore.edit { p ->
            p[Keys.RECOVERY_WRAPPED] = blob.b64()
            p[Keys.RECOVERY_SALT] = salt.b64()
            p[Keys.HIERARCHY_VERSION] = hierarchyVersion
        }
    }

    suspend fun recordFailedAttempt(newCount: Int, lockoutUntilMillis: Long) {
        context.vaultDataStore.edit { p ->
            p[Keys.FAILED_ATTEMPTS] = newCount
            p[Keys.LOCKOUT_UNTIL] = lockoutUntilMillis
        }
    }

    suspend fun clearFailedAttempts() {
        context.vaultDataStore.edit { p ->
            p[Keys.FAILED_ATTEMPTS] = 0
            p[Keys.LOCKOUT_UNTIL] = 0L
        }
    }

    suspend fun updateTheme(preset: ThemePreset, accent: AccentPalette) {
        context.vaultDataStore.edit { p ->
            p[Keys.THEME_PRESET] = preset.name
            p[Keys.ACCENT_PALETTE] = accent.name
        }
    }

    suspend fun updateLauncherAlias(alias: LauncherAlias) {
        context.vaultDataStore.edit { it[Keys.ACTIVE_ALIAS] = alias.name }
    }

    suspend fun cryptoShredAllSecrets() {
        context.vaultDataStore.edit { p ->
            listOf(
                Keys.INITIALIZED, Keys.HIERARCHY_VERSION, Keys.WRAPPED_SECRET, Keys.WRAPPED_IV,
                Keys.RECOVERY_WRAPPED, Keys.RECOVERY_SALT, Keys.INSTALL_SALT,
                Keys.FAILED_ATTEMPTS, Keys.LOCKOUT_UNTIL, Keys.ACTIVE_KEY_ALIAS
            ).forEach { p.remove(it) }
            Keys.LEGACY_KEYS.forEach { p.remove(it) }
        }
    }

    private fun ByteArray.b64(): String = Base64.encodeToString(this, Base64.NO_WRAP)
}
