package com.example.security

/**
 * Pure key-derivation layer for the biometric-only vault. No Android types, so it is fully
 * unit-testable on the JVM.
 *
 * ```
 * pulse_wrap (AndroidKeyStore, BIOMETRIC_STRONG per-use CryptoObject)
 *        │ unwraps
 *        ▼
 * keystoreSecret (32 random bytes)
 *        │ HKDF-SHA256(salt = installSalt, info = "pulse-master-v1")
 *        ▼
 * masterKey ──HKDF──► dbKey        → SQLCipher raw key  x'<64 hex>'  (no PBKDF2)
 *           └─HKDF──► photoWrapKey → wraps per-photo photoDataKey (GCM AAD = entryId:photoId)
 * ```
 *
 * The one-time Recovery Key (160 random bits) is an independent wrap of `keystoreSecret`.
 * Because it is already uniformly random, it is expanded with HKDF rather than a password KDF.
 * There is no unlock passphrase anywhere in this hierarchy.
 */
object KeyHierarchy {

    /** Stored in DataStore so future layout changes can be migrated explicitly. */
    const val VERSION = 2

    const val SECRET_BYTES = 32
    const val INSTALL_SALT_BYTES = 16
    const val RECOVERY_SALT_BYTES = 16
    private const val GCM_IV_BYTES = 12
    private const val GCM_TAG_BYTES = 16

    // Labels are frozen: changing any of them changes every derived key.
    private val MASTER_INFO = "pulse-master-v1".toByteArray(Charsets.US_ASCII)
    private val DB_SALT = "pulse-db-salt".toByteArray(Charsets.US_ASCII)
    private val DB_INFO = "pulse-sqlcipher-db-v1".toByteArray(Charsets.US_ASCII)
    private val PHOTO_SALT = "pulse-photo-wrap-salt".toByteArray(Charsets.US_ASCII)
    private val PHOTO_INFO = "pulse-photo-wrap-v1".toByteArray(Charsets.US_ASCII)
    private val RECOVERY_INFO = "pulse-recovery-v2".toByteArray(Charsets.US_ASCII)
    private val APP_SECRETS_SALT = "pulse-app-secrets-salt".toByteArray(Charsets.US_ASCII)
    private val APP_SECRETS_INFO = "pulse-app-secrets-v1".toByteArray(Charsets.US_ASCII)
    private val RECOVERY_AAD = "pulse-recovery-v2".toByteArray(Charsets.US_ASCII)

    fun newKeystoreSecret(): ByteArray = CryptoPrimitives.randomBytes(SECRET_BYTES)
    fun newInstallSalt(): ByteArray = CryptoPrimitives.randomBytes(INSTALL_SALT_BYTES)
    fun newRecoverySalt(): ByteArray = CryptoPrimitives.randomBytes(RECOVERY_SALT_BYTES)

    fun deriveMasterKey(keystoreSecret: ByteArray, installSalt: ByteArray): ByteArray {
        require(keystoreSecret.size == SECRET_BYTES) { "keystoreSecret must be $SECRET_BYTES bytes" }
        require(installSalt.isNotEmpty()) { "installSalt required" }
        return CryptoPrimitives.hkdfSha256(keystoreSecret, installSalt, MASTER_INFO, 32)
    }

    fun deriveDbKey(masterKey: ByteArray): ByteArray =
        CryptoPrimitives.hkdfSha256(masterKey, DB_SALT, DB_INFO, 32)

    /**
     * SQLCipher raw-key form `x'<64 lowercase hex>'` as ASCII bytes. Supplying a raw key makes
     * SQLCipher skip its per-open PBKDF2 (256k iterations), which is redundant because the key is
     * already a uniform 256-bit HKDF output. Caller must zero the result after use.
     */
    fun deriveDbRawHexKey(masterKey: ByteArray): ByteArray {
        val dbKey = deriveDbKey(masterKey)
        return try {
            CryptoPrimitives.toRawSqlCipherKeyBytes(dbKey)
        } finally {
            dbKey.fill(0)
        }
    }

    fun derivePhotoWrapKey(masterKey: ByteArray): ByteArray =
        CryptoPrimitives.hkdfSha256(masterKey, PHOTO_SALT, PHOTO_INFO, 32)

    /** Key for small app secrets kept outside the database (e.g. the Gemini API key). */
    fun deriveAppSecretsKey(masterKey: ByteArray): ByteArray =
        CryptoPrimitives.hkdfSha256(masterKey, APP_SECRETS_SALT, APP_SECRETS_INFO, 32)

    /** Returns `iv || ciphertext+tag`. */
    fun wrapWithRecoveryCode(keystoreSecret: ByteArray, recoveryCode: String, recoverySalt: ByteArray): ByteArray {
        val key = recoveryWrapKey(recoveryCode, recoverySalt)
        return try {
            val (iv, ct) = CryptoPrimitives.aesGcmEncrypt(key, keystoreSecret, RECOVERY_AAD)
            iv + ct
        } finally {
            key.fill(0)
        }
    }

    /** Returns the unwrapped keystoreSecret, or null if the code is wrong or the blob is corrupt. */
    fun unwrapWithRecoveryCode(blob: ByteArray, recoveryCode: String, recoverySalt: ByteArray): ByteArray? {
        if (blob.size < GCM_IV_BYTES + GCM_TAG_BYTES + 1) return null
        if (RecoveryCodeUtil.normalizeCode(recoveryCode).length != RecoveryCodeUtil.CODE_LENGTH) return null
        val key = recoveryWrapKey(recoveryCode, recoverySalt)
        return try {
            val iv = blob.copyOfRange(0, GCM_IV_BYTES)
            val ct = blob.copyOfRange(GCM_IV_BYTES, blob.size)
            CryptoPrimitives.aesGcmDecrypt(key, iv, ct, RECOVERY_AAD)
                .takeIf { it.size == SECRET_BYTES }
        } catch (_: Exception) {
            null
        } finally {
            key.fill(0)
        }
    }

    private fun recoveryWrapKey(recoveryCode: String, recoverySalt: ByteArray): ByteArray {
        val codeBytes = RecoveryCodeUtil.normalizeCode(recoveryCode).toByteArray(Charsets.US_ASCII)
        return try {
            CryptoPrimitives.hkdfSha256(codeBytes, recoverySalt, RECOVERY_INFO, 32)
        } finally {
            codeBytes.fill(0)
        }
    }

    /** Escalating delay after repeated wrong Recovery Key entries (seconds). */
    fun recoveryBackoffSeconds(failedAttempts: Int): Long = when {
        failedAttempts < 3 -> 0L
        failedAttempts == 3 -> 10L
        failedAttempts == 4 -> 30L
        failedAttempts == 5 -> 60L
        else -> 300L
    }
}
