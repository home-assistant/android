package io.homeassistant.companion.android.authenticator

import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import androidx.activity.ComponentActivity
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AUTH_TYPES
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBiometricManager
import org.robolectric.shadows.ShadowBiometricPrompt

private const val TITLE = "Unlock"

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class AuthenticatorTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val results = mutableListOf<AuthenticationResult>()

    @Test
    fun `Given no authenticator available when checking canAuthenticate then return false`() {
        setAuthenticatorAvailable(false)

        assertFalse(Authenticator.canAuthenticate(context))
    }

    @Test
    fun `Given an authenticator available when checking canAuthenticate then return true`() {
        setAuthenticatorAvailable(true)

        assertTrue(Authenticator.canAuthenticate(context))
    }

    @Test
    fun `Given an activity authenticator when authenticating then show a weak biometric or credential prompt`() {
        launchActivityAuthenticator()

        val prompt = currentPrompt()
        assertEquals(TITLE, prompt.title)
        assertEquals(AUTH_TYPES, prompt.allowedAuthenticators)
        assertFalse(prompt.isConfirmationRequired)
    }

    @Test
    fun `Given an activity authenticator when a rejected attempt is followed by success then report FAILED then SUCCESS`() {
        launchActivityAuthenticator()

        ShadowBiometricPrompt.failCurrentSessionOnce()
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        shadowOf(context.mainLooper).idle()

        assertEquals(listOf(AuthenticationResult.FAILED, AuthenticationResult.SUCCESS), results)
    }

    @Test
    fun `Given an activity authenticator when the user cancels then report CANCELED`() {
        launchActivityAuthenticator()

        ShadowBiometricPrompt.authenticateCurrentSessionWithError(BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED, "")
        shadowOf(context.mainLooper).idle()

        assertEquals(listOf(AuthenticationResult.CANCELED), results)
    }

    @Test
    fun `Given a remembered authenticator when authenticating from an effect then report SUCCESS`() {
        setAuthenticatorAvailable(true)
        composeTestRule.setContent {
            val authenticator = rememberAuthenticator { results += it }
            LaunchedEffect(authenticator) { authenticator.authenticate(TITLE) }
        }
        composeTestRule.waitForIdle()

        assertEquals(TITLE, currentPrompt().title)
        ShadowBiometricPrompt.authenticateCurrentSessionSuccessfully()
        composeTestRule.waitForIdle()

        assertEquals(listOf(AuthenticationResult.SUCCESS), results)
    }

    private fun launchActivityAuthenticator() {
        setAuthenticatorAvailable(true)
        val activity = Robolectric.buildActivity(AuthenticatorActivity::class.java).setup().get()
        activity.authenticator.authenticate(TITLE)
        shadowOf(context.mainLooper).idle()
        activity.onResult = { results += it }
    }

    private fun currentPrompt(): BiometricPrompt = checkNotNull(ShadowBiometricPrompt.getCurrentPrompt())

    private fun setAuthenticatorAvailable(available: Boolean) {
        Shadow.extract<ShadowBiometricManager>(context.getSystemService(BiometricManager::class.java))
            .setCanAuthenticate(available)
    }
}

/** Registers its [Authenticator] as a field initializer, the way the app's activities do. */
internal class AuthenticatorActivity : ComponentActivity() {
    var onResult: (AuthenticationResult) -> Unit = {}
    val authenticator = Authenticator(this) { onResult(it) }
}
