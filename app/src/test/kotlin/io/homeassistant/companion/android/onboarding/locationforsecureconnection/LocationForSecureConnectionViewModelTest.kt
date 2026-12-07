package io.homeassistant.companion.android.onboarding.locationforsecureconnection

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.ServerUpdater
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class LocationForSecureConnectionViewModelTest {

    private val serverId = 42
    private val serverManager: ServerManager = mockk(relaxUnitFun = true)
    private fun createServer(allowInsecureConnection: Boolean? = null) = Server(
        id = serverId,
        _name = "Test Server",
        connection = ServerConnectionInfo(
            externalUrl = "https://example.com",
            allowInsecureConnection = allowInsecureConnection,
        ),
        session = ServerSessionInfo(),
        user = ServerUserInfo(),
    )

    fun createViewModel(): LocationForSecureConnectionViewModel {
        return LocationForSecureConnectionViewModel(
            serverId = serverId,
            serverManager = serverManager,
        )
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given allow insecure value when allowInsecureConnection is invoked then server is updated accordingly`(
        allow: Boolean,
    ) = runTest {
        val viewModel = createViewModel()

        viewModel.allowInsecureConnection(allow)

        val update = slot<ServerUpdater.() -> Unit>()
        coVerify { serverManager.updateServer(serverId, capture(update)) }
        assertEquals(allow, ServerUpdater(createServer()).apply(update.captured).connection.allowInsecureConnection)
    }

    @Test
    fun `Given server updated after creation When allowInsecureConnection is invoked Then the stored server is updated`() = runTest {
        val createdServer = createServer()
        val storedServer = createdServer.copy(
            connection = createdServer.connection.copy(internalUrl = "http://homeassistant.local:8123"),
        )
        coEvery { serverManager.getServer(serverId) } returnsMany listOf(createdServer, storedServer)

        val viewModel = createViewModel()
        viewModel.allowInsecureConnection.test {
            awaitItem()
            awaitComplete()
        }

        viewModel.allowInsecureConnection(false)

        val update = slot<ServerUpdater.() -> Unit>()
        coVerify { serverManager.updateServer(serverId, capture(update)) }
        val updater = ServerUpdater(storedServer).apply(update.captured)
        assertEquals(storedServer.connection.internalUrl, updater.connection.internalUrl)
        assertEquals(false, updater.connection.allowInsecureConnection)
    }

    @Test
    fun `Given server update throws exception When allowInsecureConnection is called Then exception is caught`() = runTest {
        coEvery { serverManager.updateServer(serverId, any()) } throws RuntimeException("Test repository exception")

        val viewModel = createViewModel()

        viewModel.allowInsecureConnection(true)

        coVerify { serverManager.updateServer(serverId, any()) }
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given server returns value When allowInsecureConnection is collected Then emits the value`(
        allowInsecure: Boolean,
    ) = runTest {
        val server = createServer(allowInsecureConnection = allowInsecure)
        coEvery { serverManager.getServer(serverId) } returns server

        val viewModel = createViewModel()

        viewModel.allowInsecureConnection.test {
            assertEquals(allowInsecure, awaitItem())
            awaitComplete()
        }

        coVerify {
            serverManager.getServer(serverId)
        }
    }

    @Test
    fun `Given server updated after creation When allowInsecureConnection is collected again Then emits the stored value`() = runTest {
        coEvery { serverManager.getServer(serverId) } returnsMany listOf(
            createServer(allowInsecureConnection = null),
            createServer(allowInsecureConnection = false),
        )

        val viewModel = createViewModel()

        viewModel.allowInsecureConnection.test {
            assertNull(awaitItem())
            awaitComplete()
        }
        viewModel.allowInsecureConnection.test {
            assertEquals(false, awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `Given server throws exception When allowInsecureConnection is collected Then emits null`() = runTest {
        val exception = RuntimeException("Failed to get allow insecure connection")
        coEvery { serverManager.getServer(serverId) } throws exception

        val viewModel = createViewModel()

        viewModel.allowInsecureConnection.test {
            assertNull(awaitItem())
            awaitComplete()
        }

        coVerify {
            serverManager.getServer(serverId)
        }
    }
}
