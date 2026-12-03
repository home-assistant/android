package io.homeassistant.companion.android.onboarding.nameyourdevice

import app.cash.turbine.test
import app.cash.turbine.turbineScope
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.ServerRegistrationRepository
import io.homeassistant.companion.android.common.data.integration.DeviceRegistration
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.util.AppVersion
import io.homeassistant.companion.android.common.util.MessagingToken
import io.homeassistant.companion.android.common.util.MessagingTokenProvider
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.homeassistant.companion.android.database.server.TemporaryServer
import io.homeassistant.companion.android.onboarding.nameyourdevice.navigation.NameYourDeviceRoute
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import java.net.InetAddress
import java.net.URL
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import retrofit2.HttpException
import retrofit2.Response

private const val DEFAULT_DEVICE_NAME = "Pixel 42"

@ExtendWith(MainDispatcherJUnit5Extension::class)
@OptIn(ExperimentalCoroutinesApi::class)
class NameYourDeviceViewModelTest {

    private val route: NameYourDeviceRoute = NameYourDeviceRoute("http://ha.local", "test_auth_code")
    private val serverManager: ServerManager = mockk()

    private val serverRegistrationRepository: ServerRegistrationRepository = mockk()
    private val authenticationRepository: AuthenticationRepository = mockk()
    private val appVersion = AppVersion("test", 42)
    private val messagingTokenProvider: MessagingTokenProvider = MessagingTokenProvider {
        return@MessagingTokenProvider MessagingToken("test_messaging_token")
    }
    private val integrationRepository: IntegrationRepository = mockk()

    private lateinit var viewModel: NameYourDeviceViewModel

    private fun createServer(serverId: Int, externalUrl: String = route.url) = Server(
        id = serverId,
        _name = "Test Server",
        connection = ServerConnectionInfo(externalUrl = externalUrl),
        session = ServerSessionInfo(),
        user = ServerUserInfo(),
    )

    private fun createTemporaryServer(
        externalUrl: String = route.url,
        allowInsecureConnection: Boolean? = null,
    ) = TemporaryServer(
        externalUrl = externalUrl,
        allowInsecureConnection = allowInsecureConnection,
        session = ServerSessionInfo(),
    )

