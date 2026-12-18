package com.example.security

import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import javax.crypto.Cipher

sealed interface BiometricFailure {
    /** User dismissed the prompt or the system cancelled it. */
    data object Cancelled : BiometricFailure
    /** User tapped the negative button ("Use Recovery Key"). */
    data object UseRecovery : BiometricFailure
    /** Too many failed biometric attempts; the OS imposes the lockout. */
    data class LockedOut(val permanent: Boolean, val message: String) : BiometricFailure
    data class Error(val message: String) : BiometricFailure
}

/**
 * Biometric-only `BiometricPrompt(CryptoObject)`: Class 3 biometrics, no device-credential
 * fallback, no passphrase. The Keystore key is per-use, so every unlock needs this prompt.
 */
object BiometricAuthHelper {

    /** The prompt currently on screen, so it can be withdrawn when the screen turns off. */
    private var activePrompt: BiometricPrompt? = null

    /**
     * Withdraws the prompt that is showing, if any. Called when the screen turns off so a
     * biometric sheet is never left waiting behind (or popping up over) the lock screen.
     */
    fun cancelActive() {
        activePrompt?.let { runCatching { it.cancelAuthentication() } }
        activePrompt = null
    }

    fun authenticateWithCrypto(
        activity: FragmentActivity,
        title: String,
        subtitle: String,
        negativeButtonText: String,
        cipher: Cipher,
        onSuccess: (Cipher) -> Unit,
        onFailure: (BiometricFailure) -> Unit
    ) {
        cancelActive()
        lateinit var prompt: BiometricPrompt
        prompt = BiometricPrompt(
            activity,
            ContextCompat.getMainExecutor(activity),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    if (activePrompt === prompt) activePrompt = null
                    val authedCipher = result.cryptoObject?.cipher
                    if (authedCipher != null) {
                        onSuccess(authedCipher)
                    } else {
                        onFailure(BiometricFailure.Error("Cryptographic object missing after authentication"))
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (activePrompt === prompt) activePrompt = null
                    val failure = when (errorCode) {
                        BiometricPrompt.ERROR_NEGATIVE_BUTTON -> BiometricFailure.UseRecovery
                        BiometricPrompt.ERROR_USER_CANCELED,
                        BiometricPrompt.ERROR_CANCELED -> BiometricFailure.Cancelled
                        BiometricPrompt.ERROR_LOCKOUT -> BiometricFailure.LockedOut(false, errString.toString())
                        BiometricPrompt.ERROR_LOCKOUT_PERMANENT -> BiometricFailure.LockedOut(true, errString.toString())
                        else -> BiometricFailure.Error(errString.toString())
                    }
                    onFailure(failure)
                }

                override fun onAuthenticationFailed() {
                    // Non-matching biometric: the system prompt stays up for a retry.
                }
            }
        )

        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setSubtitle(subtitle)
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButtonText(negativeButtonText)
            // Face unlock completes without an extra "Confirm" tap.
            .setConfirmationRequired(false)
            .build()

        activePrompt = prompt
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }
}
