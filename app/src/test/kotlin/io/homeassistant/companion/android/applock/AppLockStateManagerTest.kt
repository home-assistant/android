package io.homeassistant.companion.android.applock

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.database.server.Server
import io.mockk.coEvery
import io.mockk.coJustRun
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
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
        manager = AppLockStateManager(serverManager)
    }

    @Nested
    inner class SetAppActive {

        @ParameterizedTest
        @ValueSource(booleans = [true, false])
        fun `Given a valid server when setting app active then calls integration repository`(
            active: Boolean,
        ) = runTest {
            coJustRun { integrationRepository.setAppActive(any()) }

            manager.setAppActive(serverId = 1, active = active)

            coVerify { integrationRepository.setAppActive(active) }
        }

        @Test
        fun `Given a null server ID when setting app active then uses SERVER_ID_ACTIVE`() = runTest {
            coJustRun { integrationRepository.setAppActive(any()) }

            manager.setAppActive(serverId = null, active = true)

            coVerify { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) }
            coVerify { integrationRepository.setAppActive(true) }
        }

        @Test
        fun `Given a missing server when setting app active then does not call integration repository`() = runTest {
            coEvery { serverManager.getServer(any<Int>()) } returns null

            manager.setAppActive(serverId = 99, active = true)

            coVerify(exactly = 0) { integrationRepository.setAppActive(any()) }
        }

        @Test
        fun `Given an invalid server when setting app active then handles exception gracefully`() = runTest {
            coEvery { serverManager.integrationRepository(any()) } throws IllegalArgumentException("test")

            manager.setAppActive(serverId = 1, active = true)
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
        fun `Given the active server setting changes then the flow re-emits the new value`() = runTest {
            val settingFlow = MutableStateFlow(false)
            every { serverManager.serversFlow } returns flowOf(listOf(mockk<Server>(relaxed = true) { every { id } returns 1 }))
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
            every { serverManager.serversFlow } returns flowOf(emptyList())
            coEvery { serverManager.getServer(any<Int>()) } returns null

            manager.isAppLockEnabledFlow().test {
                assertFalse(awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given a specific server ID when observing app lock setting then emits that server's changes`() = runTest {
            val serverTwo = mockk<Server>(relaxed = true) { every { id } returns 2 }
            val serversFlow = MutableStateFlow(listOf(serverTwo))
            val settingFlow = MutableStateFlow(false)
            every { serverManager.serversFlow } returns serversFlow
            coEvery { serverManager.getServer(2) } answers { serversFlow.value.firstOrNull { it.id == 2 } }
            every { authenticationRepository.lockEnabledRawFlow() } returns settingFlow

            manager.isAppLockEnabledFlow(serverId = 2).test {
                assertFalse(awaitItem())

                settingFlow.value = true
                assertTrue(awaitItem())

                serversFlow.value = emptyList()
                assertFalse(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given repository lookup fails with IllegalStateException then the flow emits false`() = runTest {
            every { serverManager.serversFlow } returns flowOf(listOf(mockk<Server>(relaxed = true) { every { id } returns 1 }))
            coEvery { serverManager.authenticationRepository(1) } throws IllegalStateException("removed")

            manager.isAppLockEnabledFlow(serverId = 1).test {
                assertFalse(awaitItem())
                awaitComplete()
            }
        }

        @Test
        fun `Given repository lookup is cancelled then cancellation does not emit a synthetic false`() = runTest {
            every { serverManager.serversFlow } returns flowOf(listOf(mockk<Server>(relaxed = true) { every { id } returns 1 }))
            coEvery { serverManager.authenticationRepository(1) } throws CancellationException("cancelled")

            manager.isAppLockEnabledFlow(serverId = 1).test {
                awaitComplete()
            }
        }
    }
}
