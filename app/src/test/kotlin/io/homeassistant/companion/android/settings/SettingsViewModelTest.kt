package io.homeassistant.companion.android.settings

import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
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

    private val appLockEnabledFlow = MutableStateFlow(false)
    private val secondaryLockEnabledFlow = MutableStateFlow(false)
    private val appLockStateManager: AppLockStateManager = mockk {
        every { isAppLockEnabledFlow(any()) } returns secondaryLockEnabledFlow
        every { isAppLockEnabledFlow(null) } returns appLockEnabledFlow
    }
    private lateinit var viewModel: SettingsViewModel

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

    @Test
    fun `Given a new ViewModel then settings start covered and protected from Recents`() {
        viewModel = SettingsViewModel(appLockStateManager)

        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
        assertTrue(viewModel.isAppLockEnabled.value)
    }

    @Test
    fun `Given app lock disabled when refreshing without focus then settings unlock and pause stays unlocked`() = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { false })

        assertFalse(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        viewModel.onAppPaused()
        advanceUntilIdle()

        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        coVerify { appLockStateManager.setAppActive(ServerManager.SERVER_ID_ACTIVE, false) }
    }

    @Test
    fun `Given app lock enabled when refreshing then focus is required to unlock and pause re-covers`() = runTest {
        appLockEnabledFlow.value = true
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns true
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { false })
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
        coVerify(exactly = 0) { appLockStateManager.setAppActive(any(), true) }

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        coVerify { appLockStateManager.setAppActive(ServerManager.SERVER_ID_ACTIVE, true) }

        viewModel.onAppPaused()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
        coVerify { appLockStateManager.setAppActive(ServerManager.SERVER_ID_ACTIVE, false) }
    }

    @Test
    fun `Given a visible server with app lock on when refreshing then both servers are checked and updated`() = runTest {
        secondaryLockEnabledFlow.value = true
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns true
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } returns false
        coEvery { appLockStateManager.isAppLocked(2) } returns true
        viewModel = SettingsViewModel(appLockStateManager)

        assertTrue(viewModel.updateVisibleServer(2))
        assertFalse(viewModel.updateVisibleServer(2))

        viewModel.refreshAppLockState(canActivate = { true })

        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)

        viewModel.onAuthenticated()
        advanceUntilIdle()

        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        coVerify { appLockStateManager.setAppActive(2, true) }
        coVerify { appLockStateManager.setAppActive(ServerManager.SERVER_ID_ACTIVE, true) }
    }

    @Test
    fun `Given a pending setAppActive write when reading isAppLocked then the read waits for the write`() = runTest {
        val firstWrite = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        coEvery { appLockStateManager.setAppActive(any(), false) } coAnswers {
            firstWrite.await()
            events += "write-false"
        }
        coEvery { appLockStateManager.isAppLocked(any()) } answers {
            events += "read-lock"
            true
        }
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.setAppActive(serverId = 1, active = false)
        val readJob = launch { assertTrue(viewModel.isAppLocked(1)) }
        advanceUntilIdle()
        assertTrue(events.isEmpty())

        firstWrite.complete(Unit)
        advanceUntilIdle()
        readJob.join()

        assertEquals(listOf("write-false", "read-lock"), events)
    }

    @Test
    fun `Given visible server unlocked and active server locked when refreshing then settings are locked`() = runTest {
        appLockEnabledFlow.value = true
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } returns true
        coEvery { appLockStateManager.isAppLocked(2) } returns false
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } returns true
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)

        viewModel.refreshAppLockState(canActivate = { true })

        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)
    }

    @Test
    fun `Given a delayed secondary server activation when leaving server settings then deactivation runs last`() = runTest {
        val activation = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()
        coEvery { appLockStateManager.setAppActive(2, true) } coAnswers {
            activation.await()
            events += "activate-2"
        }
        coEvery { appLockStateManager.setAppActive(2, false) } answers {
            events += "deactivate-2"
        }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)
        viewModel.setAppActive(serverId = 2, active = true)

        var departed: Int? = null
        assertTrue(viewModel.updateVisibleServer(null) { departed = it })
        assertEquals(2, departed)
        viewModel.deactivateIfNotActive(2) { true }
        advanceUntilIdle()
        assertTrue(events.isEmpty())

        activation.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf("activate-2", "deactivate-2"), events)

        // Active server departure must not deactivate the active server
        viewModel.updateVisibleServer(1)
        viewModel.deactivateIfNotActive(1) { false }
        advanceUntilIdle()
        coVerify(exactly = 0) { appLockStateManager.setAppActive(1, false) }
    }

    @Test
    fun `Given app lock disabled when enabled in background while paused then settings are covered before return`() = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        viewModel.onAppPaused()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        appLockEnabledFlow.value = true
        advanceUntilIdle()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
    }

    @Test
    fun `Given secondary server lock enabled while active read suspends then stale false result does not unlock`() = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        viewModel.onAppPaused()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        // Secondary server read returns stale false, then active server read suspends
        val activeEnabledRead = CompletableDeferred<Boolean>()
        var secondaryEnabled = false
        coEvery { appLockStateManager.isAppLockEnabled(2) } answers { secondaryEnabled }
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } coAnswers {
            activeEnabledRead.await()
        }
        coEvery { appLockStateManager.isAppLocked(2) } returns true
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } returns false

        val refreshJob = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()

        // Remote command enables secondary server while active read is still in flight
        secondaryEnabled = true
        secondaryLockEnabledFlow.value = true
        advanceUntilIdle()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        // Completing the stale active read must re-check rather than unlocking
        activeEnabledRead.complete(false)
        refreshJob.join()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)
    }

    @Test
    fun `Given return enablement read suspended when active server lock enables late then stale read re-checks`() = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        viewModel.onAppPaused()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        val firstEnabledRead = CompletableDeferred<Boolean>()
        var calls = 0
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } coAnswers {
            if (calls++ == 0) firstEnabledRead.await() else true
        }
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } returns true

        val refreshJob = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()

        appLockEnabledFlow.value = true
        advanceUntilIdle()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        firstEnabledRead.complete(false)
        refreshJob.join()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)
    }

    @Test
    fun `Given lock disabled while lock check suspends then stale locked result does not lock settings`() = runTest {
        appLockEnabledFlow.value = true
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        var enabled = true
        var lockCalls = 0
        val lockRead = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } answers { enabled }
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } coAnswers {
            if (lockCalls++ == 0) lockRead.await() else enabled
        }
        viewModel = SettingsViewModel(appLockStateManager)

        val refreshJob = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()

        enabled = false
        appLockEnabledFlow.value = false
        advanceUntilIdle()

        lockRead.complete(true)
        refreshJob.join()
        assertFalse(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
    }

    @Test
    fun `Given remote lock queued behind a stale false enablement read then authoritative lock check prevents activation`() = runTest {
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        viewModel.onAppPaused()
        advanceUntilIdle()

        val staleEnabledRead = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLockEnabled(ServerManager.SERVER_ID_ACTIVE) } coAnswers {
            staleEnabledRead.await()
        }
        val refreshJob = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()

        // Remote command writes lock=true and queues the flow update; stale read completes before collector runs
        coEvery { appLockStateManager.isAppLocked(ServerManager.SERVER_ID_ACTIVE) } returns true
        appLockEnabledFlow.value = true
        staleEnabledRead.complete(false)
        refreshJob.join()

        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)
        coVerify(exactly = 1) { appLockStateManager.setAppActive(ServerManager.SERVER_ID_ACTIVE, true) }
    }

    @Test
    fun `Given app lock enabled when refreshing without pausing then unlocked covers during check and locked stays locked`() = runTest {
        appLockEnabledFlow.value = true
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns true
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        val firstLockRead = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { firstLockRead.await() }
        val firstRefresh = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        firstLockRead.complete(true)
        firstRefresh.join()
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)

        val secondLockRead = CompletableDeferred<Boolean>()
        coEvery { appLockStateManager.isAppLocked(any()) } coAnswers { secondLockRead.await() }
        val secondRefresh = launch { viewModel.refreshAppLockState(canActivate = { true }) }
        advanceUntilIdle()
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)

        secondRefresh.cancel()
    }

    @Test
    fun `Given app lock disabled while resumed then protection clears only once both servers are disabled`() = runTest {
        appLockEnabledFlow.value = true
        secondaryLockEnabledFlow.value = true
        coJustRun { appLockStateManager.setAppActive(any(), any()) }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns true
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)

        viewModel.refreshAppLockState(canActivate = { true })
        advanceUntilIdle()
        assertTrue(viewModel.isAppLockEnabled.value)
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)

        secondaryLockEnabledFlow.value = false
        advanceUntilIdle()
        assertTrue(viewModel.isAppLockEnabled.value)

        appLockEnabledFlow.value = false
        advanceUntilIdle()
        assertFalse(viewModel.isAppLockEnabled.value)

        viewModel.onAppPaused()
        advanceUntilIdle()
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
    }
}