    @BeforeEach
    fun setup() {
        coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        coEvery { serverManager.authenticationRepository(any()) } returns authenticationRepository
        coEvery { serverManager.activateServer(any()) } just Runs
        coEvery { serverManager.getServer(any<Int>()) } answers { createServer(firstArg<Int>()) }
        coEvery { serverManager.updateServer(any()) } just Runs
        coEvery { serverManager.removeServer(any()) } just Runs
        coEvery { serverManager.findRestorableServer(any()) } returns null
        coEvery { serverManager.findVerifiedRestorableServer(any(), any(), any()) } returns null

        viewModel = NameYourDeviceViewModel(
            route,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `Given viewModelInitialized when observingDeviceNameFlow then emits DefaultDeviceName`() = runTest {
        assertEquals(DEFAULT_DEVICE_NAME, viewModel.deviceNameFlow.value)
    }

    @Test
    fun `Given viewModelInitialized when isValidNameFlow then emits true`() = runTest {
        viewModel.isValidNameFlow.test {
            assertTrue(awaitItem())
        }
    }

    @Test
    fun `Given viewModelInitialized when isSaveClickableFlow then emits true`() = runTest {
        viewModel.isSaveClickableFlow.test {
            assertTrue(awaitItem())
        }
    }

    @Test
    fun `Given viewModel when onDeviceNameChangeCalled then deviceName and isValidName flows are updated`() = runTest {
        turbineScope {
            val deviceNameFlow = viewModel.deviceNameFlow.testIn(backgroundScope)
            val isValidNameFlow = viewModel.isValidNameFlow.testIn(backgroundScope)

            assertEquals(DEFAULT_DEVICE_NAME, deviceNameFlow.awaitItem()) // Initial value
            assertTrue(isValidNameFlow.awaitItem()) // Initial value

            viewModel.onDeviceNameChange("My Test Device")
            advanceUntilIdle()
            assertEquals("My Test Device", deviceNameFlow.awaitItem())
            isValidNameFlow.expectNoEvents() // Name is still valid

            viewModel.onDeviceNameChange("")
            advanceUntilIdle()
            assertEquals("", deviceNameFlow.awaitItem())
            assertFalse(isValidNameFlow.awaitItem())

            viewModel.onDeviceNameChange("Super")
            advanceUntilIdle()
            assertEquals("Super", deviceNameFlow.awaitItem())
            assertTrue(isValidNameFlow.awaitItem())
        }
    }

    @Test
    fun `Given successful add server when onSaveClick then sends DeviceNameSaved event`() = runTest {
        val testServerId = 1
        val tempServerSlot = slot<TemporaryServer>()
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns createTemporaryServer()
        coEvery { serverManager.addServer(capture(tempServerSlot)) } returns testServerId
        coEvery {
            integrationRepository.registerDevice(
                DeviceRegistration(
                    appVersion,
                    DEFAULT_DEVICE_NAME,
                    messagingTokenProvider(),
                ),
            )
        } just Runs

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            val event = navEvents.awaitItem()
            assertTrue(event is NameYourDeviceNavigationEvent.DeviceNameSaved)
            assertEquals(testServerId, (event as NameYourDeviceNavigationEvent.DeviceNameSaved).serverId)

            coVerify(exactly = 1) {
                serverRegistrationRepository.registerAuthorizationCode(route.url, route.authCode, null)
                serverManager.addServer(any())
                integrationRepository.registerDevice(any())
                serverManager.activateServer(testServerId)
            }
            // HTTP URL means allowInsecureConnection is null (not enforced)
            assertEquals(null, tempServerSlot.captured.allowInsecureConnection)
        }
    }

    @Test
    fun `Given custom deviceName and successful add server when onSaveClick then sends DeviceNameSaved event and registered with custom name and server activated`() = runTest {
        val customDeviceName = "Pixel"
        viewModel.onDeviceNameChange(customDeviceName)
        advanceUntilIdle()

        val testServerId = 1
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns createTemporaryServer()
        coEvery { serverManager.addServer(any()) } returns testServerId
        coEvery {
            integrationRepository.registerDevice(
                DeviceRegistration(
                    appVersion,
                    customDeviceName,
                    messagingTokenProvider(),
                ),
            )
        } just Runs

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            val event = navEvents.awaitItem()
            assertTrue(event is NameYourDeviceNavigationEvent.DeviceNameSaved)
            assertEquals(testServerId, (event as NameYourDeviceNavigationEvent.DeviceNameSaved).serverId)
            // Based on default url used in this test
            assertTrue(event.hasPlainTextAccess)
            assertFalse(event.isPubliclyAccessible)

            coVerify {
                integrationRepository.registerDevice(
                    DeviceRegistration(
                        appVersion,
                        customDeviceName,
                        messagingTokenProvider(),
                    ),
                )
                serverManager.activateServer(testServerId)
            }
        }
    }

