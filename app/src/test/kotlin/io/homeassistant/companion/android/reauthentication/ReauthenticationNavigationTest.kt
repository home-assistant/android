package io.homeassistant.companion.android.reauthentication

import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.SavedStateHandle
import androidx.navigation.toRoute
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.android.testing.HiltTestApplication
import io.homeassistant.companion.android.HiltComponentActivity
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.onboarding.connection.navigation.ConnectionRoute
import io.homeassistant.companion.android.reauthentication.navigation.HandleReauthenticationNavigationEvents
import io.homeassistant.companion.android.reauthentication.navigation.ReauthenticationRoute
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit4Rule
import io.homeassistant.companion.android.testing.unit.TestSharedFlow
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = HiltTestApplication::class)
@HiltAndroidTest
class ReauthenticationNavigationTest {

    @get:Rule(order = 0)
    val hiltRule = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val composeTestRule = createAndroidComposeRule<HiltComponentActivity>()

    @get:Rule(order = 2)
    val mainDispatcherRule = MainDispatcherJUnit4Rule()

    @Test
    fun `Given ReauthenticationRoute arguments when read as ConnectionRoute then gives the URL to authenticate against`() {
        val savedStateHandle = SavedStateHandle(mapOf("serverId" to 42, "url" to "https://home.example.com"))

        assertEquals(
            ReauthenticationRoute(serverId = 42, url = "https://home.example.com"),
            savedStateHandle.toRoute<ReauthenticationRoute>(),
        )
        assertEquals(ConnectionRoute("https://home.example.com"), savedStateHandle.toRoute<ConnectionRoute>())
    }

    @Test
    fun `Given HandleReauthenticationNavigationEvents when viewModel emits Reauthenticated then invoke onReauthenticated`() = runTest {
        val sharedFlow = TestSharedFlow<ReauthenticationNavigationEvent>()
        val viewModel = mockk<ReauthenticationViewModel> {
            every { navigationEventsFlow } returns sharedFlow
        }
        var reauthenticated = false
        var snackbarShown = false

        composeTestRule.setContent {
            HandleReauthenticationNavigationEvents(
                viewModel = viewModel,
                onReauthenticated = { reauthenticated = true },
                onShowSnackbar = { _, _ ->
                    snackbarShown = true
                    true
                },
            )
        }

        sharedFlow.emit(ReauthenticationNavigationEvent.Reauthenticated)
        composeTestRule.awaitIdle()

        assertTrue(reauthenticated)
        assertFalse(snackbarShown)
    }

    @Test
    fun `Given HandleReauthenticationNavigationEvents when viewModel emits Error then show its message in a snackbar`() = runTest {
        val sharedFlow = TestSharedFlow<ReauthenticationNavigationEvent>()
        val viewModel = mockk<ReauthenticationViewModel> {
            every { navigationEventsFlow } returns sharedFlow
        }
        var reauthenticated = false
        var snackbarMessage: String? = null

        composeTestRule.setContent {
            HandleReauthenticationNavigationEvents(
                viewModel = viewModel,
                onReauthenticated = { reauthenticated = true },
                onShowSnackbar = { message, _ ->
                    snackbarMessage = message
                    true
                },
            )
        }

        sharedFlow.emit(ReauthenticationNavigationEvent.Error(commonR.string.reauthentication_different_user))
        composeTestRule.awaitIdle()

        assertEquals(
            composeTestRule.activity.getString(commonR.string.reauthentication_different_user),
            snackbarMessage,
        )
        assertFalse(reauthenticated)
    }
}
