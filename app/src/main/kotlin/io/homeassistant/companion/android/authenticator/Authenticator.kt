package io.homeassistant.companion.android.authenticator

import androidx.annotation.VisibleForTesting
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import timber.log.Timber

class Authenticator(fragmentActivity: FragmentActivity, callback: (AuthenticationResult) -> Unit) {
    companion object {
        enum class AuthenticationResult {
            ERROR,
            SUCCESS,
            CANCELED,
            FAILED,
        }

        const val AUTH_TYPES = Authenticators.DEVICE_CREDENTIAL or Authenticators.BIOMETRIC_WEAK
    }

    /** Callback registered with the [BiometricPrompt], mapping its events to an [AuthenticationResult]. */
    @VisibleForTesting
    internal val authenticationCallback = object : BiometricPrompt.AuthenticationCallback() {
        override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
            super.onAuthenticationError(errorCode, errString)
            Timber.d("Unlock onAuthenticationError -> $errorCode :: $errString")
            if (errorCode == BiometricPrompt.ERROR_USER_CANCELED) {
                callback(AuthenticationResult.CANCELED)
            } else {
                callback(AuthenticationResult.ERROR)
            }
        }
        override fun onAuthenticationFailed() {
            super.onAuthenticationFailed()
            callback(AuthenticationResult.FAILED)
        }
        override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
            super.onAuthenticationSucceeded(result)
            callback(AuthenticationResult.SUCCESS)
        }
    }

    private val executor = ContextCompat.getMainExecutor(fragmentActivity)
    private val biometricPrompt = BiometricPrompt(fragmentActivity, executor, authenticationCallback)

    fun authenticate(title: String) {
        val promptDialog = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setConfirmationRequired(false)
            .setAllowedAuthenticators(AUTH_TYPES)
            .build()

        biometricPrompt.authenticate(promptDialog)
    }
}
