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
    val wrappedSecretB64: String?,
    val wrappedSecretIvB64: String?,
    val recoveryWrappedSecretB64: String?,
    val recoverySaltB64: String?,
    val installSaltB64: String?,
    val isStrictModeEnabled: Boolean,
    val strictSaltB64: String?,
    val strictVerifierB64: String?,
    val strictArgonM: Int,
    val strictArgonT: Int,
    val strictArgonP: Int,
    val failedAttempts: Int,
    val lockoutUntilEpochMillis: Long,
    val wipeAfterFailures: Int, // 0 = disabled
    val isDeviceCredentialOnlyFallback: Boolean,
    val activeKeyAlias: String,
    val themePreset: ThemePreset,
    val accentPalette: AccentPalette,
    val activeAlias: LauncherAlias
)

/**
 * Stores strictly non-revealing key material and visual customization preferences.
 * Never stores entry counts, timestamps of activity, tags, or Edge Mode usage state.
 */
class VaultConfigStore(private val context: Context) {

    private object Keys {
        val INITIALIZED = booleanPreferencesKey("v_init")
        val WRAPPED_SECRET = stringPreferencesKey("v_ws")
        val WRAPPED_IV = stringPreferencesKey("v_wiv")
        val RECOVERY_WRAPPED = stringPreferencesKey("v_rws")
        val RECOVERY_SALT = stringPreferencesKey("v_rsalt")
        val INSTALL_SALT = stringPreferencesKey("v_isalt")
        val STRICT_MODE = booleanPreferencesKey("v_strict")
        val STRICT_SALT = stringPreferencesKey("v_ssalt")
        val STRICT_VERIFIER = stringPreferencesKey("v_sver")
        val STRICT_M = intPreferencesKey("v_sm")
        val STRICT_T = intPreferencesKey("v_st")
        val STRICT_P = intPreferencesKey("v_sp")
        val FAILED_ATTEMPTS = intPreferencesKey("v_fail")
        val LOCKOUT_UNTIL = longPreferencesKey("v_lock_until")
        val WIPE_THRESHOLD = intPreferencesKey("v_wipe_n")
        val PASSPHRASE_ONLY_MODE = booleanPreferencesKey("v_pass_only")
        val ACTIVE_KEY_ALIAS = stringPreferencesKey("v_key_alias")
        val THEME_PRESET = stringPreferencesKey("ui_theme")
        val ACCENT_PALETTE = stringPreferencesKey("ui_accent")
        val ACTIVE_ALIAS = stringPreferencesKey("ui_alias")
    }

