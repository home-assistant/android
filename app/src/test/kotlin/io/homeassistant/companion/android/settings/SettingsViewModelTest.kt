package io.homeassistant.companion.android.settings

import androidx.lifecycle.viewModelScope
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class SettingsViewModelTest {

    private val appLockStateManager: AppLockStateManager = mockk()
    private lateinit var viewModel: SettingsViewModel

    @Test
    fun `Given a delayed foreground write when settings pause then the next check observes the pause`() = runTest {
        val finishWrite = CompletableDeferred<Unit>()
        var active = false
        coEvery { appLockStateManager.setAppActive(1, any()) } coAnswers {
            val requested = secondArg<Boolean>()
            if (requested) finishWrite.await()
            active = requested
        }
        coEvery { appLockStateManager.isAppLocked(1) } answers { !active }
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.setAppActive(1, true)
        viewModel.setAppActive(1, false)
        val locked = async { viewModel.isAppLocked(1) }
        advanceUntilIdle()
        assertFalse(locked.isCompleted)
        finishWrite.complete(Unit)

        assertTrue(locked.await())
        assertFalse(active)
    }

    @Test
    fun `Given a write that marks the app inactive behind another when the settings close then both still end`() = runTest {
        val finishWrite = CompletableDeferred<Unit>()
        val written = mutableListOf<Boolean>()
        // Only the first write waits: without the order kept, the second would end first
        coEvery { appLockStateManager.setAppActive(1, any()) } coAnswers {
            if (secondArg()) finishWrite.await()
            written += secondArg<Boolean>()
        }
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.setAppActive(1, true)
        viewModel.setAppActive(1, false)
        advanceUntilIdle()
        viewModel.viewModelScope.cancel()
        finishWrite.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(true, false), written)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given setAppActive when invoked then delegates to manager in viewModelScope`(
        active: Boolean,
    ) = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.setAppActive(serverId = 1, active = active)
        advanceUntilIdle()

        coVerify { appLockStateManager.setAppActive(serverId = 1, active = active) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given isAppLocked when invoked then returns the manager's result`(
        locked: Boolean,
    ) = runTest {
        coEvery { appLockStateManager.isAppLocked(any()) } returns locked
        viewModel = SettingsViewModel(appLockStateManager)

        val result = viewModel.isAppLocked(serverId = 1)

        if (locked) assertTrue(result) else assertFalse(result)
        coVerify { appLockStateManager.isAppLocked(serverId = 1) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given isAppLockEnabled when invoked then returns the manager's result`(
        enabled: Boolean,
    ) = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns enabled
        viewModel = SettingsViewModel(appLockStateManager)

        val result = viewModel.isAppLockEnabled(serverId = 1)

        if (enabled) assertTrue(result) else assertFalse(result)
        coVerify { appLockStateManager.isAppLockEnabled(serverId = 1) }
    }
}
