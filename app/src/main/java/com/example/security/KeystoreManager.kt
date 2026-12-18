package com.example.security

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.biometric.BiometricManager
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec

enum class BiometricAvailability {
    Available,
    NoneEnrolled,
    NoHardware,
    SecurityUpdateRequired,
    TemporarilyUnavailable
}

sealed interface CipherInitResult {
    data class Ready(val cipher: Cipher) : CipherInitResult
    data object KeyInvalidated : CipherInitResult
    data object KeyMissing : CipherInitResult
    data object NoDeviceLockEnrolled : CipherInitResult
    data class Error(val message: String) : CipherInitResult
}

data class KeystoreSecurityStatus(
    val keyExists: Boolean,
    val isHardwareBacked: Boolean,
    val isStrongBoxBacked: Boolean,
    val authenticatorsAvailable: Boolean
)

class KeystoreManager(private val context: Context) {

    companion object {
        const val KEY_ALIAS = "pulse_wrap"
        const val KEY_ALIAS_ALT = "pulse_wrap_b"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    }

    fun standbyAlias(currentAlias: String): String =
        if (currentAlias == KEY_ALIAS) KEY_ALIAS_ALT else KEY_ALIAS

    /** Pulse unlock is biometric-only: Class 3 (BIOMETRIC_STRONG), no device-credential fallback. */
    fun biometricAvailability(): BiometricAvailability =
        when (BiometricManager.from(context).canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)) {
            BiometricManager.BIOMETRIC_SUCCESS -> BiometricAvailability.Available
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED -> BiometricAvailability.NoneEnrolled
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED -> BiometricAvailability.NoHardware
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED -> BiometricAvailability.SecurityUpdateRequired
            else -> BiometricAvailability.TemporarilyUnavailable
        }

    fun hasDeviceAuthAvailable(): Boolean = biometricAvailability() == BiometricAvailability.Available

    fun isStrongBoxSupported(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)

    fun generateOrReplaceWrapKey(alias: String = KEY_ALIAS): SecretKey {
        deleteWrapKey(alias)
        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val tryStrongBox = isStrongBoxSupported()
        return try {
            keyGenerator.init(buildSpec(alias = alias, useStrongBox = tryStrongBox))
            keyGenerator.generateKey()
        } catch (e: Exception) {
            if (tryStrongBox && (e is StrongBoxUnavailableException || e.cause is StrongBoxUnavailableException || e is java.security.ProviderException)) {
                keyGenerator.init(buildSpec(alias = alias, useStrongBox = false))
                keyGenerator.generateKey()
            } else {
                throw e
            }
        }
    }

    private fun buildSpec(alias: String, useStrongBox: Boolean): KeyGenParameterSpec {
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Timeout 0 = every use needs a fresh BiometricPrompt(CryptoObject). Biometric only.
            builder.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
            if (useStrongBox) {
                builder.setIsStrongBoxBacked(true)
            }
        }
        return builder.build()
    }

    fun getWrapKey(alias: String = KEY_ALIAS): SecretKey? {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        return ks.getKey(alias, null) as? SecretKey
    }

    fun deleteWrapKey(alias: String = KEY_ALIAS) {
        runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            if (ks.containsAlias(alias)) {
                ks.deleteEntry(alias)
            }
        }
    }

    fun deleteAllWrapKeys() {
        deleteWrapKey(KEY_ALIAS)
        deleteWrapKey(KEY_ALIAS_ALT)
    }

    fun initEncryptCipher(alias: String = KEY_ALIAS): CipherInitResult {
        if (!hasDeviceAuthAvailable()) return CipherInitResult.NoDeviceLockEnrolled
        return try {
            val key = generateOrReplaceWrapKey(alias)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key)
            CipherInitResult.Ready(cipher)
        } catch (e: KeyPermanentlyInvalidatedException) {
            CipherInitResult.KeyInvalidated
        } catch (e: Exception) {
            CipherInitResult.Error(e.message ?: "Keystore encryption init failed")
        }
    }

    fun initDecryptCipher(iv: ByteArray, alias: String = KEY_ALIAS): CipherInitResult {
        if (!hasDeviceAuthAvailable()) return CipherInitResult.NoDeviceLockEnrolled
        return try {
            val key = getWrapKey(alias) ?: return CipherInitResult.KeyMissing
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            CipherInitResult.Ready(cipher)
        } catch (e: KeyPermanentlyInvalidatedException) {
            CipherInitResult.KeyInvalidated
        } catch (e: Exception) {
            val msg = e.message ?: ""
            if (msg.contains("invalidated", ignoreCase = true) || msg.contains("permanently", ignoreCase = true)) {
                CipherInitResult.KeyInvalidated
            } else {
                CipherInitResult.Error(msg.ifEmpty { "Keystore decrypt init failed" })
            }
        }
    }

    fun inspectKeyStatus(alias: String = KEY_ALIAS): KeystoreSecurityStatus {
        val authOk = hasDeviceAuthAvailable()
        return try {
            val key = getWrapKey(alias) ?: return KeystoreSecurityStatus(false, false, false, authOk)
            val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEYSTORE)
            val info = factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo
            val hwBacked = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ||
                    info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                @Suppress("DEPRECATION")
                info.isInsideSecureHardware
            }
            val strongBox = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                info.securityLevel == KeyProperties.SECURITY_LEVEL_STRONGBOX
            } else {
                false
            }
            KeystoreSecurityStatus(true, hwBacked, strongBox, authOk)
        } catch (_: Exception) {
            KeystoreSecurityStatus(false, false, false, authOk)
        }
    }
}
