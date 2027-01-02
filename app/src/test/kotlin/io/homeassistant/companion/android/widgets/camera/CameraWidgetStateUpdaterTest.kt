package io.homeassistant.companion.android.widgets.camera

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.integration.Entity
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.database.widget.CameraWidgetDao
import io.homeassistant.companion.android.database.widget.CameraWidgetEntity
import io.homeassistant.companion.android.database.widget.WidgetTapAction
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.URL
import java.time.LocalDateTime
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

private const val WIDGET_ID = 42
private const val SERVER_ID = 1
private const val ENTITY_ID = "camera.door"

class CameraWidgetStateUpdaterTest {

    private val dao = mockk<CameraWidgetDao>()
    private val integrationRepository = mockk<IntegrationRepository>()
    private val connectionStateProvider = mockk<ServerConnectionStateProvider>()
    private val serverManager = mockk<ServerManager> {
        coEvery { getServer(SERVER_ID) } returns mockk()
        coEvery { integrationRepository(SERVER_ID) } returns integrationRepository
        coEvery { connectionStateProvider(SERVER_ID) } returns connectionStateProvider
    }
    private val updater = CameraWidgetStateUpdater(dao, serverManager)

    @Test
    fun `Given widget not in DAO when subscribing to stateFlow then emits EmptyCameraState`() = runTest {
        every { dao.getFlow(WIDGET_ID) } returns flowOf(null)

        assertState(EmptyCameraState)
    }

    @Test
    fun `Given entity with a picture when subscribing to stateFlow then emits the picture url`() = runTest {
        mockWidget()
        mockEntity(picture = "/api/picture")
        mockUrl(UrlState.HasUrl(URL("https://ha.local/")))

        assertState(stateWithData(imageUrl = "https://ha.local/api/picture", hasError = false))
    }

    @Test
    fun `Given entity without a picture when subscribing to stateFlow then emits no url and no error`() = runTest {
        mockWidget()
        mockEntity(picture = null)
        mockUrl(UrlState.HasUrl(URL("https://ha.local/")))

        assertState(stateWithData(imageUrl = null, hasError = false))
    }

    @Test
    fun `Given a removed server when subscribing to stateFlow then emits an error`() = runTest {
        mockWidget()
        coEvery { serverManager.getServer(SERVER_ID) } returns null

        assertState(stateWithData(imageUrl = null, hasError = true))
    }

    @Test
    fun `Given the server fails when subscribing to stateFlow then emits an error`() = runTest {
        mockWidget()
        coEvery { integrationRepository.getEntity(ENTITY_ID) } throws IllegalStateException()

        assertState(stateWithData(imageUrl = null, hasError = true))
    }

    private suspend fun assertState(expected: CameraWidgetState) {
        updater.stateFlow(WIDGET_ID).test {
            assertEquals(expected, awaitItem())
            awaitComplete()
        }
    }

    private fun mockWidget() {
        every { dao.getFlow(WIDGET_ID) } returns
            flowOf(CameraWidgetEntity(WIDGET_ID, SERVER_ID, ENTITY_ID, WidgetTapAction.OPEN))
    }

    private fun mockEntity(picture: String?) {
        coEvery { integrationRepository.getEntity(ENTITY_ID) } returns Entity(
            entityId = ENTITY_ID,
            state = "idle",
            attributes = mapOf("entity_picture" to picture),
            lastChanged = LocalDateTime.now(),
            lastUpdated = LocalDateTime.now(),
        )
    }

    private fun mockUrl(urlState: UrlState) {
        every { connectionStateProvider.urlFlow() } returns flowOf(urlState)
    }

    private fun stateWithData(imageUrl: String?, hasError: Boolean) = CameraStateWithData(
        serverId = SERVER_ID,
        entityId = ENTITY_ID,
        tapAction = WidgetTapAction.OPEN,
        imageUrl = imageUrl,
        hasError = hasError,
    )
}
