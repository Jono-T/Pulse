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
            themePreset = ThemePreset.fromStored(prefs[Keys.THEME_PRESET]) ?: ThemePreset.SYSTEM_AUTO,
            // A theme saved before the Material You restyle moves to wallpaper colours; any choice
            // made since is kept as is.
            accentPalette = if (ThemePreset.isLegacyName(prefs[Keys.THEME_PRESET])) {
                AccentPalette.DYNAMIC
            } else {
                prefs[Keys.ACCENT_PALETTE]?.let { runCatching { AccentPalette.valueOf(it) }.getOrNull() }
                    ?: AccentPalette.DYNAMIC
            },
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
