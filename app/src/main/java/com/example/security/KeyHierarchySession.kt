package com.example.security

import android.content.Context
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.crypto.Cipher

sealed interface UnlockOutcome {
    /** [rotatedRecoveryCode] is non-null when a legacy vault was migrated and a new code must be shown. */
    data class Unlocked(val rotatedRecoveryCode: String? = null) : UnlockOutcome
    data object KeyInvalidated : UnlockOutcome
    data class LockedOut(val remainingSeconds: Long) : UnlockOutcome
    data object LegacyPassphraseVault : UnlockOutcome
    data class Failed(val message: String) : UnlockOutcome
}

/**
 * Holds the in-memory master key between a successful biometric unlock and the next lock.
 * All derivation lives in [KeyHierarchy]; this class only orchestrates Keystore ciphers,
 * DataStore blobs, and zeroization.
 */
class KeyHierarchySession(
    private val context: Context,
    val configStore: VaultConfigStore,
    val keystoreManager: KeystoreManager
) {
    private val mutex = Mutex()

    @Volatile
    private var masterKey: ByteArray? = null
    private val preLockCallbacks = mutableListOf<() -> Unit>()
    private val onLockCallbacks = mutableListOf<() -> Unit>()

    val isUnlocked: Boolean
        get() = masterKey != null

    /** Runs before database close and master key zeroing (e.g., checkpoint flush & audio stop). */
    fun registerPreLockCallback(callback: () -> Unit) {
        preLockCallbacks.add(callback)
    }

    /** Runs to close databases and evict decrypted caches before master key zeroing. */
    fun registerLockCallback(callback: () -> Unit) {
        onLockCallbacks.add(callback)
    }

    fun requireMasterKeyCopy(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        return mk.copyOf()
    }

    /** SQLCipher raw key bytes (`x'…'`). Caller must zero after handing to SQLCipher. */
    fun deriveDbRawHexKeyBytes(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        return KeyHierarchy.deriveDbRawHexKey(mk)
    }

    fun deriveAppSecretsKeyCopy(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        return KeyHierarchy.deriveAppSecretsKey(mk)
    }

    fun derivePhotoWrapKeyCopy(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        return KeyHierarchy.derivePhotoWrapKey(mk)
    }

    /**
     * First-run setup. [encryptCipher] must be a `pulse_wrap` ENCRYPT cipher that has just been
     * authenticated by BiometricPrompt. Returns the one-time Recovery Key to show the user.
     */
    suspend fun initializeVault(
        encryptCipher: Cipher,
        keyAlias: String = KeystoreManager.KEY_ALIAS
    ): String = mutex.withLock {
        val keystoreSecret = KeyHierarchy.newKeystoreSecret()
        val installSalt = KeyHierarchy.newInstallSalt()
        val recoverySalt = KeyHierarchy.newRecoverySalt()
        val recoveryCode = RecoveryCodeUtil.generateRecoveryCode()
        try {
            val wrappedSecret = encryptCipher.doFinal(keystoreSecret)
            val recoveryBlob = KeyHierarchy.wrapWithRecoveryCode(keystoreSecret, recoveryCode, recoverySalt)
            configStore.saveInitialVault(
                wrappedSecret = wrappedSecret,
                wrappedIv = encryptCipher.iv,
                recoveryWrappedBlob = recoveryBlob,
                recoverySalt = recoverySalt,
                installSalt = installSalt,
                activeKeyAlias = keyAlias
            )
            setMasterKey(keystoreSecret, installSalt)
            recoveryCode
        } finally {
            keystoreSecret.fill(0)
        }
    }

    /** Unwraps `keystoreSecret` with a BiometricPrompt-authenticated DECRYPT cipher. */
    suspend fun unlockWithBiometricCipher(decryptCipher: Cipher): UnlockOutcome = mutex.withLock {
        val snap = configStore.snapshot()
        if (!snap.isInitialized) return@withLock UnlockOutcome.Failed("Vault not initialized")
        if (snap.isLegacyPassphraseVault) return@withLock UnlockOutcome.LegacyPassphraseVault

        val wrappedSecret = snap.wrappedSecretB64?.b64() ?: return@withLock UnlockOutcome.Failed("Missing key blob")
        val installSalt = snap.installSaltB64?.b64() ?: return@withLock UnlockOutcome.Failed("Missing install salt")

        var keystoreSecret: ByteArray? = null
        try {
            keystoreSecret = decryptCipher.doFinal(wrappedSecret)
            val rotated = if (snap.keyHierarchyVersion < KeyHierarchy.VERSION) {
                migrateRecoveryToCurrent(keystoreSecret)
            } else {
                null
            }
            configStore.clearFailedAttempts()
            setMasterKey(keystoreSecret, installSalt)
            UnlockOutcome.Unlocked(rotated)
        } catch (e: KeyPermanentlyInvalidatedException) {
            UnlockOutcome.KeyInvalidated
        } catch (e: Exception) {
            if (e.message?.contains("invalidated", ignoreCase = true) == true) {
                UnlockOutcome.KeyInvalidated
            } else if (e is android.security.keystore.UserNotAuthenticatedException ||
                e.cause is android.security.keystore.UserNotAuthenticatedException
            ) {
                UnlockOutcome.Failed(KeystoreManager.DEVICE_LOCKED_MESSAGE)
            } else {
                UnlockOutcome.Failed("${e.message ?: "Unlock failed"} (${e.javaClass.simpleName})")
            }
        } finally {
            keystoreSecret?.fill(0)
        }
    }

    /**
     * Recovery Key path, used when biometric enrollment changed and the Keystore key was
     * invalidated. [newEncryptCipher] wraps the recovered secret under a fresh key on [newKeyAlias];
     * the old alias is deleted only after the new blob is committed.
     */
    suspend fun recoverWithCodeAndRewrap(
        recoveryCodeInput: String,
        newEncryptCipher: Cipher,
        newKeyAlias: String
    ): UnlockOutcome = mutex.withLock {
        val snap = configStore.snapshot()
        if (snap.isLegacyPassphraseVault) return@withLock UnlockOutcome.LegacyPassphraseVault

        val now = System.currentTimeMillis()
        if (snap.lockoutUntilEpochMillis > now) {
            return@withLock UnlockOutcome.LockedOut(((snap.lockoutUntilEpochMillis - now) / 1000L).coerceAtLeast(1L))
        }

        val recBlob = snap.recoveryWrappedSecretB64?.b64() ?: return@withLock UnlockOutcome.Failed("No recovery blob")
        val recSalt = snap.recoverySaltB64?.b64() ?: return@withLock UnlockOutcome.Failed("No recovery salt")
        val installSalt = snap.installSaltB64?.b64() ?: return@withLock UnlockOutcome.Failed("No install salt")

        val keystoreSecret = if (snap.keyHierarchyVersion >= KeyHierarchy.VERSION) {
            KeyHierarchy.unwrapWithRecoveryCode(recBlob, recoveryCodeInput, recSalt)
        } else {
            LegacyRecovery.unwrapV1(recBlob, recoveryCodeInput, recSalt)
        }
        if (keystoreSecret == null) {
            val next = snap.failedAttempts + 1
            val delay = KeyHierarchy.recoveryBackoffSeconds(next)
            configStore.recordFailedAttempt(next, if (delay > 0) now + delay * 1000L else 0L)
            return@withLock if (delay > 0) UnlockOutcome.LockedOut(delay)
            else UnlockOutcome.Failed("Recovery Key did not match")
        }

        try {
            // Wrap under the new hardware key first so a cipher failure leaves the vault untouched.
            val newWrapped = newEncryptCipher.doFinal(keystoreSecret)
            configStore.updateWrappedSecret(
                wrappedSecret = newWrapped,
                wrappedIv = newEncryptCipher.iv,
                activeKeyAlias = newKeyAlias
            )
            val rotated = if (snap.keyHierarchyVersion < KeyHierarchy.VERSION) {
                migrateRecoveryToCurrent(keystoreSecret)
            } else {
                null
            }
            if (snap.activeKeyAlias != newKeyAlias) {
                keystoreManager.deleteWrapKey(snap.activeKeyAlias)
            }
            configStore.clearFailedAttempts()
            setMasterKey(keystoreSecret, installSalt)
            UnlockOutcome.Unlocked(rotated)
        } catch (e: Exception) {
            UnlockOutcome.Failed(e.message ?: "Could not re-bind hardware key")
        } finally {
            keystoreSecret.fill(0)
        }
    }

    /** Re-wraps the recovery blob in the v2 (HKDF) format under a fresh Recovery Key. */
    private suspend fun migrateRecoveryToCurrent(keystoreSecret: ByteArray): String {
        val code = RecoveryCodeUtil.generateRecoveryCode()
        val salt = KeyHierarchy.newRecoverySalt()
        val blob = KeyHierarchy.wrapWithRecoveryCode(keystoreSecret, code, salt)
        configStore.updateRecoveryBlob(blob, salt, KeyHierarchy.VERSION)
        return code
    }

    private fun setMasterKey(keystoreSecret: ByteArray, installSalt: ByteArray) {
        val derived = KeyHierarchy.deriveMasterKey(keystoreSecret, installSalt)
        masterKey?.fill(0)
        masterKey = derived
    }

    /** Irreversibly destroys every key and encrypted file (used by "Reset vault"). */
    suspend fun cryptoShredVault() {
        lockNow()
        keystoreManager.deleteAllWrapKeys()
        configStore.cryptoShredAllSecrets()
        runCatching { context.deleteDatabase("pulse_vault.db") }
        runCatching { File(context.filesDir, "vault_photos").deleteRecursively() }
        // Left by earlier builds that had online AI (encrypted API keys); removed on reset too.
        runCatching { File(context.noBackupFilesDir, LEGACY_AI_SETTINGS_FILE).delete() }
        runCatching { File(context.noBackupFilesDir, AudioAnalysisCache.DIR_NAME).deleteRecursively() }
    }

    fun lockNow() {
        preLockCallbacks.toList().forEach { runCatching { it() } }
        onLockCallbacks.toList().forEach { runCatching { it() } }
        masterKey?.fill(0)
        masterKey = null
    }

    private fun String.b64(): ByteArray = Base64.decode(this, Base64.NO_WRAP)
}

