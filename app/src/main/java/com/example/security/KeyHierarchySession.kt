package com.example.security

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import javax.crypto.Cipher

sealed interface UnlockOutcome {
    data object Unlocked : UnlockOutcome
    data object KeyInvalidated : UnlockOutcome
    data class LockedOut(val remainingSeconds: Long) : UnlockOutcome
    data object WipedAfterMaxAttempts : UnlockOutcome
    data class Failed(val message: String, val attemptsRemaining: Int?) : UnlockOutcome
}

class KeyHierarchySession(
    private val context: Context,
    val configStore: VaultConfigStore,
    val keystoreManager: KeystoreManager
) {
    private val mutex = Mutex()
    private var masterKey: ByteArray? = null
    private var preLockCallbacks = mutableListOf<() -> Unit>()
    private var onLockCallbacks = mutableListOf<() -> Unit>()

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

    fun deriveDbRawHexKeyBytes(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        val derived = CryptoPrimitives.hkdfSha256(
            ikm = mk,
            salt = "pulse-db-salt".toByteArray(),
            info = "pulse-sqlcipher-db-v1".toByteArray(),
            length = 32
        )
        return try {
            CryptoPrimitives.toRawSqlCipherKeyBytes(derived)
        } finally {
            derived.fill(0)
        }
    }

    fun derivePhotoWrapKeyCopy(): ByteArray {
        val mk = masterKey ?: throw IllegalStateException("Vault is locked")
        return CryptoPrimitives.hkdfSha256(
            ikm = mk,
            salt = "pulse-photo-wrap-salt".toByteArray(),
            info = "pulse-photo-wrap-v1".toByteArray(),
            length = 32
        )
    }

    suspend fun initializeVault(
        encryptCipher: Cipher?,
        passphraseChars: CharArray?,
        strictMode: Boolean,
        passphraseOnlyFallback: Boolean,
        keyAlias: String = KeystoreManager.KEY_ALIAS
    ): String {
        val keystoreSecret = CryptoPrimitives.randomBytes(32)
        val installSalt = CryptoPrimitives.randomBytes(16)
        val recoveryCode = RecoveryCodeUtil.generateRecoveryCode()
        val recoverySalt = CryptoPrimitives.randomBytes(16)

        val recoveryBytes = RecoveryCodeUtil.normalizeCode(recoveryCode).toByteArray(Charsets.UTF_8)
        val recoveryKdfKey = CryptoPrimitives.deriveArgon2id(
            passwordBytes = recoveryBytes,
            salt = recoverySalt,
            tCostIterations = 2,
            mCostInKibibytes = 32768,
            parallelism = CryptoPrimitives.recommendedArgonParallelism()
        )
        val (recIv, recCt) = CryptoPrimitives.aesGcmEncrypt(
            key = recoveryKdfKey,
            plaintext = keystoreSecret,
            aad = "pulse-recovery-v1".toByteArray()
        )
        val recoveryBlob = recIv + recCt
        recoveryBytes.fill(0)
        recoveryKdfKey.fill(0)

        var strictSalt: ByteArray? = null
        var strictVerifier: ByteArray? = null
        var argonHash: ByteArray? = null
        val mCost = 65536
        val tCost = 3
        val pCost = CryptoPrimitives.recommendedArgonParallelism()

        try {
            if (strictMode || passphraseOnlyFallback) {
                val chars = passphraseChars ?: throw IllegalArgumentException("Passphrase required")
                val pwBytes = CryptoPrimitives.charsToUtf8Bytes(chars)
                strictSalt = CryptoPrimitives.randomBytes(16)
                try {
                    argonHash = CryptoPrimitives.deriveArgon2id(
                        passwordBytes = pwBytes,
                        salt = strictSalt,
                        tCostIterations = tCost,
                        mCostInKibibytes = mCost,
                        parallelism = pCost
                    )
                    strictVerifier = CryptoPrimitives.hkdfSha256(
                        ikm = argonHash,
                        salt = strictSalt,
                        info = "pulse-strict-verifier-v1".toByteArray(),
                        length = 32
                    )
                } finally {
                    pwBytes.fill(0)
                }
            }

            val wrappedSecret: ByteArray
            val wrappedIv: ByteArray
            if (!passphraseOnlyFallback && encryptCipher != null) {
                wrappedSecret = encryptCipher.doFinal(keystoreSecret)
                wrappedIv = encryptCipher.iv
            } else {
                // Device has no lock screen or biometric: wrap keystoreSecret directly with Argon2id output
                val ah = argonHash ?: throw IllegalStateException("Argon2 key missing")
                val wrapKey = CryptoPrimitives.hkdfSha256(
                    ikm = ah,
                    salt = installSalt,
                    info = "pulse-fallback-wrap-v1".toByteArray(),
                    length = 32
                )
                try {
                    val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(wrapKey, keystoreSecret)
                    wrappedIv = iv
                    wrappedSecret = ct
                } finally {
                    wrapKey.fill(0)
                }
            }

            configStore.saveInitialVault(
                wrappedSecret = wrappedSecret,
                wrappedIv = wrappedIv,
                recoveryWrappedBlob = recoveryBlob,
                recoverySalt = recoverySalt,
                installSalt = installSalt,
                strictMode = strictMode,
                strictSalt = strictSalt,
                strictVerifier = strictVerifier,
                strictM = mCost,
                strictT = tCost,
                strictP = pCost,
                passphraseOnlyFallback = passphraseOnlyFallback,
                activeKeyAlias = keyAlias
            )

            setMasterKeyFromParts(keystoreSecret, argonHash, installSalt, strictMode || passphraseOnlyFallback)
            return recoveryCode
        } finally {
            keystoreSecret.fill(0)
            argonHash?.fill(0)
            CryptoPrimitives.zeroize(passphraseChars)
        }
    }

    suspend fun unlockWithCrypto(
        decryptCipher: Cipher?,
        passphraseChars: CharArray?
    ): UnlockOutcome = mutex.withLock {
        val snap = configStore.snapshot()
        if (!snap.isInitialized) return@withLock UnlockOutcome.Failed("Vault not initialized", null)

        val now = System.currentTimeMillis()
        if (snap.lockoutUntilEpochMillis > now) {
            val rem = ((snap.lockoutUntilEpochMillis - now) / 1000L).coerceAtLeast(1L)
            return@withLock UnlockOutcome.LockedOut(rem)
        }

        val wrappedSecret = Base64.decode(snap.wrappedSecretB64 ?: return@withLock UnlockOutcome.Failed("Missing key blob", null), Base64.NO_WRAP)
        val wrappedIv = Base64.decode(snap.wrappedSecretIvB64 ?: return@withLock UnlockOutcome.Failed("Missing key IV", null), Base64.NO_WRAP)
        val installSalt = Base64.decode(snap.installSaltB64 ?: return@withLock UnlockOutcome.Failed("Missing salt", null), Base64.NO_WRAP)

        var argonHash: ByteArray? = null
        var keystoreSecret: ByteArray? = null

        try {
            if (snap.isStrictModeEnabled || snap.isDeviceCredentialOnlyFallback) {
                val chars = passphraseChars
                    ?: return@withLock UnlockOutcome.Failed("Enter your Vault Passphrase", remainingAttempts(snap))
                val strictSalt = Base64.decode(snap.strictSaltB64!!, Base64.NO_WRAP)
                val expectedVerifier = Base64.decode(snap.strictVerifierB64!!, Base64.NO_WRAP)
                val pwBytes = CryptoPrimitives.charsToUtf8Bytes(chars)
                try {
                    argonHash = CryptoPrimitives.deriveArgon2id(
                        passwordBytes = pwBytes,
                        salt = strictSalt,
                        tCostIterations = snap.strictArgonT,
                        mCostInKibibytes = snap.strictArgonM,
                        parallelism = snap.strictArgonP
                    )
                } finally {
                    pwBytes.fill(0)
                }
                val computedVerifier = CryptoPrimitives.hkdfSha256(
                    ikm = argonHash,
                    salt = strictSalt,
                    info = "pulse-strict-verifier-v1".toByteArray(),
                    length = 32
                )
                val match = CryptoPrimitives.constantTimeEquals(computedVerifier, expectedVerifier)
                computedVerifier.fill(0)
                if (!match) {
                    return@withLock handleFailedAttempt(snap)
                }
            }

            if (snap.isDeviceCredentialOnlyFallback) {
                val wrapKey = CryptoPrimitives.hkdfSha256(
                    ikm = argonHash!!,
                    salt = installSalt,
                    info = "pulse-fallback-wrap-v1".toByteArray(),
                    length = 32
                )
                try {
                    keystoreSecret = CryptoPrimitives.aesGcmDecrypt(wrapKey, wrappedIv, wrappedSecret)
                } finally {
                    wrapKey.fill(0)
                }
            } else {
                val cipher = decryptCipher ?: return@withLock UnlockOutcome.Failed("Biometric cipher unavailable", null)
                keystoreSecret = cipher.doFinal(wrappedSecret)
            }

            configStore.clearFailedAttempts()
            setMasterKeyFromParts(
                keystoreSecret = keystoreSecret!!,
                argonHash = argonHash,
                installSalt = installSalt,
                includeArgonInMaster = snap.isStrictModeEnabled || snap.isDeviceCredentialOnlyFallback
            )
            return@withLock UnlockOutcome.Unlocked
        } catch (e: Exception) {
            val msg = e.message ?: "Unlock failed"
            if (msg.contains("invalidated", ignoreCase = true)) {
                return@withLock UnlockOutcome.KeyInvalidated
            }
            return@withLock UnlockOutcome.Failed(msg, remainingAttempts(snap))
        } finally {
            keystoreSecret?.fill(0)
            argonHash?.fill(0)
            CryptoPrimitives.zeroize(passphraseChars)
        }
    }

    suspend fun recoverWithCodeAndRewrap(
        recoveryCodeInput: String,
        newEncryptCipher: Cipher?,
        passphraseChars: CharArray?,
        passphraseOnlyFallback: Boolean,
        newKeyAlias: String = KeystoreManager.KEY_ALIAS
    ): UnlockOutcome = mutex.withLock {
        val snap = configStore.snapshot()
        val recBlob = Base64.decode(snap.recoveryWrappedSecretB64 ?: return@withLock UnlockOutcome.Failed("No recovery blob", null), Base64.NO_WRAP)
        val recSalt = Base64.decode(snap.recoverySaltB64 ?: return@withLock UnlockOutcome.Failed("No recovery salt", null), Base64.NO_WRAP)
        val installSalt = Base64.decode(snap.installSaltB64 ?: return@withLock UnlockOutcome.Failed("No install salt", null), Base64.NO_WRAP)

        if (recBlob.size < 13) return@withLock UnlockOutcome.Failed("Corrupt recovery blob", null)
        val recIv = recBlob.copyOfRange(0, 12)
        val recCt = recBlob.copyOfRange(12, recBlob.size)

        val normBytes = RecoveryCodeUtil.normalizeCode(recoveryCodeInput).toByteArray(Charsets.UTF_8)
        val recKdfKey = CryptoPrimitives.deriveArgon2id(
            passwordBytes = normBytes,
            salt = recSalt,
            tCostIterations = 2,
            mCostInKibibytes = 32768,
            parallelism = CryptoPrimitives.recommendedArgonParallelism()
        )
        normBytes.fill(0)

        var keystoreSecret: ByteArray? = null
        var argonHash: ByteArray? = null
        try {
            keystoreSecret = try {
                CryptoPrimitives.aesGcmDecrypt(
                    key = recKdfKey,
                    iv = recIv,
                    ciphertext = recCt,
                    aad = "pulse-recovery-v1".toByteArray()
                )
            } catch (_: Exception) {
                return@withLock UnlockOutcome.Failed("Recovery code did not match", null)
            }

            if (snap.isStrictModeEnabled || passphraseOnlyFallback) {
                val chars = passphraseChars
                    ?: return@withLock UnlockOutcome.Failed("Vault Passphrase is also required in Strict Mode", null)
                val strictSalt = Base64.decode(snap.strictSaltB64!!, Base64.NO_WRAP)
                val expectedVerifier = Base64.decode(snap.strictVerifierB64!!, Base64.NO_WRAP)
                val pwBytes = CryptoPrimitives.charsToUtf8Bytes(chars)
                try {
                    argonHash = CryptoPrimitives.deriveArgon2id(
                        passwordBytes = pwBytes,
                        salt = strictSalt,
                        tCostIterations = snap.strictArgonT,
                        mCostInKibibytes = snap.strictArgonM,
                        parallelism = snap.strictArgonP
                    )
                } finally {
                    pwBytes.fill(0)
                }
                val computed = CryptoPrimitives.hkdfSha256(
                    ikm = argonHash,
                    salt = strictSalt,
                    info = "pulse-strict-verifier-v1".toByteArray(),
                    length = 32
                )
                val ok = CryptoPrimitives.constantTimeEquals(computed, expectedVerifier)
                computed.fill(0)
                if (!ok) return@withLock UnlockOutcome.Failed("Vault Passphrase did not match", null)
            }

            val oldKeyAlias = snap.activeKeyAlias
            if (!passphraseOnlyFallback && newEncryptCipher != null) {
                val newWrapped = newEncryptCipher.doFinal(keystoreSecret)
                configStore.updateWrappedSecret(
                    wrappedSecret = newWrapped,
                    wrappedIv = newEncryptCipher.iv,
                    passphraseOnlyFallback = false,
                    activeKeyAlias = newKeyAlias
                )
                if (oldKeyAlias != newKeyAlias) {
                    keystoreManager.deleteWrapKey(oldKeyAlias)
                }
            } else if (argonHash != null) {
                val wrapKey = CryptoPrimitives.hkdfSha256(
                    ikm = argonHash,
                    salt = installSalt,
                    info = "pulse-fallback-wrap-v1".toByteArray(),
                    length = 32
                )
                try {
                    val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(wrapKey, keystoreSecret)
                    configStore.updateWrappedSecret(ct, iv, passphraseOnlyFallback = true)
                } finally {
                    wrapKey.fill(0)
                }
            }

            configStore.clearFailedAttempts()
            setMasterKeyFromParts(
                keystoreSecret = keystoreSecret,
                argonHash = argonHash,
                installSalt = installSalt,
                includeArgonInMaster = snap.isStrictModeEnabled || passphraseOnlyFallback
            )
            return@withLock UnlockOutcome.Unlocked
        } finally {
            recKdfKey.fill(0)
            keystoreSecret?.fill(0)
            argonHash?.fill(0)
            CryptoPrimitives.zeroize(passphraseChars)
        }
    }

    /**
     * Re-keys Strict Mode without losing encrypted database or photos?
     * Note: Because masterKey incorporates Argon2id(passphrase) in Strict Mode, toggling Strict Mode
     * or changing the Strict Mode passphrase is performed while unlocked by re-keying SQLCipher
     * and re-wrapping photo data keys if needed; for simplicity and zero risk of data loss,
     * callers pass a rekey callback when masterKey changes!
     */
    suspend fun configureStrictModeWhileUnlocked(
        enable: Boolean,
        newPassphraseChars: CharArray?,
        wipeAfterFailures: Int,
        encryptCipherForRewrap: Cipher?,
        newKeyAlias: String = KeystoreManager.KEY_ALIAS,
        onMasterKeyRotated: suspend (oldMaster: ByteArray, newMaster: ByteArray) -> Unit
    ): String = mutex.withLock {
        val currentMaster = masterKey?.copyOf() ?: throw IllegalStateException("Vault locked")
        val snap = configStore.snapshot()
        val oldKeyAlias = snap.activeKeyAlias
        val installSalt = Base64.decode(snap.installSaltB64!!, Base64.NO_WRAP)

        // Generate a fresh keystoreSecret if rotating, or unwrap via cipher
        val freshKeystoreSecret = CryptoPrimitives.randomBytes(32)
        val recoveryCode = RecoveryCodeUtil.generateRecoveryCode()
        val recoverySalt = CryptoPrimitives.randomBytes(16)
        val recBytes = RecoveryCodeUtil.normalizeCode(recoveryCode).toByteArray(Charsets.UTF_8)
        val recKdfKey = CryptoPrimitives.deriveArgon2id(recBytes, recoverySalt, 2, 32768, CryptoPrimitives.recommendedArgonParallelism())
        val (recIv, recCt) = CryptoPrimitives.aesGcmEncrypt(recKdfKey, freshKeystoreSecret, "pulse-recovery-v1".toByteArray())
        recBytes.fill(0)
        recKdfKey.fill(0)

        var argonHash: ByteArray? = null
        var strictSalt: ByteArray? = null
        var strictVerifier: ByteArray? = null
        val mCost = 65536
        val tCost = 3
        val pCost = CryptoPrimitives.recommendedArgonParallelism()

        try {
            if (enable) {
                val chars = newPassphraseChars ?: throw IllegalArgumentException("Passphrase required")
                val pwBytes = CryptoPrimitives.charsToUtf8Bytes(chars)
                strictSalt = CryptoPrimitives.randomBytes(16)
                try {
                    argonHash = CryptoPrimitives.deriveArgon2id(pwBytes, strictSalt, tCost, mCost, pCost)
                    strictVerifier = CryptoPrimitives.hkdfSha256(argonHash, strictSalt, "pulse-strict-verifier-v1".toByteArray(), 32)
                } finally {
                    pwBytes.fill(0)
                }
            }

            // Wrap freshKeystoreSecret BEFORE rekeying DB so any cipher error leaves existing vault intact
            val wrappedSecret: ByteArray
            val wrappedIv: ByteArray
            val fallbackOnly: Boolean
            if (encryptCipherForRewrap != null) {
                wrappedSecret = encryptCipherForRewrap.doFinal(freshKeystoreSecret)
                wrappedIv = encryptCipherForRewrap.iv
                fallbackOnly = false
            } else {
                val ah = argonHash ?: throw IllegalStateException("Passphrase required without device lock")
                val wk = CryptoPrimitives.hkdfSha256(ah, installSalt, "pulse-fallback-wrap-v1".toByteArray(), 32)
                try {
                    val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(wk, freshKeystoreSecret)
                    wrappedIv = iv
                    wrappedSecret = ct
                    fallbackOnly = true
                } finally {
                    wk.fill(0)
                }
            }

            val ikm = if (enable && argonHash != null) freshKeystoreSecret + argonHash else freshKeystoreSecret
            val info = if (enable) "pulse-master-strict-v1" else "pulse-master-v1"
            val newMaster = CryptoPrimitives.hkdfSha256(ikm, installSalt, info.toByteArray(), 32)
            ikm.fill(0)

            onMasterKeyRotated(currentMaster, newMaster)

            val committedAlias = if (fallbackOnly) oldKeyAlias else newKeyAlias
            configStore.saveInitialVault(
                wrappedSecret = wrappedSecret,
                wrappedIv = wrappedIv,
                recoveryWrappedBlob = recIv + recCt,
                recoverySalt = recoverySalt,
                installSalt = installSalt,
                strictMode = enable,
                strictSalt = strictSalt,
                strictVerifier = strictVerifier,
                strictM = mCost,
                strictT = tCost,
                strictP = pCost,
                passphraseOnlyFallback = fallbackOnly,
                activeKeyAlias = committedAlias
            )
            configStore.updateWipeThreshold(wipeAfterFailures)
            if (!fallbackOnly && oldKeyAlias != committedAlias) {
                keystoreManager.deleteWrapKey(oldKeyAlias)
            }

            masterKey?.fill(0)
            masterKey = newMaster
            return@withLock recoveryCode
        } finally {
            currentMaster.fill(0)
            freshKeystoreSecret.fill(0)
            argonHash?.fill(0)
            CryptoPrimitives.zeroize(newPassphraseChars)
        }
    }

    private fun setMasterKeyFromParts(
        keystoreSecret: ByteArray,
        argonHash: ByteArray?,
        installSalt: ByteArray,
        includeArgonInMaster: Boolean
    ) {
        val ikm = if (includeArgonInMaster && argonHash != null) {
            keystoreSecret + argonHash
        } else {
            keystoreSecret.copyOf()
        }
        val info = if (includeArgonInMaster) "pulse-master-strict-v1" else "pulse-master-v1"
        val derived = CryptoPrimitives.hkdfSha256(ikm, installSalt, info.toByteArray(), 32)
        ikm.fill(0)
        masterKey?.fill(0)
        masterKey = derived
    }

    private fun remainingAttempts(snap: VaultConfigSnapshot): Int? =
        if (snap.wipeAfterFailures > 0) (snap.wipeAfterFailures - snap.failedAttempts).coerceAtLeast(0) else null

    private suspend fun handleFailedAttempt(snap: VaultConfigSnapshot): UnlockOutcome {
        val nextCount = snap.failedAttempts + 1
        if (snap.wipeAfterFailures > 0 && nextCount >= snap.wipeAfterFailures) {
            cryptoShredVault()
            return UnlockOutcome.WipedAfterMaxAttempts
        }
        val delaySec = when {
            nextCount < 3 -> 0L
            nextCount == 3 -> 10L
            nextCount == 4 -> 30L
            nextCount == 5 -> 60L
            else -> 300L
        }
        val until = if (delaySec > 0) System.currentTimeMillis() + delaySec * 1000L else 0L
        configStore.recordFailedAttempt(nextCount, until)
        val rem = if (snap.wipeAfterFailures > 0) snap.wipeAfterFailures - nextCount else null
        return if (delaySec > 0) {
            UnlockOutcome.LockedOut(delaySec)
        } else {
            UnlockOutcome.Failed("Incorrect Vault Passphrase", rem)
        }
    }

    suspend fun cryptoShredVault() {
        lockNow()
        keystoreManager.deleteAllWrapKeys()
        configStore.cryptoShredAllSecrets()
        // Remove encrypted database and photo vault files
        runCatching { context.deleteDatabase("pulse_vault.db") }
        runCatching {
            File(context.filesDir, "vault_photos").deleteRecursively()
        }
    }

    fun lockNow() {
        preLockCallbacks.toList().forEach { runCatching { it() } }
        onLockCallbacks.toList().forEach { runCatching { it() } }
        masterKey?.fill(0)
        masterKey = null
    }
}
