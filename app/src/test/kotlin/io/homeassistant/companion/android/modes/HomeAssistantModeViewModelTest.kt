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
import kotlinx.coroutines.awaitCancellation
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
    fun `Given Android added the mode when reading it fails then the switch still allows removal`() = runTest {
        viewModel.onForegroundUnlocked()
        coEvery { modeManager.getState() } returns null

        assertNull(viewModel.onToggle(add = true))
        assertEquals(ADDED, viewModel.uiState.value)
        viewModel.onForegroundUnlocked()
        assertEquals(ADDED, viewModel.uiState.value)

        assertNull(viewModel.onToggle(add = false))
        coVerify(exactly = 1) { modeManager.remove() }
        assertEquals(NOT_ADDED, viewModel.uiState.value)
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
    fun `Given a pending change that Android is making when settings leave the foreground then it is finished and not made again`() = runTest {
        requestAccess()
        hasAccess = true
        val adding = CompletableDeferred<Unit>()
        val addResult = CompletableDeferred<Boolean>()
        coEvery { modeManager.add() } coAnswers {
            adding.complete(Unit)
            addResult.await().also { added = it }
        }

        val firstResume = launch { viewModel.onForegroundUnlocked() }
        adding.await()
        assertEquals(NO_ACCESS.copy(updating = true), viewModel.uiState.value)
        firstResume.cancel()
        addResult.complete(true)
        firstResume.join()
        assertEquals(ADDED, viewModel.uiState.value)

        // The user removes the mode in Android before coming back
        added = false
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 1) { modeManager.add() }
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given a pending change not started yet when settings leave the foreground then it is made on return`() = runTest {
        requestAccess()
        hasAccess = true
        val checking = CompletableDeferred<Unit>()
        coEvery { modeManager.hasAccess() } coAnswers {
            checking.complete(Unit)
            awaitCancellation()
        } andThenAnswer { hasAccess }

        val firstResume = launch { viewModel.onForegroundUnlocked() }
        checking.await()
        firstResume.cancelAndJoin()
        coVerify(exactly = 0) { modeManager.add() }
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 1) { modeManager.add() }
        assertEquals(ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given Android rejected the change when the switch is toggled then the state stays off and an error is shown`() = runTest {
        coEvery { modeManager.add() } returns false
        viewModel.onForegroundUnlocked()

        assertEquals(Action.ShowMessage(commonR.string.home_assistant_mode_add_failed), viewModel.onToggle(add = true))
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given the mode removed in Android meanwhile when the switch is turned off then no error is shown`() = runTest {
        added = true
        viewModel.onForegroundUnlocked()
        coEvery { modeManager.remove() } answers { false.also { added = false } }

        assertNull(viewModel.onToggle(add = false))
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given the mode removed in Android right after it was added when the switch is turned on then an error is shown`() = runTest {
        viewModel.onForegroundUnlocked()
        coEvery { modeManager.add() } returns true

        assertEquals(Action.ShowMessage(commonR.string.home_assistant_mode_add_failed), viewModel.onToggle(add = true))
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given the access lost meanwhile when the switch is turned off then an error is shown`() = runTest {
        added = true
        viewModel.onForegroundUnlocked()
        coEvery { modeManager.remove() } answers { false.also { hasAccess = false } }

        assertEquals(
            Action.ShowMessage(commonR.string.home_assistant_mode_remove_failed),
            viewModel.onToggle(add = false),
        )
        assertEquals(NO_ACCESS, viewModel.uiState.value)
    }

    @Test
    fun `Given the access lost right after the mode was removed when the switch is turned off then no error is shown`() = runTest {
        added = true
        viewModel.onForegroundUnlocked()
        coEvery { modeManager.remove() } answers { true.also { hasAccess = false } }

        assertNull(viewModel.onToggle(add = false))
        assertEquals(NO_ACCESS, viewModel.uiState.value)
    }

    @Test
    fun `Given a device without Modes when the screen is opened anyway then Android is not asked and nothing is shown`() = runTest {
        every { modeManager.isSupported() } returns false
        val unsupported = HomeAssistantModeViewModel(modeManager, SavedStateHandle())

        assertNull(unsupported.onForegroundUnlocked())
        assertNull(unsupported.onToggle(add = true))

        assertEquals(UiState.Loading, unsupported.uiState.value)
        coVerify(exactly = 0) { modeManager.getState() }
        coVerify(exactly = 0) { modeManager.add() }
    }

    @Test
    fun `Given Android rejects a change that waited for access when the settings come back then an error is shown`() = runTest {
        requestAccess()
        hasAccess = true
        coEvery { modeManager.add() } returns false

        assertEquals(
            Action.ShowMessage(commonR.string.home_assistant_mode_add_failed),
            viewModel.onForegroundUnlocked(),
        )
        assertEquals(NOT_ADDED, viewModel.uiState.value)
    }

    @Test
    fun `Given a return without access cut short when the access is granted later then the discarded change is not made`() = runTest {
        requestAccess()
        val reading = CompletableDeferred<Unit>()
        coEvery { modeManager.getState() } coAnswers {
            reading.complete(Unit)
            awaitCancellation()
        } andThenAnswer { HomeAssistantModeManager.State(added = added, enabled = added, active = false) }

        val firstReturn = launch { viewModel.onForegroundUnlocked() }
        reading.await()
        firstReturn.cancelAndJoin()
        hasAccess = true
        viewModel.onForegroundUnlocked()

        coVerify(exactly = 0) { modeManager.add() }
    }

    @Test
    fun `Given Android kept the mode when the switch is turned off then the state stays on and an error is shown`() = runTest {
        added = true
        coEvery { modeManager.remove() } returns false
        viewModel.onForegroundUnlocked()

        assertEquals(
            Action.ShowMessage(commonR.string.home_assistant_mode_remove_failed),
            viewModel.onToggle(add = false),
        )
        assertEquals(ADDED, viewModel.uiState.value)
    }

    private suspend fun requestAccess() {
        hasAccess = false
        viewModel.onForegroundUnlocked()
        assertEquals(Action.RequestAccess, viewModel.onToggle(add = true))
    }
}
