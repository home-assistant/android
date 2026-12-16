package io.homeassistant.companion.android.applock

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.authentication.AppLockChanges
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

class AppLockStateManagerTest {

    private val serverManager: ServerManager = mockk()
    private val integrationRepository: IntegrationRepository = mockk()
    private val authenticationRepository: AuthenticationRepository = mockk()
    private lateinit var manager: AppLockStateManager

    @BeforeEach
    fun setup() {
        coEvery { serverManager.getServer(any<Int>()) } returns mockk<Server>(relaxed = true) {
            every { id } returns 1
        }
        coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        coEvery { serverManager.authenticationRepository(any()) } returns authenticationRepository
        manager = AppLockStateManager(serverManager, AppLockChanges())
    }

    @Nested
    inner class SetAppActive {

        private val owner = AppLockStateManager.Owner()

        @Test
        fun `Given two windows when one leaves then the other keeps the session open`() = runTest {
            coJustRun { integrationRepository.setAppActive(any()) }
            val second = AppLockStateManager.Owner()
            manager.setSessions(owner, setOf(1))
            manager.setSessions(second, setOf(1))
            manager.setSessions(owner, emptySet())
            manager.setSessions(owner, emptySet())

            coVerify(exactly = 1) { integrationRepository.setAppActive(true) }
            coVerify(exactly = 0) { integrationRepository.setAppActive(false) }
            manager.setSessions(second, emptySet())
            coVerify(exactly = 1) { integrationRepository.setAppActive(false) }
        }

        @Test
        fun `Given Settings already open when Launch stops late then the shared server stays active`() = runTest {
            coJustRun { integrationRepository.setAppActive(any()) }
            val settings = AppLockStateManager.Owner()
            manager.setActiveServerSession(owner, true)
            manager.setSessions(settings, setOf(1))
            manager.setActiveServerSession(owner, false)

            coVerify { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) }
            coVerify(exactly = 0) { integrationRepository.setAppActive(false) }
            manager.setSessions(settings, emptySet())
            coVerify(exactly = 1) { integrationRepository.setAppActive(false) }
        }

        @Test
        fun `Given a missing server when setting app active then does not call integration repository`() = runTest {
            coEvery { serverManager.getServer(any<Int>()) } returns null
            manager.setSessions(owner, setOf(99))
            coVerify(exactly = 0) { integrationRepository.setAppActive(any()) }
        }

        @Test
        fun `Given an invalid server when setting app active then handles exception gracefully`() = runTest {
            coEvery { serverManager.integrationRepository(any()) } throws IllegalArgumentException("test")
            manager.setSessions(owner, setOf(1))
        }
    }

    @Nested
    inner class IsAppLocked {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given a valid server when checking app lock then returns lock state`(
            locked: Boolean,
        ) = runTest {
            coEvery { integrationRepository.isAppLocked() } returns locked

            val result = manager.isAppLocked(serverId = 1)

            if (locked) assertTrue(result) else assertFalse(result)
        }

        @Test
        fun `Given a null server ID when checking app lock then uses SERVER_ID_ACTIVE`() = runTest {
            coEvery { integrationRepository.isAppLocked() } returns true

            manager.isAppLocked(serverId = null)

            coVerify { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) }
        }

        @Test
        fun `Given a missing server when checking app lock then returns false`() = runTest {
            coEvery { serverManager.getServer(any<Int>()) } returns null

            val result = manager.isAppLocked(serverId = 99)

            assertFalse(result)
        }

        @Test
        fun `Given an invalid server when checking app lock then returns false`() = runTest {
            coEvery { serverManager.integrationRepository(any()) } throws IllegalStateException("test")

            val result = manager.isAppLocked(serverId = 1)

            assertFalse(result)
        }
    }

    @Nested
    inner class IsAppLockEnabled {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given a valid server when checking app lock setting then returns stored setting`(
            enabled: Boolean,
        ) = runTest {
            coEvery { authenticationRepository.isLockEnabledRaw() } returns enabled

            assertEquals(enabled, manager.isAppLockEnabled(serverId = 1))
        }

        @Test
        fun `Given no server when checking app lock setting then returns false`() = runTest {
            coEvery { serverManager.getServer(any<Int>()) } returns null

            assertFalse(manager.isAppLockEnabled(serverId = 99))
        }
    }

    @Nested
    inner class IsAppLockEnabledFlow {

        @Test
        fun `Given the visible server was removed when selection changes then observation continues`() = runTest {
            val activeId = MutableStateFlow<Int?>(1)
            val remaining = MutableStateFlow(true)
            every { serverManager.activeServerIdFlow } returns activeId
            every { authenticationRepository.lockEnabledRawFlow() } returns remaining

            manager.settingsLockFlow(1).test {
                assertTrue(awaitItem().activeEnabled)
                coEvery { serverManager.authenticationRepository(1) } throws IllegalStateException("No server for ID (1)")
                activeId.value = 2
                assertEquals(SettingsLock(2, 1, activeEnabled = true, visibleEnabled = false), awaitItem())
                remaining.value = false
                assertFalse(awaitItem().enabled)
            }
        }

        @Test
        fun `Given two servers when either preference or the active server changes then settings follow both`() = runTest {
            val activeId = MutableStateFlow<Int?>(1)
            val active = MutableStateFlow(false)
            val visible = MutableStateFlow(false)
            val secondary = mockk<AuthenticationRepository> { every { lockEnabledRawFlow() } returns visible }
            every { serverManager.activeServerIdFlow } returns activeId
            every { authenticationRepository.lockEnabledRawFlow() } returns active
            coEvery { serverManager.authenticationRepository(2) } returns secondary

            manager.settingsLockFlow(2).test {
                assertFalse(awaitItem().enabled)
                visible.value = true
                assertTrue(awaitItem().enabled)
                active.value = true
                assertTrue(awaitItem().enabled)
                visible.value = false
                assertTrue(awaitItem().enabled)
                activeId.value = 2
                val changed = awaitItem()
                assertEquals(setOf(2), changed.serverIds)
                assertFalse(changed.enabled)
            }
        }

        @Test
        fun `Given the active server setting changes then the flow re-emits the new value`() = runTest {
            val settingFlow = MutableStateFlow(false)
            every { serverManager.activeServerIdFlow } returns flowOf(1)
            every { authenticationRepository.lockEnabledRawFlow() } returns settingFlow

            manager.isAppLockEnabledFlow().test {
                assertFalse(awaitItem())

                settingFlow.value = true

                assertTrue(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given no active server then the flow emits false`() = runTest {
            every { serverManager.activeServerIdFlow } returns flowOf(null)
            coEvery { serverManager.getServer(any<Int>()) } returns null

            manager.isAppLockEnabledFlow().test {
                assertFalse(awaitItem())
                awaitComplete()
            }
        }
    }
}
