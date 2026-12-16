package io.homeassistant.companion.android.authenticator

import androidx.biometric.AuthenticationResult as BiometricAuthenticationResult
import androidx.biometric.AuthenticationResultCallback
import androidx.biometric.BiometricPrompt
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import timber.log.Timber

/**
 * Maps biometric prompt events to an [AuthenticationResult] and forwards it to [callback].
 *
 * A rejected attempt (for example an unrecognized fingerprint) is reported as [AuthenticationResult.FAILED]
 * since the prompt stays open for another try, while a user cancellation is reported as
 * [AuthenticationResult.CANCELED] and any other error as [AuthenticationResult.ERROR].
 */
internal class AuthenticatorCallback(private val callback: (AuthenticationResult) -> Unit) :
    AuthenticationResultCallback {

    override fun onAuthResult(result: BiometricAuthenticationResult) {
        when (result) {
            is BiometricAuthenticationResult.Success -> callback(AuthenticationResult.SUCCESS)

            is BiometricAuthenticationResult.Error -> {
                Timber.d("Authenticator onAuthenticationError -> ${result.errorCode} :: ${result.errString}")
                if (result.errorCode == BiometricPrompt.ERROR_USER_CANCELED) {
                    callback(AuthenticationResult.CANCELED)
                } else {
                    callback(AuthenticationResult.ERROR)
                }
            }

            // The prompt never offers custom fallback options
            is BiometricAuthenticationResult.CustomFallbackSelected -> callback(AuthenticationResult.ERROR)
        }
    }

    override fun onAuthAttemptFailed() {
        callback(AuthenticationResult.FAILED)
    }
}