/**
 * One-time migration for vaults created before key hierarchy v2, whose Recovery Key blob was
 * wrapped with Argon2id. Only reachable when such a vault's biometric key was invalidated before
 * its first v2 unlock; the blob is immediately rewritten in the v2 format afterwards.
 */
private object LegacyRecovery {
    private val AAD = "pulse-recovery-v1".toByteArray(Charsets.US_ASCII)

    suspend fun unwrapV1(blob: ByteArray, code: String, salt: ByteArray): ByteArray? {
        if (blob.size < 13) return null
        val codeBytes = RecoveryCodeUtil.normalizeCode(code).toByteArray(Charsets.UTF_8)
        val key = try {
            Argon2Kdf.deriveArgon2id(codeBytes, salt, 2, 32768, Argon2Kdf.recommendedParallelism())
        } finally {
            codeBytes.fill(0)
        }
        return try {
            CryptoPrimitives.aesGcmDecrypt(key, blob.copyOfRange(0, 12), blob.copyOfRange(12, blob.size), AAD)
        } catch (_: Exception) {
            null
        } finally {
            key.fill(0)
        }
    }
}

/** Encrypted API-key settings file written by builds that had online AI; deleted wherever found. */
const val LEGACY_AI_SETTINGS_FILE = "ai_settings.enc"
