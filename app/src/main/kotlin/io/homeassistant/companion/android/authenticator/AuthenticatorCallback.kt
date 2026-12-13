package io.homeassistant.companion.android.authenticator

import androidx.biometric.BiometricPrompt
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import timber.log.Timber

/**
 * Maps [BiometricPrompt] events to an [AuthenticationResult] and forwards it to [callback].
 *
 * A rejected attempt (for example an unrecognized fingerprint) is reported as [AuthenticationResult.FAILED]
 * since the prompt stays open for another try, while a user cancellation is reported as
 * [AuthenticationResult.CANCELED] and any other error as [AuthenticationResult.ERROR].
 */
internal class AuthenticatorCallback(private val callback: (AuthenticationResult) -> Unit) :
    BiometricPrompt.AuthenticationCallback() {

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
