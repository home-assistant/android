package io.homeassistant.companion.android.calendar

import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

private const val SELECTED_SERVER_ID = 2

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class CalendarAppLockViewModelTest {

    private val appLockStateManager: AppLockStateManager = mockk(relaxed = true)

    @BeforeEach
    fun setUp() {
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
    }

    @Test
    fun `Given a new screen, when the lock is not checked yet, then the content stays hidden`() {
        val viewModel = CalendarAppLockViewModel(appLockStateManager)

        assertEquals(CalendarLockState.Checking, viewModel.lockState.value)
    }

    @Test
    fun `Given no server is locked, when checking the lock, then the content is shown`() = runTest {
        val viewModel = CalendarAppLockViewModel(appLockStateManager)

        viewModel.onServerSelected(SELECTED_SERVER_ID)
        advanceUntilIdle()

        assertEquals(CalendarLockState.Unlocked, viewModel.lockState.value)
        assertFalse(viewModel.isAppLockEnabled.value)
    }

    @Test
    fun `Given the active server is locked, when checking the lock, then authentication is needed`() = runTest {
        coEvery { appLockStateManager.isAppLocked(null) } returns true
        coEvery { appLockStateManager.isAppLockEnabled(null) } returns true
        val viewModel = CalendarAppLockViewModel(appLockStateManager)

        viewModel.refreshLockState()
        advanceUntilIdle()

        assertEquals(CalendarLockState.Locked, viewModel.lockState.value)
        assertTrue(viewModel.isAppLockEnabled.value)
    }

    @Test
    fun `Given the content is shown, when switching to a locked server, then authentication is needed`() = runTest {
        coEvery { appLockStateManager.isAppLocked(SELECTED_SERVER_ID) } returns true
        val viewModel = CalendarAppLockViewModel(appLockStateManager)
        viewModel.refreshLockState()
        advanceUntilIdle()
        assertEquals(CalendarLockState.Unlocked, viewModel.lockState.value)

        viewModel.onServerSelected(SELECTED_SERVER_ID)
        advanceUntilIdle()

        assertEquals(CalendarLockState.Locked, viewModel.lockState.value)
    }

    @Test
    fun `Given a locked screen, when the user authenticates, then both servers are active and the content is shown`() = runTest {
        coEvery { appLockStateManager.isAppLocked(SELECTED_SERVER_ID) } returns true
        val viewModel = CalendarAppLockViewModel(appLockStateManager)
        viewModel.onServerSelected(SELECTED_SERVER_ID)
        advanceUntilIdle()

        viewModel.onAuthenticated()
        advanceUntilIdle()

        assertEquals(CalendarLockState.Unlocked, viewModel.lockState.value)
        coVerify { appLockStateManager.setAppActive(serverId = null, active = true) }
        coVerify { appLockStateManager.setAppActive(serverId = SELECTED_SERVER_ID, active = true) }
    }

    @Test
    fun `Given the screen leaves the foreground, when pausing, then both servers are inactive`() = runTest {
        val viewModel = CalendarAppLockViewModel(appLockStateManager)
        viewModel.onServerSelected(SELECTED_SERVER_ID)

        viewModel.onAppPaused()
        advanceUntilIdle()

        coVerify { appLockStateManager.setAppActive(serverId = null, active = false) }
        coVerify { appLockStateManager.setAppActive(serverId = SELECTED_SERVER_ID, active = false) }
    }
}
