package io.homeassistant.companion.android.modes

import androidx.lifecycle.SavedStateHandle
import app.cash.turbine.test
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.modes.HomeAssistantModeManager
import io.homeassistant.companion.android.modes.HomeAssistantModeViewModel.Action
import io.homeassistant.companion.android.modes.HomeAssistantModeViewModel.UiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

private val ADDED = UiState.Content(checked = true, summary = commonR.string.home_assistant_mode_summary)
private val NOT_ADDED = UiState.Content(checked = false, summary = commonR.string.home_assistant_mode_summary)
private val NO_ACCESS = UiState.Content(checked = false, summary = commonR.string.home_assistant_mode_summary_no_access)

class HomeAssistantModeViewModelTest {

    private var hasAccess = true
    private var added = false
    private val modeManager = mockk<HomeAssistantModeManager> {
        every { isSupported() } returns true
        coEvery { hasAccess() } answers { hasAccess }
        coEvery { getState() } answers {
            if (hasAccess) HomeAssistantModeManager.State(added = added, enabled = added, active = false) else null
        }
        coEvery { add() } answers { true.also { added = true } }
        coEvery { remove() } answers { true.also { added = false } }
    }

    private val savedStateHandle = SavedStateHandle()
    private val viewModel = HomeAssistantModeViewModel(modeManager, savedStateHandle)

    @Test
    fun `Given access when the mode is added and removed then the switch shows the resulting state`() = runTest {
        viewModel.uiState.test {
            assertEquals(UiState.Loading, awaitItem())
            viewModel.onForegroundUnlocked()
            assertEquals(NOT_ADDED, awaitItem())

            assertNull(viewModel.onToggle(add = true))
            assertEquals(ADDED, expectMostRecentItem())

            assertNull(viewModel.onToggle(add = false))
            assertEquals(NOT_ADDED, expectMostRecentItem())
        }
    }

    @Test
    fun `Given no access when the settings reopen with access then the pending change runs once`() = runTest {
        viewModel.uiState.test {
            assertEquals(UiState.Loading, awaitItem())
            requestAccess()
            assertEquals(NO_ACCESS, expectMostRecentItem())
            assertNull(viewModel.onToggle(add = true))
            coVerify(exactly = 0) { modeManager.add() }
            hasAccess = true

            val restored = HomeAssistantModeViewModel(modeManager, savedStateHandle)
            restored.onForegroundUnlocked()
            restored.onForegroundUnlocked()

            coVerify(exactly = 1) { modeManager.add() }
            assertEquals(ADDED, restored.uiState.value)
        }
    }

    @Test
    fun `Given access still missing when settings reopen then a later grant does not apply the discarded change`() = runTest {
        requestAccess()
        viewModel.onForegroundUnlocked()
        hasAccess = true
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 0) { modeManager.add() }
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given no system access screen when its launch fails then a later grant does not apply the discarded change`() = runTest {
        requestAccess()
        viewModel.onAccessScreenUnavailable()
        hasAccess = true
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 0) { modeManager.add() }
    }

    @Test
    fun `Given an unfinished pending change when settings leave the foreground then the change can be retried`() = runTest {
        requestAccess()
        hasAccess = true
        val adding = CompletableDeferred<Unit>()
        val addResult = CompletableDeferred<Boolean>()
        coEvery { modeManager.add() } coAnswers {
            adding.complete(Unit)
            addResult.await()
        } andThenAnswer { true.also { added = true } }

        val firstResume = launch { viewModel.onForegroundUnlocked() }
        adding.await()
        firstResume.cancelAndJoin()
        viewModel.onForegroundUnlocked()
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 2) { modeManager.add() }
        assertEquals(ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given Android rejected the change when the switch is toggled then the state stays off and an error is shown`() = runTest {
        coEvery { modeManager.add() } returns false
        viewModel.onForegroundUnlocked()

        assertEquals(Action.ShowMessage(commonR.string.home_assistant_mode_add_failed), viewModel.onToggle(add = true))
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    private suspend fun requestAccess() {
        hasAccess = false
        viewModel.onForegroundUnlocked()
        assertEquals(Action.RequestAccess, viewModel.onToggle(add = true))
    }
}
