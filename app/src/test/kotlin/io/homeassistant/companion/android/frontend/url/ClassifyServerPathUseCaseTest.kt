package io.homeassistant.companion.android.frontend.url

import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.data.websocket.impl.entities.PanelResponse
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.params.provider.ValueSource

private const val SERVER_ID = 1
private const val BASE_URL = "https://home.example.com"

class ClassifyServerPathUseCaseTest {

    private val serverManager: ServerManager = mockk()
    private val webSocketRepository: WebSocketRepository = mockk()
    private val classifyServerPath = ClassifyServerPathUseCase(serverManager)

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["", "/", "/?kiosk"])
    fun `Given root path when classify then returns Frontend without getting the panels`(path: String) = runTest {
        assertEquals(ServerPathType.Frontend, classify(path))

        coVerify(exactly = 0) { serverManager.webSocketRepository(any()) }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "/lovelace",
            "/lovelace/cameras?kiosk",
            "/lovelace/local",
            "/config/api",
            "/profile",
            "/history",
            "/logbook",
            "/energy",
            "/media-browser/browser",
            "/todo",
            "/calendar",
            "/_my_redirect/config_flow_start?domain=hue",
            "/marketplace",
            "/hacs/repository/123",
            "/developer-tools/state",
            "/shopping-list",
        ],
    )
    fun `Given known frontend path when classify then returns Frontend without getting the panels`(
        path: String,
    ) = runTest {
        assertEquals(ServerPathType.Frontend, classify(path))

        coVerify(exactly = 0) { serverManager.webSocketRepository(any()) }
    }

    @ParameterizedTest(name = "{0} admin={1}")
    @CsvSource(
        "/custom-panel, true",
        "/dashboard-home/cameras?kiosk, false",
        "/d5369777_music_assistant, false",
        "/custom-panel/local, false",
    )
    fun `Given path of a panel when classify then returns Frontend`(path: String, isAdmin: Boolean) = runTest {
        givenServer(isAdmin = isAdmin, panels = listOf("custom-panel", "dashboard-home", "d5369777_music_assistant"))

        assertEquals(ServerPathType.Frontend, classify(path))
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(
        strings = [
            "/local/video.mp4",
            "/api/frigate/notifications/1.2-abc/clip.mp4",
            "/media/local/video.mp4?authSig=abc",
            "/hacsfiles/card/card.js",
            "/static/icons/favicon.ico",
        ],
    )
    fun `Given known non frontend path when classify then returns NotFrontend without getting the panels`(
        path: String,
    ) = runTest {
        assertEquals(ServerPathType.NotFrontend, classify(path))

        coVerify(exactly = 0) { serverManager.webSocketRepository(any()) }
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = ["/immich/1/2", "/localhost", "/typo"])
    fun `Given path outside of the panels and admin user when classify then returns NotFrontend`(path: String) = runTest {
        givenServer(isAdmin = true, panels = listOf("lovelace"))

        assertEquals(ServerPathType.NotFrontend, classify(path))
    }

    @ParameterizedTest(name = "admin={0}")
    @CsvSource(value = ["false", "null"], nullValues = ["null"])
    fun `Given path outside of the panels and user not known as admin when classify then returns Unknown`(
        isAdmin: Boolean?,
    ) = runTest {
        givenServer(isAdmin = isAdmin, panels = listOf("lovelace"))

        assertEquals(ServerPathType.Unknown, classify("/custom-panel/entities"))
    }

    @Test
    fun `Given panels not returned when classify then returns PanelsUnavailable`() = runTest {
        givenServer(isAdmin = true, panels = null)

        assertEquals(ServerPathType.PanelsUnavailable, classify("/custom-panel"))
    }

    @Test
    fun `Given access token rejected when classify then returns Unauthorized`() = runTest {
        givenServer(isAdmin = true, panels = null)
        every { webSocketRepository.getConnectionState() } returns WebSocketState.Unauthorized

        assertEquals(ServerPathType.Unauthorized, classify("/custom-panel"))
    }

    @Test
    fun `Given panels failing to decode when classify then returns PanelsUnavailable`() = runTest {
        givenServer(isAdmin = true, panels = null)
        coEvery { webSocketRepository.getPanels() } throws SerializationException("Unexpected JSON")

        assertEquals(ServerPathType.PanelsUnavailable, classify("/custom-panel"))
    }

    @Test
    fun `Given server without repository when classify then returns PanelsUnavailable`() = runTest {
        givenServer(isAdmin = true, panels = null)
        coEvery { serverManager.webSocketRepository(SERVER_ID) } throws IllegalStateException("No server")

        assertEquals(ServerPathType.PanelsUnavailable, classify("/custom-panel"))
    }

    @Test
    fun `Given panels in memory containing the path when classify then does not get the panels again`() = runTest {
        givenServer(isAdmin = true, panels = listOf("custom-panel", "dashboard-home"))

        assertEquals(ServerPathType.Frontend, classify("/custom-panel"))
        assertEquals(ServerPathType.Frontend, classify("/dashboard-home/cameras"))

        coVerify(exactly = 1) { webSocketRepository.getPanels() }
    }

    @Test
    fun `Given panels in memory missing the path when classify then gets the panels again`() = runTest {
        givenServer(isAdmin = true, panels = listOf("custom-panel"))
        classify("/custom-panel")
        givenServer(isAdmin = true, panels = listOf("custom-panel", "dashboard-new"))

        assertEquals(ServerPathType.Frontend, classify("/dashboard-new"))

        coVerify(exactly = 2) { webSocketRepository.getPanels() }
    }

    @Test
    fun `Given panels not returned when classify again then gets the panels again`() = runTest {
        givenServer(isAdmin = true, panels = null)
        assertEquals(ServerPathType.PanelsUnavailable, classify("/custom-panel"))
        givenServer(isAdmin = true, panels = listOf("custom-panel"))

        assertEquals(ServerPathType.Frontend, classify("/custom-panel"))
    }

    @Test
    fun `Given another server when classify then gets the panels of that server`() = runTest {
        val otherServerId = 2
        val otherWebSocketRepository: WebSocketRepository = mockk()
        givenServer(isAdmin = true, panels = listOf("custom-panel"))
        coEvery { serverManager.getServer(otherServerId) } returns null
        coEvery { serverManager.webSocketRepository(otherServerId) } returns otherWebSocketRepository
        coEvery { otherWebSocketRepository.getPanels() } returns listOf(PanelResponse(urlPath = "dashboard-other"))
        classify("/custom-panel")

        val type = classifyServerPath(serverId = otherServerId, url = "$BASE_URL/custom-panel".toHttpUrl())

        assertEquals(ServerPathType.Unknown, type)
    }

    @Test
    fun `Given the panels being fetched when classify is called again then waits instead of fetching`() = runTest {
        val panels = CompletableDeferred<List<PanelResponse>?>()
        givenServer(isAdmin = true, panels = null)
        coEvery { webSocketRepository.getPanels() } coAnswers { panels.await() }

        val first = async { classify("/custom-panel") }
        val second = async { classify("/custom-panel") }
        runCurrent()
        panels.complete(listOf(PanelResponse(urlPath = "custom-panel")))

        assertEquals(ServerPathType.Frontend, first.await())
        assertEquals(ServerPathType.Frontend, second.await())
        coVerify(exactly = 1) { webSocketRepository.getPanels() }
    }

    private suspend fun classify(path: String): ServerPathType = classifyServerPath(serverId = SERVER_ID, url = "$BASE_URL$path".toHttpUrl())

    private fun givenServer(isAdmin: Boolean?, panels: List<String>?) {
        coEvery { serverManager.getServer(SERVER_ID) } returns Server(
            id = SERVER_ID,
            _name = "Test Server",
            connection = ServerConnectionInfo(externalUrl = BASE_URL),
            session = ServerSessionInfo(),
            user = ServerUserInfo(isAdmin = isAdmin),
        )
        coEvery { serverManager.webSocketRepository(SERVER_ID) } returns webSocketRepository
        coEvery { webSocketRepository.getPanels() } returns panels?.map { PanelResponse(urlPath = it) }
        every { webSocketRepository.getConnectionState() } returns WebSocketState.Inactive
    }
}
