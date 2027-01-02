package io.homeassistant.companion.android.launch

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.authenticator.Authenticator
import io.homeassistant.companion.android.authenticator.Authenticator.Companion.AuthenticationResult
import io.mockk.mockk
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class AppLockEffectTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @Test
    fun `Given locked generation changes when superseded prompt reports cancel, error, or success then ignored and replacement prompt authenticates`() {
        var lockedGeneration by mutableStateOf<Long?>(1L)
        val succeededGenerations = mutableListOf<Long>()
        var dismissCount = 0
        val authenticators = mutableListOf<Authenticator>()
        val callbacks = mutableListOf<(AuthenticationResult) -> Unit>()

        composeTestRule.setContent {
            AppLockEffect(
                lockedGeneration = lockedGeneration,
                onAuthSucceeded = { succeededGenerations += it },
                rememberAuth = { callback ->
                    remember {
                        val authenticator = mockk<Authenticator>(relaxed = true)
                        authenticators += authenticator
                        callbacks += callback
                        authenticator
                    }
                },
                onDismiss = { dismissCount++ },
            )
        }
        composeTestRule.waitForIdle()

        assertEquals(1, authenticators.size)
        verify(exactly = 1) { authenticators[0].authenticate(any()) }

        // Switch to a new locked generation: previous prompt is cancelled and replaced
        lockedGeneration = 2L
        composeTestRule.waitForIdle()

        verify(exactly = 1) { authenticators[0].cancel() }
        assertEquals(2, authenticators.size)
        verify(exactly = 1) { authenticators[1].authenticate(any()) }

        // Superseded prompt callbacks cannot finish the activity or unlock the new generation
        callbacks[0](AuthenticationResult.CANCELED)
        callbacks[0](AuthenticationResult.ERROR)
        callbacks[0](AuthenticationResult.SUCCESS)
        assertEquals(0, dismissCount)
        assertEquals(emptyList<Long>(), succeededGenerations)

        // Replacement prompt still authenticates for the new generation
        callbacks[1](AuthenticationResult.SUCCESS)
        assertEquals(listOf(2L), succeededGenerations)
    }

    @Test
    fun `Given locked generation clears to null when previous prompt reports cancel, error, or success then prompt is cancelled and callbacks are ignored`() {
        var lockedGeneration by mutableStateOf<Long?>(1L)
        val succeededGenerations = mutableListOf<Long>()
        var dismissCount = 0
        val authenticators = mutableListOf<Authenticator>()
        val callbacks = mutableListOf<(AuthenticationResult) -> Unit>()

        composeTestRule.setContent {
            AppLockEffect(
                lockedGeneration = lockedGeneration,
                onAuthSucceeded = { succeededGenerations += it },
                rememberAuth = { callback ->
                    remember {
                        val authenticator = mockk<Authenticator>(relaxed = true)
                        authenticators += authenticator
                        callbacks += callback
                        authenticator
                    }
                },
                onDismiss = { dismissCount++ },
            )
        }
        composeTestRule.waitForIdle()

        lockedGeneration = null
        composeTestRule.waitForIdle()

        verify(exactly = 1) { authenticators[0].cancel() }
        callbacks[0](AuthenticationResult.CANCELED)
        callbacks[0](AuthenticationResult.ERROR)
        callbacks[0](AuthenticationResult.SUCCESS)
        assertEquals(0, dismissCount)
        assertEquals(emptyList<Long>(), succeededGenerations)
    }

    @Test
    fun `Given active locked prompt when failed, canceled, or errored then failed is no-op and cancel or error dismisses`() {
        val callbacks = mutableListOf<(AuthenticationResult) -> Unit>()
        val succeededGenerations = mutableListOf<Long>()
        var dismissCount = 0

        composeTestRule.setContent {
            AppLockEffect(
                lockedGeneration = 1L,
                onAuthSucceeded = { succeededGenerations += it },
                rememberAuth = { callback ->
                    remember {
                        callbacks += callback
                        mockk<Authenticator>(relaxed = true)
                    }
                },
                onDismiss = { dismissCount++ },
            )
        }
        composeTestRule.waitForIdle()

        callbacks[0](AuthenticationResult.FAILED)
        assertEquals(0, dismissCount)
        assertEquals(emptyList<Long>(), succeededGenerations)

        callbacks[0](AuthenticationResult.CANCELED)
        assertEquals(1, dismissCount)

        callbacks[0](AuthenticationResult.ERROR)
        assertEquals(2, dismissCount)
    }

    @Test
    fun `Given same locked generation when authenticator instance changes then restarts prompt and still unlocks`() {
        var authVersion by mutableStateOf(0)
        val succeededGenerations = mutableListOf<Long>()
        val authenticators = mutableListOf<Authenticator>()
        val callbacks = mutableListOf<(AuthenticationResult) -> Unit>()

        composeTestRule.setContent {
            val version = authVersion
            AppLockEffect(
                lockedGeneration = 1L,
                onAuthSucceeded = { succeededGenerations += it },
                rememberAuth = { callback ->
                    remember(version) {
                        val authenticator = mockk<Authenticator>(relaxed = true)
                        authenticators += authenticator
                        callbacks += callback
                        authenticator
                    }
                },
                onDismiss = {},
            )
        }
        composeTestRule.waitForIdle()
        assertEquals(1, authenticators.size)
        verify(exactly = 1) { authenticators[0].authenticate(any()) }

        // Restart DisposableEffect without changing lockedGeneration
        authVersion = 1
        composeTestRule.waitForIdle()

        verify(exactly = 1) { authenticators[0].cancel() }
        assertEquals(2, authenticators.size)
        verify(exactly = 1) { authenticators[1].authenticate(any()) }

        callbacks[1](AuthenticationResult.SUCCESS)
        assertEquals(listOf(1L), succeededGenerations)
    }
}
