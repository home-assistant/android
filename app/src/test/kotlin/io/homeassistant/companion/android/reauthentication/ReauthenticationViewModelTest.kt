package io.homeassistant.companion.android.reauthentication

import androidx.work.WorkManager
import androidx.work.WorkRequest
import app.cash.turbine.test
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SERVER_ID = 1
private const val URL = "https://home.example.com"
private const val AUTH_CODE = "auth-code"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class ReauthenticationViewModelTest {

    private val reauthenticateServer: ReauthenticateServerUseCase = mockk()
    private val workManager: WorkManager = mockk(relaxed = true)

    @Test
    fun `Given reauthentication succeeds when onAuthenticated then resyncs the registration, sends Reauthenticated and keeps loading`() = runTest {
        coEvery { reauthenticateServer(SERVER_ID, URL, AUTH_CODE) } returns ReauthenticationResult.Success
        val viewModel = ReauthenticationViewModel(SERVER_ID, reauthenticateServer, workManager)

        viewModel.navigationEventsFlow.test {
            viewModel.onAuthenticated(URL, AUTH_CODE)

            assertEquals(ReauthenticationNavigationEvent.Reauthenticated, awaitItem())
        }
        assertTrue(viewModel.isReauthenticatingFlow.value)
        verify(exactly = 1) { workManager.enqueue(any<WorkRequest>()) }
    }

    @Test
    fun `Given another user logged in when onAuthenticated then sends the different user error and stops loading`() = runTest {
        coEvery { reauthenticateServer(SERVER_ID, URL, AUTH_CODE) } returns ReauthenticationResult.DifferentUser
        val viewModel = ReauthenticationViewModel(SERVER_ID, reauthenticateServer, workManager)

        viewModel.navigationEventsFlow.test {
            viewModel.onAuthenticated(URL, AUTH_CODE)

            assertEquals(
                ReauthenticationNavigationEvent.Error(commonR.string.reauthentication_different_user),
                awaitItem(),
            )
        }
        assertFalse(viewModel.isReauthenticatingFlow.value)
    }

    @Test
    fun `Given reauthentication fails when onAuthenticated then sends the failure error and stops loading`() = runTest {
        coEvery { reauthenticateServer(SERVER_ID, URL, AUTH_CODE) } returns ReauthenticationResult.Failed
        val viewModel = ReauthenticationViewModel(SERVER_ID, reauthenticateServer, workManager)

        viewModel.navigationEventsFlow.test {
            viewModel.onAuthenticated(URL, AUTH_CODE)

            assertEquals(ReauthenticationNavigationEvent.Error(commonR.string.reauthentication_failed), awaitItem())
        }
        assertFalse(viewModel.isReauthenticatingFlow.value)
        verify(exactly = 0) { workManager.enqueue(any<WorkRequest>()) }
    }

    @Test
    fun `Given reauthentication in progress when onAuthenticated again then ignores the second code`() = runTest {
        val result = CompletableDeferred<ReauthenticationResult>()
        coEvery { reauthenticateServer(SERVER_ID, URL, any()) } coAnswers { result.await() }
        val viewModel = ReauthenticationViewModel(SERVER_ID, reauthenticateServer, workManager)

        viewModel.onAuthenticated(URL, AUTH_CODE)
        viewModel.onAuthenticated(URL, "second-code")
        advanceUntilIdle()

        assertTrue(viewModel.isReauthenticatingFlow.value)
        coVerify(exactly = 1) { reauthenticateServer(SERVER_ID, URL, any()) }
        result.complete(ReauthenticationResult.Success)
    }
}
