package io.homeassistant.companion.android.settings

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import app.cash.turbine.test
import io.homeassistant.companion.android.applock.AppLockStateManager
import io.homeassistant.companion.android.applock.AppLockUiState
import io.homeassistant.companion.android.applock.SettingsLock
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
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

    private val appLockStateManager: AppLockStateManager = mockk {
        every { changes } returns AppLockChanges()
        coEvery { activeServerId() } returns 2
    }
    private lateinit var viewModel: SettingsViewModel

    @Test
    fun `Given a server lock enabled during selection when the old check returns then authentication is required`() = runTest {
        var revision = 0L
        val changes = mockk<AppLockChanges> {
            every { current } answers { revision }
            coEvery { awaitStable() } answers { revision }
        }
        every { appLockStateManager.changes } returns changes
        coEvery { appLockStateManager.isAppLocked(1) } answers {
            val locked = revision != 0L
            revision = 1L
            locked
        }
        viewModel = SettingsViewModel(appLockStateManager)

        assertTrue(viewModel.isAppLocked(1))
    }

    @Test
    fun `Given app lock off when opening a locked server then settings are covered before its check`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(1) } returns true
        coEvery { appLockStateManager.isAppLocked(1) } returns true
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)

        viewModel.appLockState.test {
            assertEquals(AppLockUiState.Unknown, awaitItem())
            viewModel.refreshAppLockState { true }
            assertEquals(AppLockUiState.Unlocked, awaitItem())
            assertFalse(viewModel.requiresAppLockProtection.value)

            assertTrue(viewModel.updateVisibleServer(1))
            assertEquals(AppLockUiState.Unknown, awaitItem())
            assertTrue(viewModel.requiresAppLockProtection.value)
            viewModel.refreshAppLockState { true }
            assertEquals(AppLockUiState.Locked, awaitItem())

            viewModel.onAuthenticated()
            assertEquals(AppLockUiState.Unlocked, awaitItem())
            viewModel.onAppPaused()
            assertEquals(AppLockUiState.Unknown, awaitItem())
        }
        advanceUntilIdle()
        coVerify { appLockStateManager.setSessions(any(), setOf(1, 2)) }
        coVerify { appLockStateManager.setSessions(any(), emptySet()) }
    }

    @Test
    fun `Given authenticated navigation and switch changes then Settings never hide the focused preference`() = runTest {
        var enabled = false
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(1) } answers { enabled }
        coEvery { appLockStateManager.isAppLocked(any()) } returns false
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.refreshAppLockState { true }
        viewModel.appLockState.test {
            assertEquals(AppLockUiState.Unlocked, awaitItem())
            viewModel.openServerSettings(1)
            // A focus callback can run before the fragment transaction.
            viewModel.refreshAppLockState { true }
            coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(2)) }
            viewModel.updateVisibleServer(1)
            viewModel.refreshAppLockState { true }
            viewModel.onLockEnabled(1)
            enabled = true
            viewModel.refreshAppLockState { true }
            assertTrue(viewModel.requiresAppLockProtection.value)
            enabled = false
            assertTrue(viewModel.onLockSettingsChanged(SettingsLock(2, 1, activeEnabled = false, visibleEnabled = false)))
            viewModel.refreshAppLockState { true }
            viewModel.updateVisibleServer(null)
            assertFalse(viewModel.requiresAppLockProtection.value)
            viewModel.refreshAppLockState { true }
            assertFalse(viewModel.requiresAppLockProtection.value)
            expectNoEvents()
        }
    }

    @Test
    fun `Given the active lock switch when its write races a refresh then the preference stays accessible`() = runTest {
        var version = 0L
        val changes = mockk<AppLockChanges> {
            every { current } answers { version }
            coEvery { awaitStable() } answers { version }
        }
        every { appLockStateManager.changes } returns changes
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns false
        coEvery { appLockStateManager.isAppLocked(2) } returns false
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)
        viewModel.refreshAppLockState { true }
        viewModel.appLockState.test {
            assertEquals(AppLockUiState.Unlocked, awaitItem())
            viewModel.onLockEnabled(2)
            coEvery { appLockStateManager.isAppLockEnabled(2) } coAnswers {
                version++
                false
            } andThen true
            viewModel.refreshAppLockState { true }
            assertTrue(viewModel.requiresAppLockProtection.value)
            expectNoEvents()
        }
    }

    @Test
    fun `Given an unrelated write during activation then the check retries without an observer event`() = runTest {
        val changes = mockk<AppLockChanges> {
            // The read is valid, but the revision changes just before the session can be acquired.
            coEvery { awaitStable() } returns 0L andThen 1L
            every { current } returns 0L andThen 1L
        }
        every { appLockStateManager.changes } returns changes
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns true
        coEvery { appLockStateManager.isAppLocked(2) } returns false
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.refreshAppLockState { true }
        assertEquals(AppLockUiState.Unlocked, viewModel.appLockState.value)
        coVerify(exactly = 2) { appLockStateManager.isAppLocked(2) }
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(2)) }
    }

    @Test
    fun `Given the check was invalidated during PIN entry then only the still visible server gets a session`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(1)
        viewModel.refreshAppLockState { true }
        viewModel.onAppPaused()
        every { appLockStateManager.changes } returns mockk { every { current } returns 1L }
        viewModel.invalidateStaleLock()
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)

        viewModel.onLockEnabled(3)
        viewModel.onLockEnabled(1)
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), match { 3 in it }) }
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(1)) }
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
    }

    @Test
    fun `Given a cleared window when no pause arrived then it releases its sessions`() = runTest {
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { SettingsViewModel(appLockStateManager) } }
        val window = ViewModelProvider.create(store, factory)[SettingsViewModel::class]
        window.openServerSettings(1)
        store.clear()
        advanceUntilIdle()
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), emptySet()) }
    }

    @Test
    fun `Given an unlocked server on screen when the active server is locked then settings stay covered`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(1) } returns false
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns true
        coEvery { appLockStateManager.isAppLocked(1) } returns false
        coEvery { appLockStateManager.isAppLocked(2) } returns true
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(1)

        viewModel.refreshAppLockState { true }

        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)
        assertTrue(viewModel.requiresAppLockProtection.value)
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), match { it.isNotEmpty() }) }
    }

    @Test
    fun `Given a locked window without focus when a check finds it unlocked with app lock still on then it no longer asks to unlock`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns true
        coEvery { appLockStateManager.isAppLocked(2) } returns true
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.refreshAppLockState { false }
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)

        coEvery { appLockStateManager.isAppLocked(2) } returns false
        viewModel.refreshAppLockState { false }

        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
    }

    @Test
    fun `Given a pending unlock when the server changes then a late success cannot open the old session`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(2) } returns true
        coEvery { appLockStateManager.isAppLocked(2) } returns true
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.refreshAppLockState { true }
        assertEquals(AppLockUiState.Locked, viewModel.appLockState.value)

        assertTrue(viewModel.onLockSettingsChanged(SettingsLock(3, null, activeEnabled = true, visibleEnabled = false)))
        assertFalse(viewModel.onAuthenticated())
        assertEquals(AppLockUiState.Unknown, viewModel.appLockState.value)
        coVerify(exactly = 0) { appLockStateManager.setSessions(any(), match { it.isNotEmpty() }) }
    }

    @Test
    fun `Given a switch during pause then only the two originally activated servers are paused`() = runTest {
        var activeId = 2
        coEvery { appLockStateManager.activeServerId() } answers { activeId }
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        val finish = CompletableDeferred<Unit>()
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        coEvery { appLockStateManager.setSessions(any(), emptySet()) } coAnswers { finish.await() }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(1)
        viewModel.refreshAppLockState { true }
        viewModel.onAppPaused()
        activeId = 1
        finish.complete(Unit)
        advanceUntilIdle()

        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), emptySet()) }
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(1, 2)) }
    }

    @Test
    fun `Given one server in both roles when the active server changes then pause closes the original session once`() = runTest {
        coEvery { appLockStateManager.isAppLockEnabled(any()) } returns false
        coJustRun { appLockStateManager.setSessions(any(), any()) }
        viewModel = SettingsViewModel(appLockStateManager)
        viewModel.updateVisibleServer(2)
        viewModel.refreshAppLockState { true }
        coEvery { appLockStateManager.activeServerId() } returns 3
        viewModel.onAppPaused()
        advanceUntilIdle()

        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), setOf(2)) }
        coVerify(exactly = 1) { appLockStateManager.setSessions(any(), emptySet()) }
    }

    @Test
    fun `Given activation pending when leaving server settings then the secondary session ends last`() = runTest {
        val servers = mockk<ServerManager>()
        val secondary = mockk<Server> { every { id } returns 1 }
        coEvery { servers.getServer() } returns mockk { every { id } returns 2 }
        val lookup = CompletableDeferred<Server>()
        coEvery { servers.getServer(1) } coAnswers { lookup.await() } coAndThen { secondary }
        val repository = mockk<IntegrationRepository>()
        coEvery { servers.integrationRepository(1) } returns repository
        val written = mutableListOf<Boolean>()
        coEvery { repository.setAppActive(any()) } answers { written += firstArg<Boolean>() }
        val manager = AppLockStateManager(servers, AppLockChanges())
        viewModel = SettingsViewModel(manager)

        viewModel.openServerSettings(1)
        viewModel.updateVisibleServer(1)
        viewModel.updateVisibleServer(null)
        advanceUntilIdle()
        assertTrue(written.isEmpty())
        lookup.complete(secondary)
        advanceUntilIdle()
        assertEquals(listOf(true, false), written)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given settings close during activation then another screen waits for the final pause`(pauseFirst: Boolean) = runTest {
        val servers = mockk<ServerManager>()
        val repository = mockk<IntegrationRepository>()
        coEvery { servers.getServer(any<Int>()) } returns mockk { every { id } returns 1 }
        coEvery { servers.integrationRepository(1) } returns repository
        val finishWrite = CompletableDeferred<Unit>()
        val written = mutableListOf<Boolean>()
        coEvery { repository.setAppActive(any()) } coAnswers {
            if (firstArg<Boolean>()) finishWrite.await()
            written += firstArg<Boolean>()
        }
        coEvery { repository.isAppLocked() } answers { written.lastOrNull() == false }
        val manager = AppLockStateManager(servers, AppLockChanges())
        val store = ViewModelStore()
        val factory = viewModelFactory { initializer { SettingsViewModel(manager) } }
        viewModel = ViewModelProvider.create(store, factory)[SettingsViewModel::class]
        viewModel.openServerSettings(1)
        if (pauseFirst) viewModel.onAppPaused()
        store.clear()
        val locked = async { manager.isAppLocked() }
        advanceUntilIdle()
        assertFalse(locked.isCompleted)
        finishWrite.complete(Unit)

        assertTrue(locked.await())
        assertEquals(listOf(true, false), written)
    }
}
