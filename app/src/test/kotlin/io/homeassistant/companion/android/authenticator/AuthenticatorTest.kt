package io.homeassistant.companion.android.authenticator

import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.mockk.mockk
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
class AuthenticatorTest {

    private val results = mutableListOf<AuthenticationResult>()

    private val authenticator: Authenticator by lazy {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        Authenticator(activity) { results += it }
    }

    @Test
    fun `Given authentication succeeds then report SUCCESS`() {
        authenticator.authenticationCallback.onAuthenticationSucceeded(mockk(relaxed = true))

        assertEquals(listOf(AuthenticationResult.SUCCESS), results)
    }

    @Test
    fun `Given a rejected biometric attempt then report FAILED`() {
        authenticator.authenticationCallback.onAuthenticationFailed()

        assertEquals(listOf(AuthenticationResult.FAILED), results)
    }

    @Test
    fun `Given a rejected attempt followed by success then report FAILED then SUCCESS`() {
        authenticator.authenticationCallback.onAuthenticationFailed()
        authenticator.authenticationCallback.onAuthenticationSucceeded(mockk(relaxed = true))

        assertEquals(listOf(AuthenticationResult.FAILED, AuthenticationResult.SUCCESS), results)
    }

    @Test
    fun `Given the user cancels then report CANCELED`() {
        assertErrorReports(BiometricPrompt.ERROR_USER_CANCELED, AuthenticationResult.CANCELED)
    }

    @Test
    fun `Given a lockout error then report ERROR`() {
        assertErrorReports(BiometricPrompt.ERROR_LOCKOUT, AuthenticationResult.ERROR)
    }

    @Test
    fun `Given the negative button is pressed then report ERROR`() {
        assertErrorReports(BiometricPrompt.ERROR_NEGATIVE_BUTTON, AuthenticationResult.ERROR)
    }

    private fun assertErrorReports(errorCode: Int, expected: AuthenticationResult) {
        authenticator.authenticationCallback.onAuthenticationError(errorCode, "error")

        assertEquals(listOf(expected), results)
    }
}
