package io.homeassistant.companion.android.authenticator

import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity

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

    private val executor = ContextCompat.getMainExecutor(fragmentActivity)
    private val biometricPrompt = BiometricPrompt(fragmentActivity, executor, AuthenticatorCallback(callback))

    fun authenticate(title: String) {
        val promptDialog = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setConfirmationRequired(false)
            .setAllowedAuthenticators(AUTH_TYPES)
            .build()

        biometricPrompt.authenticate(promptDialog)
    }
}