    @Test
    fun `Given public secure url when onSaveClick then sends DeviceNameSaved with hasPlainTextAccess to false and isPubliclyAccessible true and enforces secure connection`() = runTest {
        val url = URL("https://www.home-assistant.io")
        mockkStatic(InetAddress::class)
        every { InetAddress.getAllByName(url.host) } returns arrayOf(
            mockk<InetAddress>().apply {
                every { isSiteLocalAddress } returns false
                every { isLoopbackAddress } returns false
                every { isLinkLocalAddress } returns false
                every { isAnyLocalAddress } returns false
            },
        )
        val secureRoute = NameYourDeviceRoute(url.toString(), "auth_code")
        viewModel = NameYourDeviceViewModel(
            secureRoute,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )

        val testServerId = 1
        val tempServerSlot = slot<TemporaryServer>()
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = secureRoute.url,
                authorizationCode = secureRoute.authCode,
                allowInsecureConnection = false,
            )
        } returns createTemporaryServer(externalUrl = secureRoute.url, allowInsecureConnection = false)
        coEvery { serverManager.addServer(capture(tempServerSlot)) } returns testServerId
        coEvery {
            integrationRepository.registerDevice(
                DeviceRegistration(
                    appVersion,
                    DEFAULT_DEVICE_NAME,
                    messagingTokenProvider(),
                ),
            )
        } just Runs

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            val event = navEvents.awaitItem()
            assertTrue(event is NameYourDeviceNavigationEvent.DeviceNameSaved)
            assertEquals(testServerId, (event as NameYourDeviceNavigationEvent.DeviceNameSaved).serverId)
            assertFalse(event.hasPlainTextAccess)
            assertTrue(event.isPubliclyAccessible)

            coVerify(exactly = 1) {
                serverManager.activateServer(testServerId)
            }
            // Secure connection is enforced during server creation
            assertEquals(false, tempServerSlot.captured.allowInsecureConnection)
        }
    }

    @Test
    fun `Given serverRegistrationRepository registerAuthorizationCode returns null when onSaveClick then sends Error event and attempts no cleanup`() = runTest {
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns null

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            assertError(navEvents.awaitItem(), commonR.string.webview_error)

            coVerify(exactly = 0) {
                serverManager.addServer(any<TemporaryServer>())
                integrationRepository.registerDevice(any())
                serverManager.activateServer(any())
                authenticationRepository.revokeSession()
                serverManager.removeServer(any())
            }
        }
    }

    @Test
    fun `Given Error event sent before the screen collects when collecting then it is delivered once`() = runTest {
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns null

        viewModel.onSaveClick()
        advanceUntilIdle()

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)
            assertError(navEvents.awaitItem(), commonR.string.webview_error)
            navEvents.cancelAndIgnoreRemainingEvents()
        }
        turbineScope {
            viewModel.navigationEventsFlow.testIn(backgroundScope).expectNoEvents()
        }
    }

    @Test
    fun `Given serverRegistrationRepository Throws when onSaveClick then sends Error event and attempts no cleanup`() = runTest {
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } throws RuntimeException("Auth code registration failed")

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            assertError(navEvents.awaitItem(), commonR.string.webview_error)

            coVerify(exactly = 1) {
                serverRegistrationRepository.registerAuthorizationCode(route.url, route.authCode, null)
            }
            coVerify(exactly = 0) {
                serverManager.addServer(any<TemporaryServer>())
                integrationRepository.registerDevice(any())
                serverManager.activateServer(any())
            }
        }
    }

    @Test
    fun `Given integrationRepository registerDevice throws when onSaveClick then sends error event and attempts cleanup`() = runTest {
        val testServerId = 1
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns createTemporaryServer()
        coEvery { serverManager.addServer(any()) } returns testServerId
        coEvery { integrationRepository.registerDevice(any()) } throws RuntimeException("Device registration failed")
        coEvery { authenticationRepository.revokeSession() } just Runs
        coEvery { serverManager.removeServer(testServerId) } just Runs

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)

            viewModel.onSaveClick()
            advanceUntilIdle()

            assertError(navEvents.awaitItem(), commonR.string.webview_error)
            coVerify(exactly = 1) {
                serverRegistrationRepository.registerAuthorizationCode(route.url, route.authCode, null)
                serverManager.addServer(any<TemporaryServer>())
                integrationRepository.registerDevice(any())
                authenticationRepository.revokeSession()
                serverManager.removeServer(testServerId)
            }
            coVerify(exactly = 0) {
                serverManager.activateServer(any())
            }
        }
    }

    @Test
    fun `Given registerAuthorizationCode throws HttpException 404 when onSaveClick then sends error with error_with_registration message`() = runTest {
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } throws HttpException(Response.error<Any>(404, mockk(relaxed = true)))

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)
            viewModel.onSaveClick()
            advanceUntilIdle()
            assertError(navEvents.awaitItem(), commonR.string.error_with_registration)
        }
    }

    @Test
    fun `Given registerAuthorizationCode throws SSLHandshakeException when onSaveClick then sends error with webview_error_FAILED_SSL_HANDSHAKE message`() = runTest {
        val exception = SSLHandshakeException("SSL handshake failed")
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } throws exception

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)
            viewModel.onSaveClick()
            advanceUntilIdle()
            assertError(navEvents.awaitItem(), commonR.string.webview_error_FAILED_SSL_HANDSHAKE)
        }
    }

    @Test
    fun `Given registerAuthorizationCode throws SSLException when onSaveClick then sends error with webview_error_SSL_INVALID message`() = runTest {
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } throws SSLException("SSL invalid")

        turbineScope {
            val navEvents = viewModel.navigationEventsFlow.testIn(backgroundScope)
            viewModel.onSaveClick()
            advanceUntilIdle()
            assertError(navEvents.awaitItem(), commonR.string.webview_error_SSL_INVALID)
        }
    }

    @Test
    fun `Given registering server when onSaveClick then isSavingFlow is properly updated`() = runTest {
        viewModel.isSavingFlow.test {
            assertFalse(awaitItem())
            coEvery {
                serverRegistrationRepository.registerAuthorizationCode(
                    url = route.url,
                    authorizationCode = route.authCode,
                    allowInsecureConnection = null,
                )
            } coAnswers {
                assertTrue(awaitItem())
                throw RuntimeException("Failed to register")
            }
            viewModel.onSaveClick()
            advanceUntilIdle()
            assertFalse(awaitItem())
        }
    }

    @Test
    fun `Given currently saving when isSaveClickableFlow collecting then isSaveClickable is updating accordingly`() = runTest {
        viewModel.isSaveClickableFlow.test {
            assertTrue(awaitItem())
            coEvery {
                serverRegistrationRepository.registerAuthorizationCode(
                    url = route.url,
                    authorizationCode = route.authCode,
                    allowInsecureConnection = null,
                )
            } coAnswers {
                assertFalse(awaitItem())
                throw RuntimeException("Failed to register")
            }
            viewModel.onSaveClick()
            advanceUntilIdle()
            assertTrue(awaitItem())
            coVerify { serverRegistrationRepository.registerAuthorizationCode(route.url, route.authCode, null) }
        }
    }

    @Test
    fun `Given updating device name when isSaveClickableFlow collecting then isSaveClickable is updating according to isValidDeviceName`() = runTest {
        viewModel.isSaveClickableFlow.test {
            assertTrue(awaitItem())

            viewModel.onDeviceNameChange("")
            advanceUntilIdle()
            assertFalse(awaitItem())

            viewModel.onDeviceNameChange("valid")
            advanceUntilIdle()
            assertTrue(awaitItem())
        }
    }

    @Test
    fun `Given matching restorable server with device name when viewModel initialized then prefills restored device name`() = runTest {
        val restoredServer = createServer(serverId = 7).copy(deviceName = "My Old Phone")
        coEvery { serverManager.findRestorableServer(route.url) } returns restoredServer

        val restoredViewModel = NameYourDeviceViewModel(
            route,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
        advanceUntilIdle()

        assertEquals("My Old Phone", restoredViewModel.deviceNameFlow.value)
        assertTrue(restoredViewModel.isValidNameFlow.value)
    }

    @Test
    fun `Given matching restorable server when user edits name before lookup finishes then keeps user input`() = runTest {
        val restoredServer = createServer(serverId = 7).copy(deviceName = "My Old Phone")
        coEvery { serverManager.findRestorableServer(route.url) } returns restoredServer

        val restoredViewModel = NameYourDeviceViewModel(
            route,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
        restoredViewModel.onDeviceNameChange("Brand New Phone")
        advanceUntilIdle()

        assertEquals("Brand New Phone", restoredViewModel.deviceNameFlow.value)
    }

    @Test
    fun `Given verified restorable server via internal URL when onSaveClick then commits into restored id preserving allowInsecureConnection and removes staging server`() = runTest {
        val internalUrl = "http://192.168.1.10:8123"
        val internalRoute = NameYourDeviceRoute(internalUrl, "test_auth_code")
        val stagedServerId = 42
        val restoredServer = Server(
            id = 9,
            _name = "Home",
            nameOverride = "My Home",
            listOrder = 2,
            deviceName = "Old Pixel",
            connection = ServerConnectionInfo(
                externalUrl = "https://home.example.com",
                internalUrl = internalUrl,
                cloudUrl = "https://old.ui.nabu.casa",
                useCloud = false,
                internalSsids = listOf("HomeWifi"),
                internalEthernet = true,
                internalVpn = false,
                prioritizeInternal = true,
                allowInsecureConnection = false,
            ),
            session = ServerSessionInfo(),
            user = ServerUserInfo(id = "user-123"),
        )
        val newSession = ServerSessionInfo(
            accessToken = "new-access",
            refreshToken = "new-refresh",
            tokenExpiration = 9999L,
            tokenType = "Bearer",
            installId = "new-install",
        )
        val registeredStagedServer = Server(
            id = stagedServerId,
            _name = "Home",
            deviceName = "Old Pixel",
            connection = ServerConnectionInfo(
                externalUrl = internalUrl,
                webhookId = "new-webhook",
                cloudhookUrl = "https://hooks.nabu.casa/new",
                cloudUrl = "https://new.ui.nabu.casa",
                useCloud = true,
                secret = "new-secret",
            ),
            session = newSession,
            user = ServerUserInfo(id = "user-123", name = "Erwin"),
        )
        val updatedServers = mutableListOf<Server>()
        coEvery { serverManager.findRestorableServer(internalUrl) } returns restoredServer
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = internalUrl,
                authorizationCode = internalRoute.authCode,
                allowInsecureConnection = null,
            )
        } returns TemporaryServer(
            externalUrl = internalUrl,
            allowInsecureConnection = null,
            session = newSession,
        )
        coEvery { serverManager.addServer(any()) } returns stagedServerId
        coEvery { integrationRepository.registerDevice(any()) } just Runs
        coEvery { serverManager.getServer(stagedServerId) } returns registeredStagedServer
        coEvery {
            serverManager.findVerifiedRestorableServer(
                url = internalUrl,
                userId = "user-123",
                cloudUrl = "https://new.ui.nabu.casa",
            )
        } returns restoredServer
        coEvery { serverManager.updateServer(capture(updatedServers)) } just Runs

        val restoredViewModel = NameYourDeviceViewModel(
            internalRoute,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
        advanceUntilIdle()

        turbineScope {
            val navEvents = restoredViewModel.navigationEventsFlow.testIn(backgroundScope)

            restoredViewModel.onSaveClick()
            advanceUntilIdle()

            val event = navEvents.awaitItem()
            assertTrue(event is NameYourDeviceNavigationEvent.DeviceNameSaved)
            val savedEvent = event as NameYourDeviceNavigationEvent.DeviceNameSaved
            assertEquals(9, savedEvent.serverId)
            assertTrue(savedEvent.isRestored)
        }

        coVerify(exactly = 1) { serverManager.addServer(any()) }
        coVerify(exactly = 1) { serverManager.removeServer(stagedServerId) }
        coVerify(exactly = 0) { serverManager.removeServer(9) }
        coVerify(exactly = 1) { serverManager.activateServer(9) }
        assertEquals(1, updatedServers.size)
        val committed = updatedServers.single()
        assertEquals(9, committed.id)
        assertEquals("My Home", committed.nameOverride)
        assertEquals(2, committed.listOrder)
        assertEquals(newSession, committed.session)
        val merged = committed.connection
        assertEquals("https://home.example.com", merged.externalUrl)
        assertEquals(internalUrl, merged.internalUrl)
        assertEquals("new-webhook", merged.webhookId)
        assertEquals("https://new.ui.nabu.casa", merged.cloudUrl)
        assertFalse(merged.useCloud)
        assertEquals(listOf("HomeWifi"), merged.internalSsids)
        assertEquals(true, merged.internalEthernet)
        assertEquals(false, merged.internalVpn)
        assertTrue(merged.prioritizeInternal)
        // Saved allowInsecureConnection=false must never be weakened to null on HTTP reauth
        assertEquals(false, merged.allowInsecureConnection)
    }

    @Test
    fun `Given unverified server identity on same origin when onSaveClick then keeps fresh server without merging restored endpoints`() = runTest {
        val stagedServerId = 42
        val restoredServer = createServer(serverId = 9).copy(
            deviceName = "Old Pixel",
            user = ServerUserInfo(id = "old-instance-user"),
        )
        val registeredStagedServer = createServer(serverId = stagedServerId).copy(
            user = ServerUserInfo(id = "different-instance-user"),
        )
        coEvery { serverManager.findRestorableServer(route.url) } returns restoredServer
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns createTemporaryServer()
        coEvery { serverManager.addServer(any()) } returns stagedServerId
        coEvery { integrationRepository.registerDevice(any()) } just Runs
        coEvery { serverManager.getServer(stagedServerId) } returns registeredStagedServer
        coEvery {
            serverManager.findVerifiedRestorableServer(route.url, "different-instance-user", null)
        } returns null

        val restoredViewModel = NameYourDeviceViewModel(
            route,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
        advanceUntilIdle()

        turbineScope {
            val navEvents = restoredViewModel.navigationEventsFlow.testIn(backgroundScope)

            restoredViewModel.onSaveClick()
            advanceUntilIdle()

            val event = navEvents.awaitItem() as NameYourDeviceNavigationEvent.DeviceNameSaved
            assertEquals(stagedServerId, event.serverId)
            assertFalse(event.isRestored)
        }

        coVerify(exactly = 0) { serverManager.updateServer(any()) }
        coVerify(exactly = 0) { serverManager.removeServer(any()) }
        coVerify(exactly = 1) { serverManager.activateServer(stagedServerId) }
    }

    @Test
    fun `Given preserved restorable server when registerDevice fails then removes only staging server and leaves restored server untouched`() = runTest {
        val stagedServerId = 42
        val restoredServer = createServer(serverId = 9).copy(deviceName = "Old Pixel")
        val newSession = ServerSessionInfo(accessToken = "new-access", refreshToken = "new-refresh")
        coEvery { serverManager.findRestorableServer(route.url) } returns restoredServer
        coEvery {
            serverRegistrationRepository.registerAuthorizationCode(
                url = route.url,
                authorizationCode = route.authCode,
                allowInsecureConnection = null,
            )
        } returns createTemporaryServer().copy(session = newSession)
        coEvery { serverManager.addServer(any()) } returns stagedServerId
        coEvery { integrationRepository.registerDevice(any()) } throws RuntimeException("Network error")
        coEvery { authenticationRepository.revokeSession() } just Runs

        val restoredViewModel = NameYourDeviceViewModel(
            route,
            serverManager,
            serverRegistrationRepository,
            appVersion,
            messagingTokenProvider,
            defaultName = DEFAULT_DEVICE_NAME,
        )
        advanceUntilIdle()

        turbineScope {
            val navEvents = restoredViewModel.navigationEventsFlow.testIn(backgroundScope)

            restoredViewModel.onSaveClick()
            advanceUntilIdle()

            assertError(navEvents.awaitItem(), commonR.string.webview_error)
        }

        coVerify(exactly = 1) { authenticationRepository.revokeSession() }
        coVerify(exactly = 1) { serverManager.removeServer(stagedServerId) }
        coVerify(exactly = 0) { serverManager.updateServer(any()) }
        coVerify(exactly = 0) { serverManager.removeServer(9) }
    }

    private fun assertError(event: NameYourDeviceNavigationEvent, expectedResId: Int) {
        assertTrue(event is NameYourDeviceNavigationEvent.Error)
        assertEquals(expectedResId, (event as NameYourDeviceNavigationEvent.Error).messageRes)
    }
}