    val configFlow: Flow<VaultConfigSnapshot> = context.vaultDataStore.data.map { prefs ->
        VaultConfigSnapshot(
            isInitialized = prefs[Keys.INITIALIZED] ?: false,
            wrappedSecretB64 = prefs[Keys.WRAPPED_SECRET],
            wrappedSecretIvB64 = prefs[Keys.WRAPPED_IV],
            recoveryWrappedSecretB64 = prefs[Keys.RECOVERY_WRAPPED],
            recoverySaltB64 = prefs[Keys.RECOVERY_SALT],
            installSaltB64 = prefs[Keys.INSTALL_SALT],
            isStrictModeEnabled = prefs[Keys.STRICT_MODE] ?: false,
            strictSaltB64 = prefs[Keys.STRICT_SALT],
            strictVerifierB64 = prefs[Keys.STRICT_VERIFIER],
            strictArgonM = prefs[Keys.STRICT_M] ?: 65536,
            strictArgonT = prefs[Keys.STRICT_T] ?: 3,
            strictArgonP = prefs[Keys.STRICT_P] ?: CryptoPrimitives.recommendedArgonParallelism(),
            failedAttempts = prefs[Keys.FAILED_ATTEMPTS] ?: 0,
            lockoutUntilEpochMillis = prefs[Keys.LOCKOUT_UNTIL] ?: 0L,
            wipeAfterFailures = prefs[Keys.WIPE_THRESHOLD] ?: 0,
            isDeviceCredentialOnlyFallback = prefs[Keys.PASSPHRASE_ONLY_MODE] ?: false,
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

    suspend fun saveInitialVault(
        wrappedSecret: ByteArray,
        wrappedIv: ByteArray,
        recoveryWrappedBlob: ByteArray,
        recoverySalt: ByteArray,
        installSalt: ByteArray,
        strictMode: Boolean,
        strictSalt: ByteArray?,
        strictVerifier: ByteArray?,
        strictM: Int,
        strictT: Int,
        strictP: Int,
        passphraseOnlyFallback: Boolean,
        activeKeyAlias: String = KeystoreManager.KEY_ALIAS
    ) {
        context.vaultDataStore.edit { p ->
            p[Keys.INITIALIZED] = true
            p[Keys.WRAPPED_SECRET] = Base64.encodeToString(wrappedSecret, Base64.NO_WRAP)
            p[Keys.WRAPPED_IV] = Base64.encodeToString(wrappedIv, Base64.NO_WRAP)
            p[Keys.RECOVERY_WRAPPED] = Base64.encodeToString(recoveryWrappedBlob, Base64.NO_WRAP)
            p[Keys.RECOVERY_SALT] = Base64.encodeToString(recoverySalt, Base64.NO_WRAP)
            p[Keys.INSTALL_SALT] = Base64.encodeToString(installSalt, Base64.NO_WRAP)
            p[Keys.STRICT_MODE] = strictMode
            if (strictSalt != null && strictVerifier != null) {
                p[Keys.STRICT_SALT] = Base64.encodeToString(strictSalt, Base64.NO_WRAP)
                p[Keys.STRICT_VERIFIER] = Base64.encodeToString(strictVerifier, Base64.NO_WRAP)
            } else {
                p.remove(Keys.STRICT_SALT)
                p.remove(Keys.STRICT_VERIFIER)
            }
            p[Keys.STRICT_M] = strictM
            p[Keys.STRICT_T] = strictT
            p[Keys.STRICT_P] = strictP
            p[Keys.FAILED_ATTEMPTS] = 0
            p[Keys.LOCKOUT_UNTIL] = 0L
            p[Keys.PASSPHRASE_ONLY_MODE] = passphraseOnlyFallback
            p[Keys.ACTIVE_KEY_ALIAS] = activeKeyAlias
        }
    }

    suspend fun updateWrappedSecret(
        wrappedSecret: ByteArray,
        wrappedIv: ByteArray,
        passphraseOnlyFallback: Boolean = false,
        activeKeyAlias: String? = null
    ) {
        context.vaultDataStore.edit { p ->
            p[Keys.WRAPPED_SECRET] = Base64.encodeToString(wrappedSecret, Base64.NO_WRAP)
            p[Keys.WRAPPED_IV] = Base64.encodeToString(wrappedIv, Base64.NO_WRAP)
            p[Keys.PASSPHRASE_ONLY_MODE] = passphraseOnlyFallback
            if (activeKeyAlias != null) {
                p[Keys.ACTIVE_KEY_ALIAS] = activeKeyAlias
            }
        }
    }

    suspend fun updateStrictMode(
        enabled: Boolean,
        strictSalt: ByteArray?,
        strictVerifier: ByteArray?,
        mCost: Int,
        tCost: Int,
        parallelism: Int,
        wipeAfterFailures: Int
    ) {
        context.vaultDataStore.edit { p ->
            p[Keys.STRICT_MODE] = enabled
            if (enabled && strictSalt != null && strictVerifier != null) {
                p[Keys.STRICT_SALT] = Base64.encodeToString(strictSalt, Base64.NO_WRAP)
                p[Keys.STRICT_VERIFIER] = Base64.encodeToString(strictVerifier, Base64.NO_WRAP)
                p[Keys.STRICT_M] = mCost
                p[Keys.STRICT_T] = tCost
                p[Keys.STRICT_P] = parallelism
            } else {
                p.remove(Keys.STRICT_SALT)
                p.remove(Keys.STRICT_VERIFIER)
            }
            p[Keys.WIPE_THRESHOLD] = wipeAfterFailures
        }
    }

    suspend fun updateWipeThreshold(wipeAfterFailures: Int) {
        context.vaultDataStore.edit { it[Keys.WIPE_THRESHOLD] = wipeAfterFailures }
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
            p.remove(Keys.INITIALIZED)
            p.remove(Keys.WRAPPED_SECRET)
            p.remove(Keys.WRAPPED_IV)
            p.remove(Keys.RECOVERY_WRAPPED)
            p.remove(Keys.RECOVERY_SALT)
            p.remove(Keys.INSTALL_SALT)
            p.remove(Keys.STRICT_MODE)
            p.remove(Keys.STRICT_SALT)
            p.remove(Keys.STRICT_VERIFIER)
            p.remove(Keys.FAILED_ATTEMPTS)
            p.remove(Keys.LOCKOUT_UNTIL)
            p.remove(Keys.PASSPHRASE_ONLY_MODE)
            p.remove(Keys.ACTIVE_KEY_ALIAS)
        }
    }
}
