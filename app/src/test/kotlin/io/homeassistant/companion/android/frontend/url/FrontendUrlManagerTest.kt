package io.homeassistant.companion.android.frontend.url

import app.cash.turbine.test
import io.homeassistant.companion.android.common.data.servers.SecurityState
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.frontend.navigation.FrontendTarget
import io.homeassistant.companion.android.frontend.session.ServerSessionManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.runs
import java.net.URL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource

@OptIn(ExperimentalCoroutinesApi::class)
class FrontendUrlManagerTest {

    private val serverManager: ServerManager = mockk()
    private val sessionManager: ServerSessionManager = mockk()
    private val connectionStateProvider: ServerConnectionStateProvider = mockk()
    private val classifyServerPath: ClassifyServerPathUseCase = mockk()
    private lateinit var urlManager: FrontendUrlManager

    @BeforeEach
    fun setup() {
        coEvery { classifyServerPath(any(), any()) } returns ServerPathType.Frontend
        urlManager = FrontendUrlManager(serverManager, sessionManager, classifyServerPath)
    }

    @Test
    fun `Given server not found when serverUrlFlow then returns ServerNotFound`() = runTest {
        coEvery { serverManager.getServer(1) } returns null

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.ServerNotFound)
            assertEquals(1, (result as UrlLoadResult.ServerNotFound).serverId)
            awaitComplete()
        }
    }

    @Test
    fun `Given session not connected when serverUrlFlow then returns SessionNotConnected`() = runTest {
        val server = createTestServer(id = 1)
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns false

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.SessionNotConnected)
            assertEquals(1, (result as UrlLoadResult.SessionNotConnected).serverId)
            awaitComplete()
        }
    }

    @Test
    fun `Given valid URL when serverUrlFlow then returns Success with external_auth parameter`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            val success = result as UrlLoadResult.Success
            assertEquals(1, success.serverId)
            assertEquals("https://home.example.com/?external_auth=1", success.url)
            awaitComplete()
        }
    }

    @Test
    fun `Given URL with path when serverUrlFlow then appends path to URL`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            val success = result as UrlLoadResult.Success
            assertEquals("https://home.example.com/dashboard?external_auth=1", success.url)
            awaitComplete()
        }
    }

    @Test
    fun `Given target already marked for external auth when serverUrlFlow then the marker is not duplicated`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )
        val target = FrontendTarget.Path("https://home.example.com/dashboard?edit=1&external_auth=1")

        urlManager.serverUrlFlow(serverId = 1, target = target).test {
            assertEquals(
                UrlLoadResult.Success(url = "https://home.example.com/dashboard?edit=1&external_auth=1", serverId = 1),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    @Test
    fun `Given EntityMoreInfo on HA 2025_6+ when serverUrlFlow then loads more-info-entity-id query`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com", version = "2025.6.0")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.EntityMoreInfo("light.living_room")).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            val success = result as UrlLoadResult.Success
            assertEquals(
                "https://home.example.com/?more-info-entity-id=light.living_room&external_auth=1",
                success.url,
            )
            // The query param opens the dialog, so no JavaScript fallback is needed.
            assertEquals(null, success.moreInfoEntityId)
            awaitComplete()
        }
    }

    @Test
    fun `Given EntityMoreInfo with URL-special chars on HA 2025_6+ then the entity id is percent-encoded`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com", version = "2025.6.0")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.EntityMoreInfo("x&admin=1")).test {
            val success = awaitItem() as UrlLoadResult.Success
            // The '&' is encoded (%26) so it cannot break out and inject a second query parameter.
            assertTrue(success.url.contains("more-info-entity-id=x%26"))
            awaitComplete()
        }
    }

    @Test
    fun `Given EntityMoreInfo on HA older than 2025_6 when serverUrlFlow then signals JS more-info fallback`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com", version = "2025.5.0")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.EntityMoreInfo("light.living_room")).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            val success = result as UrlLoadResult.Success
            // Loads the dashboard (no query param) and signals that the dialog must be opened via JS.
            assertEquals("https://home.example.com/?external_auth=1", success.url)
            assertEquals("light.living_room", success.moreInfoEntityId)
            awaitComplete()
        }
    }

    @ParameterizedTest(name = "hasHomeSetup={0}, locationEnabled={1}")
    @CsvSource(
        "false, false",
        "false, true",
        "true, false",
        "true, true",
    )
    fun `Given insecure state when serverUrlFlow then returns InsecureBlocked with correct flags`(
        hasHomeSetup: Boolean,
        locationEnabled: Boolean,
    ) = runTest {
        val server = createTestServer(id = 1, externalUrl = "http://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(UrlState.InsecureState)
        coEvery { connectionStateProvider.getSecurityState() } returns SecurityState(
            isOnHomeNetwork = false,
            hasHomeSetup = hasHomeSetup,
            locationEnabled = locationEnabled,
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.InsecureBlocked)
            val blocked = result as UrlLoadResult.InsecureBlocked
            assertEquals(1, blocked.serverId)
            assertEquals(!hasHomeSetup, blocked.missingHomeSetup)
            assertEquals(!locationEnabled, blocked.missingLocation)
            awaitComplete()
        }
    }

    @Test
    fun `Given null URL when serverUrlFlow then returns NoUrlAvailable`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(UrlState.HasUrl(null))

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.NoUrlAvailable)
            assertEquals(1, (result as UrlLoadResult.NoUrlAvailable).serverId)
            awaitComplete()
        }
    }

    @Test
    fun `Given SERVER_ID_ACTIVE when serverUrlFlow then resolves to actual server ID`() = runTest {
        val server = createTestServer(id = 42, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns server
        coEvery { serverManager.getServer(42) } returns server
        coEvery { sessionManager.isSessionConnected(42) } returns true
        coEvery { serverManager.activateServer(42) } just runs
        coEvery { serverManager.connectionStateProvider(42) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = ServerManager.SERVER_ID_ACTIVE, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            assertEquals(42, (result as UrlLoadResult.Success).serverId)
            awaitComplete()
        }

        coVerify { serverManager.activateServer(42) }
        coVerify { serverManager.connectionStateProvider(42) }
    }

    @Test
    fun `Given plain text URL with null allowInsecureConnection when serverUrlFlow then returns SecurityLevelRequired`() = runTest {
        val connection = ServerConnectionInfo(
            externalUrl = "http://home.example.com",
            allowInsecureConnection = null,
        )
        val server = createTestServer(id = 1, connectionInfo = connection)
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("http://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.SecurityLevelRequired)
            assertEquals(1, (result as UrlLoadResult.SecurityLevelRequired).serverId)
            awaitComplete()
        }
    }

    @Test
    fun `Given plain text URL with null allowInsecureConnection and security level already shown when serverUrlFlow then returns Success`() = runTest {
        val connection = ServerConnectionInfo(
            externalUrl = "http://home.example.com",
            allowInsecureConnection = null,
        )
        val server = createTestServer(id = 1, connectionInfo = connection)
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("http://home.example.com")),
        )

        urlManager.onSecurityLevelShown(serverId = 1)

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            awaitComplete()
        }
    }

    @Test
    fun `Given HTTPS URL with null allowInsecureConnection when serverUrlFlow then returns Success`() = runTest {
        val connection = ServerConnectionInfo(
            externalUrl = "https://home.example.com",
            allowInsecureConnection = null,
        )
        val server = createTestServer(id = 1, connectionInfo = connection)
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            awaitComplete()
        }
    }

    @Test
    fun `Given plain text URL with allowInsecureConnection true when serverUrlFlow then returns Success`() = runTest {
        val connection = ServerConnectionInfo(
            externalUrl = "http://home.example.com",
            allowInsecureConnection = true,
        )
        val server = createTestServer(id = 1, connectionInfo = connection)
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("http://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val result = awaitItem()
            assertTrue(result is UrlLoadResult.Success)
            awaitComplete()
        }
    }

    @Test
    fun `Given URL state changes to InsecureState and back to HasUrl when serverUrlFlow collecting then emits correct results`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
            UrlState.InsecureState,
            UrlState.HasUrl(URL("https://home.example.com")),
        )
        coEvery { connectionStateProvider.getSecurityState() } returns SecurityState(
            isOnHomeNetwork = false,
            hasHomeSetup = true,
            locationEnabled = false,
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            val first = awaitItem()
            assertTrue(first is UrlLoadResult.Success)

            val second = awaitItem()
            assertTrue(second is UrlLoadResult.InsecureBlocked)

            val third = awaitItem()
            assertTrue(third is UrlLoadResult.Success)
            awaitComplete()
        }
    }

    @Test
    fun `Given multiple URL emissions when serverUrlFlow then path only applied to first`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
            UrlState.HasUrl(URL("https://home.example.com")),
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            val first = awaitItem() as UrlLoadResult.Success
            assertTrue(first.url.contains("/dashboard"), "First emission should contain path")

            val second = awaitItem() as UrlLoadResult.Success
            assertFalse(second.url.contains("/dashboard"), "Second emission should not contain path")
            awaitComplete()
        }
    }

    @Test
    fun `Given path with InsecureState first when serverUrlFlow then path is preserved for subsequent HasUrl`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.InsecureState,
            UrlState.HasUrl(URL("https://home.example.com")),
        )
        coEvery { connectionStateProvider.getSecurityState() } returns SecurityState(
            isOnHomeNetwork = false,
            hasHomeSetup = false,
            locationEnabled = false,
        )

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            val first = awaitItem()
            assertTrue(first is UrlLoadResult.InsecureBlocked)

            val second = awaitItem() as UrlLoadResult.Success
            assertTrue(second.url.contains("/dashboard"), "Path should be preserved after InsecureState")
            awaitComplete()
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "https://example.com/, https://example.com/",
        "http://home.example.com/dashboard, http://home.example.com/dashboard",
        "https://home.example.com:8123/dashboard, https://home.example.com:8123/dashboard",
    )
    fun `Given absolute target outside the server origin when serverUrlFlow then returns ExternalUrl`(
        target: String,
        expectedExternalUrl: String,
    ) = runTest {
        givenConnectedServer(baseUrl = URL("https://home.example.com"))

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path(target)).test {
            assertEquals(UrlLoadResult.ExternalUrl(url = expectedExternalUrl, serverId = 1), awaitItem())
            awaitComplete()
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "https://home.example.com/dashboard",
        "https://HOME.example.com:443/dashboard",
        "homeassistant://navigate/dashboard",
    )
    fun `Given target on the server origin when serverUrlFlow then returns Success`(target: String) = runTest {
        givenConnectedServer(baseUrl = URL("https://home.example.com"))

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path(target)).test {
            assertEquals(
                UrlLoadResult.Success(url = "https://home.example.com/dashboard?external_auth=1", serverId = 1),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(
        "/local/video.mp4, https://home.example.com/local/video.mp4",
        "/media/local/video.mp4?authSig=abc, https://home.example.com/media/local/video.mp4?authSig=abc",
        "https://home.example.com/local/page.html, https://home.example.com/local/page.html",
        "homeassistant://navigate/local/page.html, https://home.example.com/local/page.html",
    )
    fun `Given target not served by the frontend when serverUrlFlow then returns NonFrontendUrl`(
        target: String,
        expectedUrl: String,
    ) = runTest {
        givenConnectedServer(baseUrl = URL("https://home.example.com"))
        coEvery { classifyServerPath(1, expectedUrl.toHttpUrl()) } returns ServerPathType.NotFrontend

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path(target)).test {
            assertEquals(UrlLoadResult.NonFrontendUrl(url = expectedUrl, serverId = 1), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `Given target of unknown type when serverUrlFlow then loads the server URL without the path`() = runTest {
        givenConnectedServer(baseUrl = URL("https://home.example.com"))
        coEvery {
            classifyServerPath(1, "https://home.example.com/config/automation".toHttpUrl())
        } returns ServerPathType.Unknown

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/config/automation")).test {
            assertEquals(
                UrlLoadResult.Success(url = "https://home.example.com/?external_auth=1", serverId = 1),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    @Test
    fun `Given access token rejected and session lost when serverUrlFlow then returns SessionNotConnected`() = runTest {
        givenServerRejectingAccessToken(isSessionKept = false)

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            assertEquals(UrlLoadResult.SessionNotConnected(1), awaitItem())
            awaitComplete()
        }
    }

    @Test
    fun `Given access token rejected and replaced when serverUrlFlow then classifies again and loads the target`() = runTest {
        givenServerRejectingAccessToken(isSessionKept = true)
        coEvery {
            classifyServerPath(1, "https://home.example.com/dashboard".toHttpUrl())
        } returnsMany listOf(ServerPathType.Unauthorized, ServerPathType.Frontend)

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            assertEquals("https://home.example.com/dashboard?external_auth=1", (awaitItem() as UrlLoadResult.Success).url)
            awaitComplete()
        }
    }

    @Test
    fun `Given access token still rejected once replaced when serverUrlFlow then returns PanelsUnavailable`() = runTest {
        givenServerRejectingAccessToken(isSessionKept = true)

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            assertEquals(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://home.example.com/?external_auth=1",
                    targetUrl = "https://home.example.com/dashboard",
                    serverId = 1,
                ),
                awaitItem(),
            )
            awaitComplete()
        }
        coVerify(exactly = 2) { classifyServerPath(1, "https://home.example.com/dashboard".toHttpUrl()) }
    }

    @Test
    fun `Given session lost while asking for the panels when serverUrlFlow then returns SessionNotConnected`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        var isSessionConnected = true
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } answers { isSessionConnected }
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(UrlState.HasUrl(URL("https://home.example.com")))
        coEvery { classifyServerPath(1, "https://home.example.com/dashboard".toHttpUrl()) } answers {
            isSessionConnected = false
            ServerPathType.PanelsUnavailable
        }

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            assertEquals(UrlLoadResult.SessionNotConnected(1), awaitItem())
            awaitComplete()
        }
        coVerify(exactly = 0) { sessionManager.refreshSession(any()) }
    }

    @Test
    fun `Given session lost while observing URLs when the URL changes then returns SessionNotConnected`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://external.example.com")
        val urlStates = MutableStateFlow(UrlState.HasUrl(URL("https://external.example.com")))
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns urlStates

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Default).test {
            assertTrue(awaitItem() is UrlLoadResult.Success)

            coEvery { sessionManager.isSessionConnected(1) } returns false
            urlStates.value = UrlState.HasUrl(URL("http://internal.example.com"))

            assertEquals(UrlLoadResult.SessionNotConnected(1), awaitItem())
            cancelAndIgnoreRemainingEvents()
        }
    }

    /** The session check passes until the refresh, which keeps or loses the session. */
    private fun givenServerRejectingAccessToken(isSessionKept: Boolean) {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        var isSessionConnected = true
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } answers { isSessionConnected }
        coEvery { sessionManager.refreshSession(1) } answers {
            isSessionConnected = isSessionKept
            isSessionKept
        }
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(UrlState.HasUrl(URL("https://home.example.com")))
        coEvery {
            classifyServerPath(1, "https://home.example.com/dashboard".toHttpUrl())
        } returns ServerPathType.Unauthorized
    }

    @Test
    fun `Given panels unavailable when serverUrlFlow then returns PanelsUnavailable and keeps the target`() = runTest {
        val server = createTestServer(id = 1, externalUrl = "https://home.example.com")
        coEvery { serverManager.getServer(1) } returns server
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(
            UrlState.HasUrl(URL("https://home.example.com")),
            UrlState.HasUrl(URL("https://home.example.com")),
        )
        coEvery {
            classifyServerPath(1, "https://home.example.com/dashboard".toHttpUrl())
        } returnsMany listOf(ServerPathType.PanelsUnavailable, ServerPathType.Frontend)

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            assertEquals(
                UrlLoadResult.PanelsUnavailable(
                    url = "https://home.example.com/?external_auth=1",
                    targetUrl = "https://home.example.com/dashboard",
                    serverId = 1,
                ),
                awaitItem(),
            )
            assertEquals(
                UrlLoadResult.Success(url = "https://home.example.com/dashboard?external_auth=1", serverId = 1),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    @Test
    fun `Given URL changes while classifying when serverUrlFlow then only the latest URL is returned with the target`() = runTest {
        givenConnectedServer(baseUrl = null)
        val urlStates = MutableStateFlow(UrlState.HasUrl(URL("https://external.example.com")))
        every { connectionStateProvider.urlFlow(null) } returns urlStates
        val staleClassification = CompletableDeferred<ServerPathType>()
        coEvery {
            classifyServerPath(1, "https://external.example.com/dashboard".toHttpUrl())
        } coAnswers { staleClassification.await() }

        urlManager.serverUrlFlow(serverId = 1, target = FrontendTarget.Path("/dashboard")).test {
            runCurrent()
            urlStates.value = UrlState.HasUrl(URL("https://internal.example.com"))
            runCurrent()
            staleClassification.complete(ServerPathType.Frontend)

            assertEquals(
                UrlLoadResult.Success(url = "https://internal.example.com/dashboard?external_auth=1", serverId = 1),
                awaitItem(),
            )
            runCurrent()
            expectNoEvents()
            cancelAndIgnoreRemainingEvents()
        }
    }

    @Test
    fun `Given no base URL and absolute target when serverUrlFlow then returns ExternalUrl`() = runTest {
        givenConnectedServer(baseUrl = null)

        urlManager.serverUrlFlow(
            serverId = 1,
            target = FrontendTarget.Path("https://example.com/"),
        ).test {
            assertEquals(
                UrlLoadResult.ExternalUrl(url = "https://example.com/", serverId = 1),
                awaitItem(),
            )
            awaitComplete()
        }
    }

    private fun givenConnectedServer(baseUrl: URL?) {
        coEvery { serverManager.getServer(1) } returns createTestServer(id = 1)
        coEvery { sessionManager.isSessionConnected(1) } returns true
        coEvery { serverManager.activateServer(1) } just runs
        coEvery { serverManager.connectionStateProvider(1) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(null) } returns flowOf(UrlState.HasUrl(baseUrl))
    }

    private fun createTestServer(
        id: Int,
        externalUrl: String = "https://home.example.com",
        connectionInfo: ServerConnectionInfo? = null,
        version: String? = null,
    ): Server {
        val connection = connectionInfo ?: ServerConnectionInfo(externalUrl = externalUrl)
        return Server(
            id = id,
            _name = "Test Server",
            _version = version,
            connection = connection,
            session = ServerSessionInfo(),
            user = ServerUserInfo(),
        )
    }
}
