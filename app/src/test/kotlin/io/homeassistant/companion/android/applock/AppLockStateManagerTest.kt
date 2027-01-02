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
        fun `Given a server setting changes then the flow re-emits the new value`() = runTest {
            val settingFlow = MutableStateFlow(false)
            every { serverManager.serversFlow } returns flowOf(listOf(server(1)))
            every { authenticationRepository.lockEnabledRawFlow() } returns settingFlow

            manager.isAppLockEnabledFlow().test {
                assertFalse(awaitItem())

                settingFlow.value = true

                assertTrue(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given app lock only on a server that is not active then the flow emits true`() = runTest {
            every { serverManager.serversFlow } returns flowOf(listOf(server(1), server(2)))
            givenAppLockOnlyOnSecondServer()

            manager.isAppLockEnabledFlow().test {
                assertTrue(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given the only server with app lock is removed then the flow emits false`() = runTest {
            val servers = MutableStateFlow(listOf(server(1), server(2)))
            every { serverManager.serversFlow } returns servers
            givenAppLockOnlyOnSecondServer()

            manager.isAppLockEnabledFlow().test {
                assertTrue(awaitItem())

                servers.value = listOf(server(1))

                assertFalse(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a server removed during its lookup then the flow still observes the others`() = runTest {
            every { serverManager.serversFlow } returns flowOf(listOf(server(1), server(2)))
            every { authenticationRepository.lockEnabledRawFlow() } returns flowOf(true)
            coEvery { serverManager.authenticationRepository(2) } throws IllegalStateException("No server for ID (2)")

            manager.isAppLockEnabledFlow().test {
                assertTrue(awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given no server then the flow emits false`() = runTest {
            every { serverManager.serversFlow } returns flowOf(emptyList())

            manager.isAppLockEnabledFlow().test {
                assertFalse(awaitItem())
                awaitComplete()
            }
        }

        private fun server(serverId: Int): Server = mockk(relaxed = true) { every { id } returns serverId }

        private fun givenAppLockOnlyOnSecondServer() {
            every { authenticationRepository.lockEnabledRawFlow() } returns flowOf(false)
            coEvery { serverManager.authenticationRepository(2) } returns mockk {
                every { lockEnabledRawFlow() } returns flowOf(true)
            }
        }
    }
}
