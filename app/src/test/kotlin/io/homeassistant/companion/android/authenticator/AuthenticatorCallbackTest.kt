package io.homeassistant.companion.android.authenticator

import androidx.biometric.BiometricPrompt
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.mockk.mockk
import java.util.stream.Stream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource

class AuthenticatorCallbackTest {

    private val results = mutableListOf<AuthenticationResult>()
    private val authenticatorCallback = AuthenticatorCallback { results += it }

    @Test
    fun `Given authentication succeeds then report SUCCESS`() {
        authenticatorCallback.onAuthenticationSucceeded(mockk(relaxed = true))

        assertEquals(listOf(AuthenticationResult.SUCCESS), results)
    }

    @Test
    fun `Given a rejected biometric attempt then report FAILED`() {
        authenticatorCallback.onAuthenticationFailed()

        assertEquals(listOf(AuthenticationResult.FAILED), results)
    }

    @Test
    fun `Given a rejected attempt followed by success then report FAILED then SUCCESS`() {
        authenticatorCallback.onAuthenticationFailed()
        authenticatorCallback.onAuthenticationSucceeded(mockk(relaxed = true))

        assertEquals(listOf(AuthenticationResult.FAILED, AuthenticationResult.SUCCESS), results)
    }

    @ParameterizedTest(name = "error code {0} reports {1}")
    @MethodSource("errorCodeToResult")
    fun `Given an authentication error then report the matching result`(
        errorCode: Int,
        expected: AuthenticationResult,
    ) {
        authenticatorCallback.onAuthenticationError(errorCode, "error")

        assertEquals(listOf(expected), results)
    }

    companion object {
        @JvmStatic
        fun errorCodeToResult(): Stream<Arguments> = Stream.of(
            Arguments.of(BiometricPrompt.ERROR_USER_CANCELED, AuthenticationResult.CANCELED),
            Arguments.of(BiometricPrompt.ERROR_LOCKOUT, AuthenticationResult.ERROR),
            Arguments.of(BiometricPrompt.ERROR_LOCKOUT_PERMANENT, AuthenticationResult.ERROR),
            Arguments.of(BiometricPrompt.ERROR_NEGATIVE_BUTTON, AuthenticationResult.ERROR),
            Arguments.of(BiometricPrompt.ERROR_CANCELED, AuthenticationResult.ERROR),
        )
    }
}
