package io.homeassistant.companion.android.authenticator

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.annotation.VisibleForTesting
import androidx.biometric.AuthenticationRequest.Biometric
import androidx.biometric.AuthenticationRequest.Companion.biometricRequest
import androidx.biometric.AuthenticationResultLauncher
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricManager.Authenticators
import androidx.biometric.compose.rememberAuthenticationLauncher
import androidx.biometric.registerForAuthenticationResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult

/**
 * Prompts the user to authenticate with a biometric or the device credential.
 *
 * From a composable, use [rememberAuthenticator] instead of the activity constructor.
 */
class Authenticator internal constructor(private val launcher: AuthenticationResultLauncher) {

    /**
     * Must be called while [activity] is initializing (field initializer or `onCreate`), and only once per activity.
     */
    constructor(activity: ComponentActivity, callback: (AuthenticationResult) -> Unit) :
        this(activity.registerForAuthenticationResult(AuthenticatorCallback(callback)))

    companion object {
        enum class AuthenticationResult {
            ERROR,
            SUCCESS,
            CANCELED,
            FAILED,
        }

        // Must match the request built in [authenticate]
        @VisibleForTesting
        const val AUTH_TYPES = Authenticators.DEVICE_CREDENTIAL or Authenticators.BIOMETRIC_WEAK

        /** Returns whether the device can currently show the prompt of [authenticate]. */
        fun canAuthenticate(context: Context): Boolean =
            BiometricManager.from(context).canAuthenticate(AUTH_TYPES) == BiometricManager.BIOMETRIC_SUCCESS
    }

    /** Shows the authentication prompt with the given [title]. */
    fun authenticate(title: String) {
        val request = biometricRequest(title, Biometric.Fallback.DeviceCredential) {
            setMinStrength(Biometric.Strength.Class2)
            setIsConfirmationRequired(false)
        }

        launcher.launch(request)
    }

    /** Cancels any currently displayed authentication prompt. */
    fun cancel() {
        launcher.cancel()
    }
}

/** Remembers an [Authenticator] reporting its results to [callback]. */
@Composable
fun rememberAuthenticator(callback: (AuthenticationResult) -> Unit): Authenticator {
    val launcher = rememberAuthenticationLauncher(AuthenticatorCallback(callback))

    return remember(launcher) { Authenticator(launcher) }
}
