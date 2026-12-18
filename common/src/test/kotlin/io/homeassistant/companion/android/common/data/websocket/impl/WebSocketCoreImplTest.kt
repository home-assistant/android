package io.homeassistant.companion.android.common.data.websocket.impl

import app.cash.turbine.test
import app.cash.turbine.turbineScope
import io.homeassistant.companion.android.common.data.authentication.AuthenticationRepository
import io.homeassistant.companion.android.common.data.authentication.AuthorizationException
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.SubscriptionReconnectPolicy
import io.homeassistant.companion.android.common.data.websocket.WebSocketRequest
import io.homeassistant.companion.android.common.data.websocket.WebSocketState
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES
import io.homeassistant.companion.android.common.data.websocket.impl.WebSocketConstants.SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS
import io.homeassistant.companion.android.common.data.websocket.impl.entities.CompressedStateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.MessageSocketResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StateChangedEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcCandidate
import io.homeassistant.companion.android.common.data.websocket.impl.entities.WebRtcEvent
import io.homeassistant.companion.android.common.util.MapAnySerializer
import io.homeassistant.companion.android.common.util.kotlinJsonMapper
import io.homeassistant.companion.android.database.server.Server
import io.homeassistant.companion.android.database.server.ServerConnectionInfo
import io.homeassistant.companion.android.database.server.ServerSessionInfo
import io.homeassistant.companion.android.database.server.ServerUserInfo
import io.mockk.MockKAnswerScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import io.mockk.verifyOrder
import java.io.IOException
import kotlin.math.sin
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertNotNull
import org.junit.jupiter.api.assertNull
import org.junit.jupiter.api.fail
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/**
 * Number of events filling every buffer between a subscription and its collector (64 elements each
 * for a default buffered channel, the callbackFlow and the shared flow), so delivering them would
 * suspend if the core waited for the collector.
 */
private const val MANY_EVENTS = 400
private const val WIFI_NETWORK = 100L
private const val MOBILE_NETWORK = 101L

@OptIn(ExperimentalCoroutinesApi::class)
class WebSocketCoreImplTest {
    private lateinit var mockOkHttpClient: OkHttpClient
    private lateinit var mockConnection: WebSocket
    private lateinit var mockAuthenticationRepository: AuthenticationRepository
    private lateinit var webSocketCore: WebSocketCoreImpl
    private lateinit var webSocketListener: WebSocketListener

    /**
     * Computes a deterministic delay based on the index using a sine function.
     * Returns a delay that is always positive but non linear for concurrent test scenarios.
     * Values are between 5 and 25.
     */
    private fun deterministicDelay(index: Long): Long = ((sin(index.toDouble()) + 1.5) * 10).toLong()

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    private fun TestScope.setupServer(
        url: String = "https://io.ha",
        backgroundScope: CoroutineScope = this.backgroundScope,
        urlFlow: Flow<UrlState>? = null,
        activeNetworks: Flow<Long> = emptyFlow(),
    ) {
        mockOkHttpClient = mockk<OkHttpClient>(relaxed = true)
        val mockServerManager = mockk<ServerManager>(relaxed = true)
        mockAuthenticationRepository = mockk<AuthenticationRepository>(relaxed = true)
        val mockConnectionStateProvider = mockk<ServerConnectionStateProvider>(relaxed = true)

        val testServerId = 1
        val testServer = Server(
            id = testServerId,
            _name = "Test Server",
            connection = ServerConnectionInfo(
                externalUrl = url,
            ),
            session = ServerSessionInfo(),
            user = ServerUserInfo(),
        )

        mockConnection = mockk(relaxed = true)
        coEvery { mockServerManager.getServer(any<Int>()) } returns testServer
        coEvery { mockServerManager.authenticationRepository(testServerId) } returns mockAuthenticationRepository
        coEvery { mockServerManager.connectionStateProvider(testServerId) } returns mockConnectionStateProvider
        coEvery { mockAuthenticationRepository.retrieveAccessToken() } returns "mock_access_token"
        // Use OkHttp's URL parsing to normalize URLs (adds trailing slash) like the real implementation
        val parsedUrl = url.takeIf { it.startsWith("http") }?.toHttpUrlOrNull()?.toUrl()
        every { mockConnectionStateProvider.urlFlow() } returns (urlFlow ?: flowOf(UrlState.HasUrl(parsedUrl)))
        // The implementation use a background scope to properly handle async messages, to not block the test
        // we are injecting a background scope to properly control it within the tests, the scope will close itself at the end of the test
        webSocketCore = WebSocketCoreImpl(
            mockOkHttpClient,
            mockServerManager,
            testServerId,
            this,
            backgroundScope,
            activeNetworks = activeNetworks,
        )
        every { mockOkHttpClient.newWebSocket(any(), any()) } answers { newConnection() }
    }

    /** Each socket has its own listener: keeps the one of the socket being created, to drive that socket. */
    private fun MockKAnswerScope<WebSocket, WebSocket>.newConnection(): WebSocket {
        webSocketListener = secondArg()
        return mockConnection
    }

    private fun prepareAuthenticationAnswer(
        haVersion: String = "2025.4.1",
        successfulAuth: Boolean = true,
    ) {
        // Simulate that the server receive the auth message and answer that it is accepted
        every {
            mockConnection.send(
                match<String> { message ->
                    message.contains(""""type":"auth"""") &&
                        message.contains(""""access_token":"mock_access_token"""")
                },
            )
        } answers {
            // In real OkHttp onOpen comes asynchronously; the connection is not Active before the authentication
            webSocketListener.onOpen(mockConnection, mockk(relaxed = true))
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
            webSocketListener.onMessage(
                mockConnection,
                """{"type":"${if (successfulAuth) "auth_ok" else "auth_invalid"}","ha_version":"$haVersion"}""",
            )
            true
        }
    }

    private fun mockResultSuccessForId(id: Long) {
        every { mockConnection.send(match<String> { it.contains(""""id":$id""") }) } answers {
            webSocketListener.onMessage(
                mockConnection,
                """{"id":$id,"type":"result","success":true,"result":{}}""",
            )
            true
        }
    }

    /** Runs the pending coroutines, so the subscription of a Flow that just got collected starts on the server. */
    private fun TestScope.establishSubscription() = runCurrent()

    private fun mockPongAnswer() {
        every { mockConnection.send(match<String> { it.contains(""""type":"ping"""") }) } answers {
            val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
            webSocketListener.onMessage(mockConnection, """{"id":$id,"type":"pong"}""")
            true
        }
    }

    private fun sendStateChangedEvent(subscriptionId: Long, entityId: String) {
        webSocketListener.onMessage(
            mockConnection,
            """{"id":$subscriptionId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"$entityId"}}}""",
        )
    }

    private fun closeConnection() {
        webSocketListener.onClosed(mockConnection, 1000, "test")
    }

    private fun mockCancelTriggersOnFailure() {
        every { mockConnection.cancel() } answers {
            webSocketListener.onFailure(mockConnection, IOException("Canceled"), null)
        }
    }

    @Nested
    inner class Connect {
        @ParameterizedTest
        @ValueSource(strings = ["", "htt://io.ha", "ws://io.ha", "wss://io.ha"])
        fun `Given invalid url When connect is invoked Then it returns false and connection state is Inactive`(
            url: String,
        ) = runTest {
            setupServer(url)

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given no URL When connect is invoked Then it returns false and connection state is Inactive`() = runTest {
            val serverManager = mockk<ServerManager>(relaxed = true)
            val mockConnectionStateProvider = mockk<ServerConnectionStateProvider>(relaxed = true)
            coEvery { serverManager.connectionStateProvider(1) } returns mockConnectionStateProvider
            coEvery { mockConnectionStateProvider.urlFlow() } returns flowOf(UrlState.HasUrl(null))

            val webSocketCore = WebSocketCoreImpl(
                okHttpClient = mockk(),
                serverManager = serverManager,
                serverId = 1,
            )

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given InsecureState When connect is invoked Then it returns false and connection state is Inactive`() = runTest {
            val serverManager = mockk<ServerManager>(relaxed = true)
            val mockConnectionStateProvider = mockk<ServerConnectionStateProvider>(relaxed = true)
            coEvery { serverManager.connectionStateProvider(1) } returns mockConnectionStateProvider
            coEvery { mockConnectionStateProvider.urlFlow() } returns flowOf(UrlState.InsecureState)

            val webSocketCore = WebSocketCoreImpl(
                okHttpClient = mockk(),
                serverManager = serverManager,
                serverId = 1,
            )

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given failure to send auth message after socket creation When connect is invoked Then it returns false and connection state is Inactive`() = runTest {
            setupServer()
            every { mockConnection.send(any<String>()) } returns false
            // When cancel is called after send fails, trigger onFailure to clean up state
            mockCancelTriggersOnFailure()

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given failure at socket creation When connect is invoked Then it returns false and connection state is Inactive`() = runTest {
            setupServer()
            // Simulate a failure while creating the socket
            every { mockOkHttpClient.newWebSocket(any(), any()) } throws IllegalStateException()

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @ParameterizedTest
        @ValueSource(strings = ["http://io.ha", "https://io.ha", "http://192.168.0.42:8123", "https://192.168.0.42:8123"])
        fun `Given valid url When connect is invoked Then it returns true and connection state is Active`(
            url: String,
        ) = runTest {
            setupServer(url)
            prepareAuthenticationAnswer()

            val result = webSocketCore.connect()
            assertTrue(result)
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given invalid authentication When connect is invoked Then it returns false and connection state is Unauthorized`() = runTest {
            setupServer()
            prepareAuthenticationAnswer(successfulAuth = false)

            val result = webSocketCore.connect()

            assertFalse(result)
            assertEquals(WebSocketState.Unauthorized, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an access token that cannot be retrieved When connect is invoked Then it returns false and connection state is Inactive`() = runTest {
            setupServer()
            // Thrown for a rejected refresh token, but also when the URL or the server is temporarily unavailable
            coEvery { mockAuthenticationRepository.retrieveAccessToken() } throws AuthorizationException()

            assertFalse(webSocketCore.connect())

            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
            verify(exactly = 0) { mockOkHttpClient.newWebSocket(any(), any()) }
        }

        @Test
        fun `Given a valid configuration for 2023 1 1 server When connect is invoked Then it returns true, sends the supported_features message, and connection state is Active`() = runTest {
            setupServer()
            prepareAuthenticationAnswer("2023.1.1")

            val result = webSocketCore.connect()
            assertTrue(result)

            coVerify {
                mockConnection.send(
                    kotlinJsonMapper.encodeToString<Map<String, Any>>(
                        MapAnySerializer,
                        mapOf(
                            "type" to "supported_features",
                            // Should be the first message
                            "id" to 1,
                            "features" to mapOf(
                                "coalesce_messages" to 1,
                            ),
                        ),
                    ),
                )
            }
            // auth and supported_features
            coVerify(exactly = 2) { mockConnection.send(any<String>()) }
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given a valid configuration for 2020 1 1 server When connect is invoked Then it returns true and connection state is Active`() = runTest {
            setupServer()
            prepareAuthenticationAnswer("2020.1.1")

            val result = webSocketCore.connect()

            assertTrue(result)
            // auth
            coVerify(exactly = 1) { mockConnection.send(any<String>()) }
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an Active connection When URL changes to a different URL Then it cancels the connection`() = runTest {
            val urlStateFlow = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urlStateFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            mockCancelTriggersOnFailure()

            assertTrue(webSocketCore.connect())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            urlStateFlow.value = UrlState.HasUrl("https://new.io.ha".toHttpUrlOrNull()?.toUrl())
            runCurrent()

            verify { mockConnection.cancel() }
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an Active connection When state changes to InsecureState Then it cancels without attempt to create a new socket`() = runTest {
            val urlStateFlow = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urlStateFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            mockCancelTriggersOnFailure()

            assertTrue(webSocketCore.connect())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            var reconnectAttempts = false
            every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                reconnectAttempts = true
                newConnection()
            }

            urlStateFlow.value = UrlState.InsecureState
            runCurrent()

            verify { mockConnection.cancel() }
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
            assertFalse(reconnectAttempts)
        }

        @Test
        fun `Given an Active connection When URL emits the same value Then it does not cancel the connection`() = runTest {
            val initialUrl = "https://io.ha".toHttpUrlOrNull()?.toUrl()
            val urlStateFlow = MutableStateFlow<UrlState>(UrlState.HasUrl(initialUrl))
            setupServer(urlFlow = urlStateFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()

            assertTrue(webSocketCore.connect())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            // Emit the same URL again
            urlStateFlow.value = UrlState.HasUrl(initialUrl)
            advanceUntilIdle()

            verify(exactly = 0) { mockConnection.cancel() }
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            // Clean up by closing the connection to stop the URL observer
            closeConnection()
            advanceUntilIdle()
        }

        @Test
        fun `Given an Active connection When the active network switches Then it cancels the connection`() = runTest {
            val activeNetworks = MutableStateFlow(WIFI_NETWORK)
            setupServer(backgroundScope = backgroundScope, activeNetworks = activeNetworks)
            prepareAuthenticationAnswer()
            mockCancelTriggersOnFailure()

            assertTrue(webSocketCore.connect())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            activeNetworks.value = MOBILE_NETWORK
            runCurrent()

            verify { mockConnection.cancel() }
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an Active connection When the active network does not switch Then it keeps the connection`() = runTest {
            setupServer(backgroundScope = backgroundScope, activeNetworks = MutableStateFlow(WIFI_NETWORK))
            prepareAuthenticationAnswer()

            assertTrue(webSocketCore.connect())
            advanceUntilIdle()

            verify(exactly = 0) { mockConnection.cancel() }
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            closeConnection()
            advanceUntilIdle()
        }

        @Test
        fun `Given URL flow completes without emitting before connection established When connect is invoked Then it returns false`() = runTest {
            setupServer(urlFlow = emptyFlow())

            val result = webSocketCore.connect()

            assertFalse(result)
        }

        @Test
        fun `Given no connection When multiple connect calls are made Then only one connection is created`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()

            // Launch multiple connect calls concurrently
            val jobs = (1..50).map { i ->
                async {
                    delay(deterministicDelay(i.toLong()))
                    webSocketCore.connect()
                }
            }

            // Wait for all to complete
            val results = jobs.awaitAll()

            // All should succeed
            assertTrue(results.all { it })

            // Only one WebSocket should be created
            verify(exactly = 1) { mockOkHttpClient.newWebSocket(any(), any()) }
        }

        @Test
        fun `Given URL changes to null while authenticating When connect in progress Then it fails connection`() = runTest {
            val url1 = "https://first.url".toHttpUrlOrNull()?.toUrl()
            val urlFlow = MutableStateFlow<UrlState>(UrlState.HasUrl(url1))
            setupServer(urlFlow = urlFlow, backgroundScope = backgroundScope)

            // Auth message sent but don't respond - URL changes to null during auth
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } answers {
                urlFlow.value = UrlState.HasUrl(null)
                runCurrent()
                true
            }
            mockCancelTriggersOnFailure()

            val result = webSocketCore.connect()

            assertFalse(result, "Should fail when URL becomes null during auth")
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given InsecureState while authenticating When connect in progress Then it fails connection`() = runTest {
            val url1 = "https://first.url".toHttpUrlOrNull()?.toUrl()
            val urlFlow = MutableStateFlow<UrlState>(UrlState.HasUrl(url1))
            setupServer(urlFlow = urlFlow, backgroundScope = backgroundScope)

            // Auth message sent but don't respond - state changes to InsecureState during auth
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } answers {
                urlFlow.value = UrlState.InsecureState
                runCurrent()
                true
            }
            mockCancelTriggersOnFailure()

            val result = webSocketCore.connect()

            assertFalse(result, "Should fail when state becomes InsecureState during auth")
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given network failure after auth sent When onFailure called Then connect fails gracefully`() = runTest {
            setupServer()

            // Auth message sent successfully
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns true

            // Start connecting
            val connectJob = async { webSocketCore.connect() }
            runCurrent()

            // Network fails after auth was sent (async, as in real OkHttp)
            webSocketListener.onFailure(mockConnection, IOException("Network error"), null)
            runCurrent()

            assertFalse(connectJob.await())
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given repeated authentication failures When each attempt ends Then its URL observer is removed`() = runTest {
            val urls = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urls)
            prepareAuthenticationAnswer(successfulAuth = false)
            repeat(2) {
                assertFalse(webSocketCore.connect())
                runCurrent()
                assertEquals(0, urls.subscriptionCount.value)
            }

            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            assertEquals(1, urls.subscriptionCount.value)
            webSocketCore.shutdown()
            runCurrent()
            assertEquals(0, urls.subscriptionCount.value)
        }

        @Test
        fun `Given auth timeout When 30 seconds pass without auth response Then connect fails`() = runTest {
            setupServer()

            // Auth message sent but never responds
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns true
            mockCancelTriggersOnFailure()

            val result = webSocketCore.connect()

            assertFalse(result, "Should fail after auth timeout")
            verify { mockConnection.cancel() }
        }

        @Test
        fun `Given auth fails When reconnecting with valid auth Then it connects`() = runTest {
            setupServer()
            mockCancelTriggersOnFailure()

            // First connect: auth fails
            prepareAuthenticationAnswer(successfulAuth = false)

            val firstResult = webSocketCore.connect()
            assertFalse(firstResult)
            assertEquals(WebSocketState.Unauthorized, webSocketCore.getConnectionState())

            // Wait for cleanup coroutine to clear the connection state
            advanceUntilIdle()

            // Second connect should be able to try again
            prepareAuthenticationAnswer(successfulAuth = true)

            val secondResult = webSocketCore.connect()
            assertTrue(secondResult)
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            closeConnection()
        }

        @Test
        fun `Given an authentication timeout When its socket fails during the next connect Then the next connect succeeds`() = runTest {
            setupServer()
            // Auth message sent but never answered
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns true

            assertFalse(webSocketCore.connect())
            val timedOutListener = webSocketListener

            val connectAttempt = async { webSocketCore.connect() }
            runCurrent()
            // OkHttp reports the cancellation of the timed out socket late
            timedOutListener.onFailure(mockConnection, IOException("Canceled"), null)
            runCurrent()

            webSocketListener.onOpen(mockConnection, mockk(relaxed = true))
            webSocketListener.onMessage(mockConnection, """{"type":"auth_ok","ha_version":"2025.4.1"}""")

            assertTrue(connectAttempt.await())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given a handshake waiting for its answer When the server closes the socket Then connect fails without waiting for the timeout`() = runTest {
            setupServer()
            // Auth message sent but never answered
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns true

            val connectAttempt = async { webSocketCore.connect() }
            runCurrent()
            webSocketListener.onClosed(mockConnection, 1000, "")
            runCurrent()

            assertTrue(connectAttempt.isCompleted)
            assertFalse(connectAttempt.await())
            assertEquals(0, testScheduler.currentTime)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @ParameterizedTest
        @ValueSource(strings = ["auth_ok", "auth_invalid"])
        fun `Given a timed out handshake When its answer arrives during the next connect Then the next connect ignores it and waits for its own answer`(
            lateAnswer: String,
        ) = runTest {
            setupServer()
            // Auth message sent but never answered
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns true

            assertFalse(webSocketCore.connect())
            val timedOutListener = webSocketListener

            val connectAttempt = async { webSocketCore.connect() }
            runCurrent()
            timedOutListener.onMessage(mockConnection, """{"type":"$lateAnswer","ha_version":"2025.4.1"}""")
            runCurrent()

            assertFalse(connectAttempt.isCompleted)
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

            webSocketListener.onMessage(mockConnection, """{"type":"auth_ok","ha_version":"2025.4.1"}""")
            assertTrue(connectAttempt.await())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given a replaced connection When the old socket gets a close frame Then it is answered and the new connection stays Active`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            val oldListener = webSocketListener

            webSocketCore.shutdown()
            runCurrent()
            assertTrue(webSocketCore.connect())

            oldListener.onClosing(mockConnection, 1001, "Session removed from app.")
            runCurrent()

            verify(exactly = 1) { mockConnection.close(1000, null) }
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given a replaced connection When the old socket closes late Then the new connection stays usable`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            val oldListener = webSocketListener

            webSocketCore.shutdown()
            runCurrent()
            assertTrue(webSocketCore.connect())

            oldListener.onClosed(mockConnection, 1001, "Session removed from app.")
            oldListener.onFailure(mockConnection, IOException("Broken pipe"), null)
            runCurrent()

            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
            // supported_features of each connection took the ids 1 and 2
            mockResultSuccessForId(3)
            assertNotNull(webSocketCore.sendMessage(mapOf("type" to "test")))
        }
    }

    @Nested
    inner class SendMessage {
        @Test
        fun `Given an Active connection that responds to a request When sendMessage is invoked Then it returns a socketResponse and removes the Active message`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            val request = mapOf("type" to "test")
            val expectedMessageSent = kotlinJsonMapper.encodeToString<Map<String, Any>>(MapAnySerializer, request.plus("id" to 2))

            mockResultSuccessForId(2)

            val response = webSocketCore.sendMessage(request)

            coVerify { mockConnection.send(expectedMessageSent) }
            assertNotNull(response)
            assertEquals(2, response.id)
            assertTrue(response is MessageSocketResponse)
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given an Active connection that does not respond within timeout When sendMessage is invoked Then it returns null`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            val request = mapOf("type" to "test")
            val expectedMessageSent = kotlinJsonMapper.encodeToString<Map<String, Any>>(MapAnySerializer, request.plus("id" to 2))

            val response = webSocketCore.sendMessage(request)

            coVerify { mockConnection.send(expectedMessageSent) }
            assertNull(response)
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a not connected connection When sendMessage is invoked Then it reconnects`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()

            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

            webSocketCore.sendMessage(mapOf("type" to "test"))

            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an invalid url  When sendMessage is invoked Then it returns null and connection state is Inactive`() = runTest {
            setupServer("an invalid url ")

            assertNull(webSocketCore.sendMessage(mapOf("type" to "test")))
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given a socket closing whose end is not handled yet When sendMessage is invoked Then it is answered on a new connection`() = runTest {
            // A standard dispatcher of its own: the end of the connection is only handled when asked to
            val background = TestScope(StandardTestDispatcher())
            fun runAll() = repeat(5) {
                background.runCurrent()
                runCurrent()
            }
            setupServer(backgroundScope = background)
            prepareAuthenticationAnswer()
            val connected = async { webSocketCore.connect() }
            runAll()
            assertTrue(connected.await())

            webSocketListener.onClosing(mockConnection, 1000, "")
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

            mockResultSuccessForId(3)
            val response = async { webSocketCore.sendMessage(mapOf("type" to "message")) }
            // The sender asks for the connection before its end is handled
            runCurrent()
            runAll()

            assertNotNull(response.await())
            verify(exactly = 2) { mockOkHttpClient.newWebSocket(any(), any()) }
        }

        @Test
        fun `Given a disconnection When sendMessage is invoked Then it returns null`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            every { mockConnection.send(any<String>()) } answers {
                closeConnection()
                true
            }

            assertNull(webSocketCore.sendMessage(mapOf("type" to "test")))
        }

        @Test
        fun `Given an Active connection waiting for response When sendMessage coroutine is cancelled Then message is removed from activeMessages`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Don't mock response so sendMessage hangs waiting for it
            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } returns true

            // Start sendMessage in a cancellable coroutine
            val sendJob = async {
                webSocketCore.sendMessage(mapOf("type" to "test"))
            }
            runCurrent()

            // Message should be in activeMessages while waiting for response
            assertEquals(1, webSocketCore.activeMessages.size)
            assertTrue(webSocketCore.activeMessages.containsKey(2L))

            // Cancel the sendMessage coroutine
            sendJob.cancel(CancellationException("Test cancellation"))
            runCurrent()

            // Message should be removed from activeMessages after cancellation
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given reconnection to a closed connection When sendMessage is invoked Then the unique ID is not reset`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // use a big number so we don't mistake when asserting while counting for message of the auth flow
            repeat(5) {
                webSocketCore.sendMessage(mapOf("type" to "test"))
            }
            advanceUntilIdle()

            closeConnection()
            runCurrent()

            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
            assertTrue(webSocketCore.activeMessages.isEmpty())

            assertTrue(webSocketCore.connect())
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())

            val request = slot<String>()
            every { mockConnection.send(capture(request)) } answers { true }

            webSocketCore.sendMessage(mapOf("type" to "test"))
            advanceUntilIdle()

            // We sent 1 supported_features message then 5 messages then 1 supported_features message then 1 message
            assertTrue(request.captured.contains(""""id":8"""))
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given an Active connection When multiple sendMessage calls are made concurrently Then messages are serialized in order`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            val sentMessages = mutableListOf<String>()
            every { mockConnection.send(match<String> { it.contains(""""type":"test"""") }) } answers {
                sentMessages.add(firstArg())
                // Simulate response for each message
                val id = Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong()
                if (id != null) {
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":true,"result":{}}""",
                    )
                } else {
                    fail { "Missing id" }
                }
                true
            }

            // Launch multiple sendMessage calls concurrently
            val nbMessages = 50
            val jobs = (1..nbMessages).map { i ->
                async {
                    delay(deterministicDelay(i.toLong()))
                    webSocketCore.sendMessage(mapOf("type" to "test", "value" to i))
                }
            }

            // Wait for all to complete
            jobs.awaitAll()
            advanceUntilIdle()

            // Verify all messages were sent
            assertEquals(nbMessages, sentMessages.size)

            // Verify IDs are sequential (starting from 2, after supported_features which is 1)
            val ids = sentMessages.map { msg ->
                Regex(""""id":(\d+)""").find(msg)?.groupValues?.get(1)?.toLong()
            }
            assertEquals((2L..51L).toList(), ids)

            // Verify the "value" field is NOT in sequential order (proving async execution)
            val values = sentMessages.map { msg ->
                Regex(""""value":(\d+)""").find(msg)?.groupValues?.get(1)?.toInt()
            }
            // Values should contain all 1..50 but NOT in order (due to random delays)
            assertEquals((1..50).toSet(), values.toSet())
            assertNotEquals((1..50).toList(), values, "Values should not be in sequential order - async execution should shuffle them")
        }

        @Test
        fun `Given a message waiting for response When response arrives after timeout Then it is handled gracefully`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } returns true

            // Use a short timeout for the test
            val timeout = 5.seconds
            val sendJob = async {
                webSocketCore.sendMessage(WebSocketRequest(mapOf("type" to "test"), timeout))
            }
            runCurrent()

            // Message should be in activeMessages while waiting
            assertEquals(1, webSocketCore.activeMessages.size)

            // Advance time but not past timeout - should still be waiting
            advanceTimeBy(timeout.minus(1.seconds))
            assertFalse(sendJob.isCompleted, "Should still be waiting before timeout")
            assertEquals(1, webSocketCore.activeMessages.size)

            // Advance past timeout
            advanceTimeBy(2.seconds)
            assertTrue(sendJob.isCompleted, "Should complete after timeout")

            val response = sendJob.await()
            assertNull(response)
            // activeMessages should be cleaned up after timeout
            assertTrue(webSocketCore.activeMessages.isEmpty())

            // Now send a late response - should not cause any issues
            webSocketListener.onMessage(
                mockConnection,
                """{"id":2,"type":"result","success":true,"result":{}}""",
            )
            advanceUntilIdle()

            // Should still be empty
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a message waiting for response When response arrives after cancel Then it is handled gracefully`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } returns true

            // Use a short timeout for the test
            val timeout = 5.seconds
            val sendJob = async {
                webSocketCore.sendMessage(WebSocketRequest(mapOf("type" to "test"), timeout))
            }
            runCurrent()

            // Message should be in activeMessages while waiting
            assertEquals(1, webSocketCore.activeMessages.size)

            // Advance time but not past timeout - should still be waiting
            advanceTimeBy(timeout.minus(1.seconds))
            assertFalse(sendJob.isCompleted, "Should still be waiting before timeout")
            assertEquals(1, webSocketCore.activeMessages.size)

            sendJob.cancel()
            runCurrent()

            // activeMessages should be cleaned up after canceling
            assertTrue(webSocketCore.activeMessages.isEmpty())

            // Now send a late response - should not cause any issues
            webSocketListener.onMessage(
                mockConnection,
                """{"id":2,"type":"result","success":true,"result":{}}""",
            )
            advanceUntilIdle()

            // Should still be empty
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given connection becomes null during send When sendMessage is invoked Then it returns null`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Close connection when trying to send
            every { mockConnection.send(match<String> { it.contains(""""type":"test"""") }) } answers {
                closeConnection()
                true
            }

            val response = webSocketCore.sendMessage(mapOf("type" to "test"))

            assertNull(response)
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a message received response When duplicate response arrives Then warning is logged and no crash occurs`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // First response
            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } answers {
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":2,"type":"result","success":true,"result":{}}""",
                )
                true
            }

            val response = webSocketCore.sendMessage(mapOf("type" to "test"))
            assertNotNull(response)
            advanceUntilIdle()

            // activeMessages should be cleaned up
            assertTrue(webSocketCore.activeMessages.isEmpty())

            // Send duplicate response - should be handled gracefully
            webSocketListener.onMessage(
                mockConnection,
                """{"id":2,"type":"result","success":true,"result":{"duplicate":true}}""",
            )
            advanceUntilIdle()

            // still empty
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given sendMessage called while authenticating When auth not complete Then it waits for auth and sends`() = runTest {
            setupServer()

            // Auth message sent but delayed response
            every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } answers {
                webSocketListener.onOpen(mockConnection, mockk(relaxed = true))
                // Don't complete auth immediately - will be completed later
                true
            }

            // Start connect but don't complete auth
            val connectJob = async { webSocketCore.connect() }
            runCurrent()

            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

            // Try to send a message while authenticating - this should wait
            val sendJob = async {
                webSocketCore.sendMessage(mapOf("type" to "test"))
            }
            runCurrent()

            // Neither should be complete yet
            assertFalse(connectJob.isCompleted, "Connect should still be waiting for auth")
            assertFalse(sendJob.isCompleted, "Send should wait for connection")

            // Now complete auth
            mockResultSuccessForId(2)
            webSocketListener.onMessage(
                mockConnection,
                """{"type":"auth_ok","ha_version":"2025.4.1"}""",
            )
            advanceUntilIdle()

            // Both should complete now
            assertTrue(connectJob.await())
            assertNotNull(sendJob.await())
        }

        @Test
        fun `Given pending simple messages When connection closes during URL change Then they complete with exception`() = runTest {
            val urlFlow = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urlFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Don't respond to messages so they stay pending
            every { mockConnection.send(match<String> { it.contains(""""type":"test"""") }) } returns true
            mockCancelTriggersOnFailure()

            // Start a message that won't get a response
            val sendJob = async {
                webSocketCore.sendMessage(mapOf("type" to "test"))
            }
            runCurrent()

            // Message should be pending
            assertEquals(1, webSocketCore.activeMessages.size)

            // Change URL to trigger disconnect
            urlFlow.value = UrlState.HasUrl("https://new.url".toHttpUrlOrNull()?.toUrl())
            advanceUntilIdle()

            // Message should complete with null (due to exception)
            val result = sendJob.await()
            assertNull(result, "Pending message should return null when connection closes")
            assertTrue(webSocketCore.activeMessages.isEmpty(), "Active messages should be cleared")
        }
    }

    @Nested
    inner class SendBytes {
        @Test
        fun `Given an Active connection When sendBytes is invoked Then it returns the connection send result`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            suspend fun assertSendBytes(success: Boolean) {
                every { mockConnection.send(any<ByteString>()) } returns success
                val result = webSocketCore.sendBytes(byteArrayOf(1, 2, 3))
                assertEquals(success, result)
            }

            assertSendBytes(true)
            assertSendBytes(false)
        }

        @Test
        fun `Given a not connected connection When sendBytes is invoked Then it reconnects`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()

            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

            webSocketCore.sendBytes(byteArrayOf(1, 2, 3))

            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given an invalid url When sendBytes is invoked Then it returns false and connection state is Inactive`() = runTest {
            setupServer("an invalid url ")

            assertFalse(webSocketCore.sendBytes(byteArrayOf(1, 2, 3)))
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }
    }

    @Nested
    inner class SubscribeTo {
        @Test
        fun `Given a connection When subscribeTo is invoked but the message is not sent properly Then its flow completes without event and the message is removed from activeMessages`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()

            webSocketCore.subscribeTo<String>(
                "test",
                mapOf("testSubscription" to "test"),
            ).test {
                awaitComplete()
            }

            coVerify { mockConnection.send(match<String> { it.contains("testSubscription") }) }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a connection When subscribeTo is invoked without collecting its flow Then nothing is subscribed`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<String>("testType", mapOf("testSubscription" to "test"))
            advanceUntilIdle()

            verify(exactly = 0) { mockConnection.send(match<String> { it.contains("testSubscription") }) }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a shared subscription When its last collector left Then it is no longer kept`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            // The subscription and its unsubscribe
            mockResultSuccessForId(2)
            mockResultSuccessForId(3)

            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()
                assertEquals(1, webSocketCore.activeMessages.size)
            }
            runCurrent()

            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a shared subscription kept alive When collected again in time Then it is joined and only ends after its keep alive`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockResultSuccessForId(2)
            mockResultSuccessForId(3)

            fun subscribe() = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
                timeout = 10.seconds,
            )

            suspend fun assertJoined() = subscribe().test {
                establishSubscription()
                sendStateChangedEvent(subscriptionId = 2, entityId = "light.bed_light")
                assertEquals("light.bed_light", awaitItem().entityId)
            }

            subscribe().test {
                establishSubscription()
            }
            // Collected again before the background had a chance to see the last collector leave
            assertJoined()

            advanceTimeBy(5.seconds)
            assertEquals(1, webSocketCore.activeMessages.size)
            assertJoined()

            verify(exactly = 1) { mockConnection.send(match<String> { it.contains(SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS) }) }
            verify(exactly = 0) { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) }

            runCurrent()
            advanceTimeBy(10.seconds)
            runCurrent()
            assertTrue(webSocketCore.activeMessages.isEmpty())
            verify { mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") }) }
        }

        @Test
        fun `Given a shared subscription When its collector leaves before it started Then it is not kept and nothing is subscribed`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                // Left before the sharing in the background had a chance to start
                cancel()
            }
            advanceUntilIdle()

            assertTrue(webSocketCore.activeMessages.isEmpty())
            verify(exactly = 0) { mockConnection.send(match<String> { it.contains(SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS) }) }
        }

        @Test
        fun `Given a failed shared subscription When its collectors left Then it is no longer kept`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } answers {
                webSocketListener.onMessage(mockConnection, """{"id":2,"type":"result","success":false,"result":{}}""")
                true
            }

            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                awaitComplete()
            }
            runCurrent()

            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @ParameterizedTest
        @ValueSource(longs = [0, 10])
        fun `Given a failed shared subscription When its flow is collected again Then it completes and a new attempt is made`(keepAliveSeconds: Long) = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            // The first attempt is rejected, the second one accepted
            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } answers {
                webSocketListener.onMessage(mockConnection, """{"id":2,"type":"result","success":false,"result":{}}""")
                true
            }
            mockResultSuccessForId(3)

            val flow = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
                timeout = keepAliveSeconds.seconds,
            )

            flow.test {
                awaitComplete()
            }

            // Collected again right away, while the failed attempt is still kept alive
            flow.test {
                expectNoEvents()

                // The failed attempt ends once kept alive long enough after its last collector left
                runCurrent()
                advanceTimeBy(keepAliveSeconds.seconds)
                establishSubscription()

                sendStateChangedEvent(subscriptionId = 3, entityId = "light.bed_light")
                assertEquals("light.bed_light", awaitItem().entityId)
            }
        }

        @Test
        fun `Given a shared subscription ended with its last collector When its flow is collected again Then it subscribes again and emits events`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            // First subscription and its unsubscribe, which closes the connection. The second
            // subscription comes after the supported_features message of the new connection
            mockResultSuccessForId(2)
            mockResultSuccessForId(3)
            mockResultSuccessForId(5)

            val flow = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            flow.test {
                establishSubscription()
                sendStateChangedEvent(subscriptionId = 2, entityId = "light.bed_light")
                assertEquals("light.bed_light", awaitItem().entityId)
            }
            // The sharing stops in the background once its last collector left
            runCurrent()
            verify { mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") }) }
            assertTrue(webSocketCore.activeMessages.isEmpty())

            flow.test {
                establishSubscription()
                sendStateChangedEvent(subscriptionId = 5, entityId = "light.bathroom")
                assertEquals("light.bathroom", awaitItem().entityId)
            }
        }

        @Test
        fun `Given a connection When the flow of subscribeTo is collected Then it subscribes and keeps one Active message subscriber`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            val expectedData: Map<String, Any> = mapOf("testSubscription" to "test")
            val expectedType = "testType"

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<String>(expectedType, expectedData).test {
                establishSubscription()

                coVerify { mockConnection.send(match<String> { it.contains("testSubscription") }) }
                assertEquals(1, webSocketCore.activeMessages.size)
                webSocketCore.activeMessages.values.first().apply {
                    val subscription = assertInstanceOf(ActiveMessage.Subscription::class.java, this)
                    assertTrue(responseDeferred.isCompleted)
                    assertEquals(expectedData.plus("type" to expectedType), subscription.request.message)
                }
            }
        }

        @Test
        fun `Given a connection When subscribeTo is invoked with a subscriber Then it keeps one Active subscriber until unsubscribed, sends unsubscribe message, and closes the connection`() = runTest {
            // We need a dedicated scope with unconfined dispatcher that we can control to properly close the shared flow
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            val expectedData: Map<String, String> = mapOf("testSubscription" to "test")
            val expectedType = "testType"

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<String>(
                expectedType,
                expectedData,
            ).test {
                establishSubscription()
                assertEquals(1, webSocketCore.activeMessages.size)

                // Message sent when unsubscribing to not block the coroutine
                mockResultSuccessForId(3)

                expectNoEvents()
                cancel()
                subscriptionScope.advanceUntilIdle()
            }

            advanceUntilIdle()
            assertTrue(webSocketCore.activeMessages.isEmpty())

            verifyOrder {
                mockConnection.send(match<String> { it.contains("testSubscription") && it.contains(""""id":2""") })
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""id":3""") })
            }

            verify(exactly = 1) { mockConnection.close(1001, "Done listening to subscriptions.") }
        }

        @Test
        fun `Given an Active subscription When unsubscribing Then subscription remains in activeMessages until unsubscribe is acknowledged`() = runTest {
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            // Track whether subscription was in activeMessages when unsubscribe was sent
            var subscriptionExistedDuringUnsubscribe = false

            // Mock unsubscribe message - verify subscription still exists when sending
            every {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""id":3""") })
            } answers {
                // At this point, the subscription should still be in activeMessages
                subscriptionExistedDuringUnsubscribe = webSocketCore.activeMessages.containsKey(2L)
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":3,"type":"result","success":true,"result":null}""",
                )
                true
            }

            webSocketCore.subscribeTo<String>("testType", mapOf("test" to "data")).test {
                establishSubscription()
                // Subscription is Active
                assertEquals(1, webSocketCore.activeMessages.size)
                assertTrue(webSocketCore.activeMessages.containsKey(2L))

                cancel()
                subscriptionScope.advanceUntilIdle()
            }

            advanceUntilIdle()

            // Verify the subscription was still in activeMessages when unsubscribe message was sent
            assertTrue(subscriptionExistedDuringUnsubscribe, "Subscription should exist in activeMessages when unsubscribe is sent")

            // After unsubscribe completes, activeMessages should be empty
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a connection with an Active message When subscribeTo is invoked and unsubscribed Then it doesn't close the connection`() = runTest {
            // We need a dedicated scope with unconfined dispatcher that we can control to properly close the shared flow
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Dummy request to create a fake active message
            webSocketCore.activeMessages[42] = ActiveMessage.Subscription.Completing(
                onEvent = mockk(),
                responseDeferred = CompletableDeferred(),
                request = WebSocketRequest(emptyMap<String, String>()),
            )

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<String>(
                "test",
                emptyMap(),
            ).test {
                establishSubscription()
                assertEquals(2, webSocketCore.activeMessages.size)

                // Message sent when unsubscribing to not block the coroutine
                mockResultSuccessForId(3)

                expectNoEvents()
                cancel()
                subscriptionScope.advanceUntilIdle()
            }

            advanceUntilIdle()
            // We keep the fake active message only
            assertEquals(1, webSocketCore.activeMessages.size)
            assertTrue(webSocketCore.activeMessages.containsKey(42))

            verify(exactly = 0) { mockConnection.close(any(), any()) }
        }

        @Test
        fun `Given the last subscription ended When a message is waiting to be sent Then the connection is kept and the message is answered`() = runTest {
            // A standard dispatcher of its own: what runs in the background, like the queue sending
            // the messages, only advances when asked to
            val background = TestScope(StandardTestDispatcher())
            fun runAll() = repeat(5) {
                background.runCurrent()
                runCurrent()
            }
            setupServer(backgroundScope = background)
            prepareAuthenticationAnswer()
            val connected = async { webSocketCore.connect() }
            runAll()
            assertTrue(connected.await())

            mockResultSuccessForId(2)
            val collector = launch {
                webSocketCore.subscribeTo<String>(
                    "test",
                    emptyMap(),
                    reconnectPolicy = SubscriptionReconnectPolicy.Complete,
                ).collect {}
            }
            runAll()
            assertEquals(1, webSocketCore.activeMessages.size)

            // The unsubscribe is sent and answered, but its sender has not seen the answer yet
            mockResultSuccessForId(3)
            collector.cancel()
            runCurrent()
            background.runCurrent()
            assertEquals(1, webSocketCore.activeMessages.size)

            // A message arrives: by the time the idle close runs it is connected, but still in the queue
            mockResultSuccessForId(4)
            val response = async { webSocketCore.sendMessage(mapOf("type" to "message")) }
            runCurrent()
            assertTrue(webSocketCore.activeMessages.isEmpty())
            verify(exactly = 0) { mockConnection.send(match<String> { it.contains(""""type":"message"""") }) }

            runAll()
            assertNotNull(response.await())
            verify(exactly = 0) { mockConnection.close(any(), any()) }
            verify(exactly = 1) { mockOkHttpClient.newWebSocket(any(), any()) }
        }

        @Test
        fun `Given the connection closed for being idle When a message is sent Then it is answered on a new connection`() = runTest {
            val background = TestScope(StandardTestDispatcher())
            fun runAll() = repeat(5) {
                background.runCurrent()
                runCurrent()
            }
            setupServer(backgroundScope = background)
            prepareAuthenticationAnswer()
            val connected = async { webSocketCore.connect() }
            runAll()
            assertTrue(connected.await())

            mockResultSuccessForId(2)
            val collector = launch {
                webSocketCore.subscribeTo<String>(
                    "test",
                    emptyMap(),
                    reconnectPolicy = SubscriptionReconnectPolicy.Complete,
                ).collect {}
            }
            runAll()
            mockResultSuccessForId(3)
            collector.cancel()
            runAll()
            verify(exactly = 1) { mockConnection.close(1001, "Done listening to subscriptions.") }

            // The new connection used an ID for its supported_features message
            mockResultSuccessForId(5)
            val response = async { webSocketCore.sendMessage(mapOf("type" to "message")) }
            runAll()

            assertNotNull(response.await())
            verify(exactly = 2) { mockOkHttpClient.newWebSocket(any(), any()) }
        }

        @Test
        fun `Given a connection When subscribeTo is invoked Then it emits events`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""")
                assertEquals("light.bed_light", awaitItem().entityId)
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bathroom"}}}""")
                assertEquals("light.bathroom", awaitItem().entityId)
            }
        }

        @Test
        fun `Given a Complete subscription When the collector leaves Then it unsubscribes`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            // Answer to the unsubscribe sent from the background
            mockResultSuccessForId(3)

            webSocketCore.subscribeTo<String>(
                "testType",
                mapOf("test" to "data"),
                reconnectPolicy = SubscriptionReconnectPolicy.Complete,
            ).test {
                establishSubscription()
                assertEquals(1, webSocketCore.activeMessages.size)
                cancel()
                subscriptionScope.advanceUntilIdle()
            }
            advanceUntilIdle()

            coVerify {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
            }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a subscription delivering an event When asking for its first event Then the event is returned and it unsubscribes`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // The server confirms the subscription and sends its first event right away
            every { mockConnection.send(match<String> { it.contains(""""id":2""") }) } answers {
                webSocketListener.onMessage(mockConnection, """{"id":2,"type":"result","success":true,"result":{}}""")
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"a":{"light.bed":{"s":"on","lc":1700000000.0}}}}""")
                true
            }
            // Answer to the unsubscribe sent from the background
            mockResultSuccessForId(3)

            val event = webSocketCore.firstEventOf<CompressedStateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                mapOf("entity_ids" to listOf("light.bed")),
            )
            subscriptionScope.advanceUntilIdle()
            advanceUntilIdle()

            assertEquals(setOf("light.bed"), event?.added?.keys)
            coVerify {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
            }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a subscription without event When the caller stops waiting for its first event Then it unsubscribes`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            // Answer to the unsubscribe sent from the background
            mockResultSuccessForId(3)

            val event = withTimeoutOrNull(5.seconds) {
                webSocketCore.firstEventOf<CompressedStateChangedEvent>(
                    SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                    mapOf("entity_ids" to listOf("light.bed")),
                )
            }
            subscriptionScope.advanceUntilIdle()
            advanceUntilIdle()

            assertNull(event)
            coVerify {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
            }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a shared subscription When subscribing to the same one with a Complete policy Then it gets a subscription of its own`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Shared subscription, the one of its own, then the unsubscribe of the latter
            mockResultSuccessForId(2)
            mockResultSuccessForId(3)
            mockResultSuccessForId(4)

            turbineScope {
                fun subscribe(reconnectPolicy: SubscriptionReconnectPolicy) = webSocketCore.subscribeTo<CompressedStateChangedEvent>(
                    SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                    mapOf("entity_ids" to listOf("light.bed")),
                    reconnectPolicy = reconnectPolicy,
                )

                val shared = subscribe(SubscriptionReconnectPolicy.Resubscribe).testIn(this, name = "shared")
                val own = subscribe(SubscriptionReconnectPolicy.Complete).testIn(this, name = "own")
                assertEquals(2, webSocketCore.activeMessages.size)

                // Each subscription only receives the events the server sends for it
                webSocketListener.onMessage(mockConnection, """{"id":3, "type":"event", "event":{"a":{"light.bed":{"s":"on","lc":1700000000.0}}}}""")
                assertEquals(setOf("light.bed"), own.awaitItem().added?.keys)
                shared.expectNoEvents()

                own.cancel()
                subscriptionScope.advanceUntilIdle()
                advanceUntilIdle()

                // Only the subscription of its own ended
                coVerify(exactly = 1) { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) }
                coVerify {
                    mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":3""") })
                }
                assertEquals(setOf(2L), webSocketCore.activeMessages.keys.toSet())

                shared.cancel()
            }
        }

        @Test
        fun `Given two identical Complete subscriptions When one collector leaves Then the other keeps its own subscription`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Both subscriptions, then the unsubscribe of the first one
            mockResultSuccessForId(2)
            mockResultSuccessForId(3)
            mockResultSuccessForId(4)

            turbineScope {
                fun subscribe() = webSocketCore.subscribeTo<CompressedStateChangedEvent>(
                    SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                    mapOf("entity_ids" to listOf("light.bed")),
                    reconnectPolicy = SubscriptionReconnectPolicy.Complete,
                )

                val first = subscribe().testIn(this, name = "first")
                val second = subscribe().testIn(this, name = "second")
                establishSubscription()
                assertEquals(2, webSocketCore.activeMessages.size)

                first.cancel()
                subscriptionScope.advanceUntilIdle()
                advanceUntilIdle()

                coVerify(exactly = 1) { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) }
                coVerify {
                    mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
                }
                assertEquals(setOf(3L), webSocketCore.activeMessages.keys.toSet())

                // The remaining subscription still receives its events
                webSocketListener.onMessage(mockConnection, """{"id":3, "type":"event", "event":{"a":{"light.bed":{"s":"on","lc":1700000000.0}}}}""")
                assertEquals(setOf("light.bed"), second.awaitItem().added?.keys)

                second.cancel()
            }
        }

        @Test
        fun `Given a Complete subscription When only its first event is collected Then it unsubscribes`() = runTest {
            // The unsubscribe is sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            // Answer to the unsubscribe sent from the background
            mockResultSuccessForId(3)

            val events = webSocketCore.subscribeTo<CompressedStateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_ENTITIES,
                mapOf("entity_ids" to listOf("light.bed")),
                reconnectPolicy = SubscriptionReconnectPolicy.Complete,
            )
            val initialStates = async { events.first() }
            runCurrent()
            webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"a":{"light.bed":{"s":"on","lc":1700000000.0}}}}""")

            assertEquals(setOf("light.bed"), initialStates.await().added?.keys)
            subscriptionScope.advanceUntilIdle()
            advanceUntilIdle()

            coVerify {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
            }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a WebRTC offer subscription When a candidate event arrives Then it is decoded with the WebRTC mapper`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<WebRtcEvent>(
                SUBSCRIBE_TYPE_CAMERA_WEBRTC_OFFER,
                mapOf("entity_id" to "camera.front_door", "offer" to "v=0 fake offer"),
            ).test {
                establishSubscription()
                // The candidate uses camelCase keys (sdpMid), which only webRtcJsonMapper keeps; the
                // shared snake_case mapper would look for sdp_mid and leave the field null.
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":2, "type":"event", "event":{"type":"candidate", "candidate":{"candidate":"candidate:1 1 UDP 2130706431 192.168.1.2 54400 typ host", "sdpMid":"0", "sdpMLineIndex":0}}}""",
                )
                assertEquals(
                    WebRtcEvent.Candidate(
                        WebRtcCandidate(
                            candidate = "candidate:1 1 UDP 2130706431 192.168.1.2 54400 typ host",
                            sdpMid = "0",
                            sdpMLineIndex = 0,
                        ),
                    ),
                    awaitItem(),
                )
            }
        }

        @Test
        fun `Given an existing subscription When subscribing to the same one Then no new message is sent and it unsubscribes with the last subscriber`() = runTest {
            // We need a dedicated scope with unconfined dispatcher that we can control to properly close the shared flow
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            turbineScope {
                fun createSubscription(name: String) = webSocketCore.subscribeTo<StateChangedEvent>(
                    SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                    mapOf("event_type" to "state_changed"),
                ).testIn(this, name = name).apply {
                    // We should only have one active message even with multiple subscription
                    assertEquals(1, webSocketCore.activeMessages.size)
                    coVerify(exactly = 1) { mockConnection.send(match<String> { it.contains("state_changed") }) }
                }

                val mainFlow = createSubscription("Main flow")

                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""")
                assertEquals("light.bed_light", mainFlow.awaitItem().entityId)

                val secondaryFlow = createSubscription("Secondary flow")

                // event are not replayed when subscribing so we should not get any events here
                secondaryFlow.expectNoEvents()

                // event are received on both flow
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:28.265429+00:00", "data": {"entity_id":"light.kitchen"}}}""")
                assertEquals("light.kitchen", mainFlow.awaitItem().entityId)
                assertEquals("light.kitchen", secondaryFlow.awaitItem().entityId)

                // manually cancel the flow to stop the subscription to the hot flow
                mainFlow.cancel()

                // there is still an active subscription so we should not unsubscribe
                verify(exactly = 0) { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) }
                testScheduler.advanceUntilIdle()

                // we can still receive events on the secondary flow
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bathroom"}}}""")
                assertEquals("light.bathroom", secondaryFlow.awaitItem().entityId)

                secondaryFlow.cancel()
                testScheduler.advanceUntilIdle()
                // no subscription anymore and we should unsubscribe
                verify(exactly = 1) { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) }
            }
        }

        @Test
        fun `Given an unknown event received When listening for messages Then it unsubscribes from the event`() = runTest {
            // The unsubscribes message is sent from the background so we need to control it
            val customScope = TestScope(UnconfinedTestDispatcher())

            setupServer(backgroundScope = customScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent when unsubscribing to not block the coroutine
            mockResultSuccessForId(2)

            webSocketListener.onMessage(mockConnection, """{"id":42, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""")
            customScope.advanceUntilIdle()
            advanceUntilIdle()

            // Should gracefully unsubscribe rather than crash
            coVerify { mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""id":2""") }) }
        }

        @Test
        fun `Given an unknown event received When the next event arrives Then it is delivered without waiting for the unsubscribe answer`() = runTest {
            // The unsubscribes message is sent from the background so we need to control it
            val customScope = TestScope(UnconfinedTestDispatcher())

            setupServer(backgroundScope = customScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockResultSuccessForId(2)

            val flow = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            // The unsubscribe sent for the unknown event is accepted but never answered: its answer
            // could only be delivered by the same queue that handles the events, so waiting for it
            // would stall every inbound message until the timeout
            every { mockConnection.send(match<String> { it.contains("unsubscribe_events") }) } returns true

            flow.test {
                webSocketListener.onMessage(mockConnection, """{"id":42, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.kitchen"}}}""")
                val timeBeforeEvent = testScheduler.currentTime

                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""")

                assertEquals("light.bed_light", awaitItem().entityId)
                assertEquals(timeBeforeEvent, testScheduler.currentTime)
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a subscriber not consuming its events When more events arrive than a channel buffer holds Then answers are still handled and no event is lost`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockResultSuccessForId(2)

            // Holds the subscriber on its first event, like one that is busy handling it
            val resumeSubscriber = CompletableDeferred<Unit>()
            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).onEach { resumeSubscriber.await() }.test {
                establishSubscription()
                repeat(MANY_EVENTS) { index -> sendStateChangedEvent(subscriptionId = 2, entityId = "light.light_$index") }
                mockPongAnswer()

                // The pong is queued behind the events, it must not wait for them to be consumed
                assertTrue(webSocketCore.ping())
                verify(exactly = 0) { mockConnection.cancel() }

                resumeSubscriber.complete(Unit)
                repeat(MANY_EVENTS) { index ->
                    assertEquals("light.light_$index", awaitItem().entityId)
                }
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a subscriber waiting for an answer while handling an event When more events arrive than a channel buffer holds before the answer Then the answer is handled and no event is lost`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockResultSuccessForId(2)

            val flow = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            // The server keeps streaming events before answering the request of the subscriber
            every { mockConnection.send(match<String> { it.contains(""""id":3""") }) } answers {
                repeat(MANY_EVENTS) { index -> sendStateChangedEvent(subscriptionId = 2, entityId = "light.light_$index") }
                webSocketListener.onMessage(mockConnection, """{"id":3,"type":"result","success":true,"result":{}}""")
                true
            }

            var answered = false
            // Like a subscriber fetching data from the server for the event it handles
            flow.onEach { event ->
                if (event.entityId == "light.first") {
                    answered = webSocketCore.sendMessage(mapOf("type" to "get_states")) != null
                }
            }.test {
                establishSubscription()
                sendStateChangedEvent(subscriptionId = 2, entityId = "light.first")

                assertEquals("light.first", awaitItem().entityId)
                assertTrue(answered)
                repeat(MANY_EVENTS) { index ->
                    assertEquals("light.light_$index", awaitItem().entityId)
                }
                cancelAndIgnoreRemainingEvents()
            }
            verify(exactly = 0) { mockConnection.cancel() }
        }

        @Test
        fun `Given a subscription not sent yet When its collector leaves Then it is never sent`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            webSocketCore.subscribeTo<String>("test_subscription", emptyMap()).test {
                // Left while the command still waits in the send queue, which runs in the background
                cancel()
            }
            advanceUntilIdle()
            runCurrent()

            verify(exactly = 0) { mockConnection.send(match<String> { it.contains("test_subscription") }) }
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }

        @Test
        fun `Given a subscription waiting for its confirmation When its collector leaves Then it is unsubscribed and the connection is closed`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Don't mock response so the subscription hangs waiting for confirmation
            every { mockConnection.send(match<String> { it.contains("test_subscription") }) } returns true
            // Answer to the unsubscribe
            mockResultSuccessForId(3)

            webSocketCore.subscribeTo<String>("test_subscription", emptyMap()).test {
                runCurrent()

                // auth - supported_features - test_subscription
                verify(exactly = 3) { mockConnection.send(any<String>()) }

                // Message should be in activeMessages while waiting for confirmation
                assertEquals(1, webSocketCore.activeMessages.size)

                cancel()
            }
            runCurrent()

            // The server may have accepted the subscription, so it is unsubscribed
            verify {
                mockConnection.send(match<String> { it.contains("unsubscribe_events") && it.contains(""""subscription":2""") })
            }
            assertTrue(webSocketCore.activeMessages.isEmpty())
            verify(exactly = 1) { mockConnection.close(1001, "Done listening to subscriptions.") }

            // Its confirmation arriving late doesn't bring it back
            webSocketListener.onMessage(mockConnection, """{"id":2,"type":"result","success":true,"result":{}}""")
            runCurrent()
            assertTrue(webSocketCore.activeMessages.isEmpty())
        }
    }

    @Nested
    inner class Shutdown {
        @Test
        fun `Given a connection When shutdown is invoked Then it closes the connection`() = runTest {
            setupServer()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            webSocketCore.shutdown()

            // Wait for close() to be called
            advanceUntilIdle()

            verify { mockConnection.close(1001, "Session removed from app.") }
        }

        @Test
        fun `Given a shutdown connection When connect is invoked before onClosed Then it reconnects and stays Active after the late onClosed`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            every {
                mockConnection.close(1001, "Session removed from app.")
            } answers {
                // The listener of the socket being closed: by the time onClosed comes a new socket has its own
                val closedListener = webSocketListener
                backgroundScope.launch {
                    // Simulate queue delay before onClosed is called after close
                    delay(100)
                    closedListener.onClosed(mockConnection, 1001, "Session removed from app.")
                }
                true
            }

            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            // Should connect for the first time
            verify(exactly = 1) { mockOkHttpClient.newWebSocket(any(), any()) }

            advanceTimeBy(100)

            webSocketCore.shutdown()
            runCurrent()
            verify(exactly = 1) { mockConnection.close(1001, "Session removed from app.") }

            advanceTimeBy(50)

            assertTrue(webSocketCore.connect())
            advanceUntilIdle()
            // Should connect again
            verify(exactly = 2) { mockOkHttpClient.newWebSocket(any(), any()) }
            val newListener = webSocketListener

            // The onClosed of the first socket comes now, and must not touch the new connection
            advanceTimeBy(50)
            runCurrent()
            assertEquals(WebSocketState.Active, webSocketCore.getConnectionState())
            verify(exactly = 2) { mockOkHttpClient.newWebSocket(any(), any()) }

            // Control: the same callback on the listener of the new socket does end the connection
            newListener.onClosed(mockConnection, 1001, "Session removed from app.")
            runCurrent()
            assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
        }

        @Test
        fun `Given URL observer Active When shutdown called Then URL observer is cancelled`() = runTest {
            val urlFlow = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urlFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Make connection.close() trigger onClosed callback
            every { mockConnection.close(any(), any()) } answers {
                webSocketListener.onClosed(mockConnection, firstArg(), secondArg())
                true
            }

            // Shutdown closes the connection, which stops its URL observer
            webSocketCore.shutdown()
            advanceUntilIdle()

            // URL changes after shutdown should not affect anything
            var reconnectAttempts = false
            every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                reconnectAttempts = true
                newConnection()
            }

            urlFlow.value = UrlState.HasUrl("https://new.url".toHttpUrlOrNull()?.toUrl())
            advanceUntilIdle()

            // Should not trigger reconnection since observer was cancelled
            assertFalse(reconnectAttempts, "URL observer should be cancelled after shutdown")
        }
    }

    @Nested
    inner class Restoration {
        @Test
        fun `Given an Active subscription When disconnection occurs Then it re-sends a request to get events`() = runTest {
            // The re-subscription happens in the background scope so we need to be able to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Message sent by subscribeTo to request for events
            mockResultSuccessForId(2)

            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()
                webSocketListener.onMessage(mockConnection, """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""")
                assertEquals("light.bed_light", awaitItem().entityId)

                assertEquals(1, webSocketCore.activeMessages.size)

                closeConnection()

                // Message sent when re-subscribing to not block the coroutine
                mockResultSuccessForId(4)

                // wait for the connection to reopen and re-subscribe
                advanceUntilIdle()

                assertEquals(1, webSocketCore.activeMessages.size)
                assertTrue(webSocketCore.activeMessages.containsKey(4))

                // receiving a new message after reconnection on the same flow
                webSocketListener.onMessage(mockConnection, """{"id":4, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bathroom"}}}""")
                assertEquals("light.bathroom", awaitItem().entityId)
            }
        }

        @Test
        fun `Given an Active subscription When URL changes Then it reconnects immediately without delay`() = runTest {
            val urlFlow = MutableStateFlow<UrlState>(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
            setupServer(urlFlow = urlFlow, backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockCancelTriggersOnFailure()

            // Create a subscription so reconnection is triggered
            mockResultSuccessForId(2)
            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()
                assertEquals(1, webSocketCore.activeMessages.size)

                // Track reconnection attempts (first call was during initial connect)
                var reconnectAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    reconnectAttemptCount++
                    newConnection()
                }

                // Simulate URL change - should trigger immediate reconnection (no 10s delay)
                urlFlow.value = UrlState.HasUrl("https://new.url".toHttpUrlOrNull()?.toUrl())

                // runCurrent() processes immediate work without advancing virtual time.
                // Since URL change reconnection has no delay, this should trigger reconnection.
                runCurrent()

                // Reconnection should have already been attempted (no delay)
                assertEquals(1, reconnectAttemptCount)

                // Clean up by closing the connection
                closeConnection()
                advanceUntilIdle()
            }
        }

        @Test
        fun `Given an Active subscription When the active network switches Then it reconnects immediately without delay`() = runTest {
            val activeNetworks = MutableStateFlow(WIFI_NETWORK)
            setupServer(backgroundScope = backgroundScope, activeNetworks = activeNetworks)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())
            mockCancelTriggersOnFailure()

            mockResultSuccessForId(2)
            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()

                var reconnectAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    reconnectAttemptCount++
                    newConnection()
                }

                activeNetworks.value = MOBILE_NETWORK
                runCurrent()

                assertEquals(1, reconnectAttemptCount)

                closeConnection()
                advanceUntilIdle()
            }
        }

        @Test
        fun `Given an Active subscription When disconnection occurs Then it waits before reconnecting`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Create a subscription so reconnection is triggered
            mockResultSuccessForId(2)
            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()
                assertEquals(1, webSocketCore.activeMessages.size)

                // Track reconnection attempts (first call was during initial connect)
                var reconnectAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    reconnectAttemptCount++
                    newConnection()
                }

                // Normal disconnection (not URL change)
                closeConnection()

                // Immediately after close, no reconnection should have happened yet (due to 10s delay)
                runCurrent()
                assertEquals(0, reconnectAttemptCount, "Should not reconnect immediately on normal close")

                // After the delay passes, reconnection should happen
                advanceUntilIdle()
                runCurrent()

                assertEquals(1, reconnectAttemptCount)

                // Clean up
                closeConnection()
                advanceUntilIdle()
            }
        }

        @Test
        fun `Given an Active subscription When observing the URL fails Then it reconnects`() = runTest {
            val urlFailure = CompletableDeferred<Unit>()
            val urls = flow {
                emit(UrlState.HasUrl("https://io.ha".toHttpUrlOrNull()?.toUrl()))
                urlFailure.await()
                throw IllegalStateException("Unable to observe the URL")
            }
            setupServer(backgroundScope = backgroundScope, urlFlow = urls)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            ).test {
                establishSubscription()

                urlFailure.complete(Unit)
                runCurrent()
                assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
                verify(exactly = 1) { mockOkHttpClient.newWebSocket(any(), any()) }

                advanceTimeBy(11.seconds)
                runCurrent()
                verify(exactly = 2) { mockOkHttpClient.newWebSocket(any(), any()) }

                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given Active subscription When connection is lost Then subscription is maintained for reconnection`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            // Create subscription
            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // Verify subscription is active and tracked
                assertEquals(1, webSocketCore.activeMessages.size)
                assertTrue(
                    webSocketCore.activeMessages.any { it.value is ActiveMessage.Subscription },
                    "Subscription should be tracked in activeMessages",
                )

                // Receive an event to confirm subscription works
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)

                // Simulate connection loss
                closeConnection()

                // Verify subscription is still maintained in activeMessages for reconnection
                // (reconnection itself is tested in `Given an Active subscription When disconnection occurs Then it re-sends a request to get events`)
                assertTrue(
                    webSocketCore.activeMessages.any { it.value is ActiveMessage.Subscription },
                    "Subscription should still be tracked after connection loss for reconnection",
                )
            }
        }

        @Test
        fun `Given a Complete subscription When the connection is lost Then its flow completes and nothing is restored`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
                reconnectPolicy = SubscriptionReconnectPolicy.Complete,
            )
            var reconnectAttemptCount = 0
            every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                reconnectAttemptCount++
                newConnection()
            }

            subscription.test {
                establishSubscription()
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":2, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)

                // The server dropped the session with the connection: the collector is told instead
                // of the offer being replayed on a new connection
                closeConnection()
                advanceUntilIdle()
                awaitComplete()
            }
            advanceUntilIdle()

            assertTrue(webSocketCore.activeMessages.isEmpty())
            assertEquals(0, reconnectAttemptCount, "A completed subscription must not keep the connection alive")
        }

        @Test
        fun `Given a Complete and a Resubscribe subscription When the connection is lost Then only the latter is restored`() = runTest {
            // Messages are sent from the background so we need to control it
            val subscriptionScope = TestScope(UnconfinedTestDispatcher())
            setupServer(backgroundScope = subscriptionScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val events = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )
            mockResultSuccessForId(3)
            val session = webSocketCore.subscribeTo<String>(
                "testType",
                mapOf("test" to "data"),
                reconnectPolicy = SubscriptionReconnectPolicy.Complete,
            )

            turbineScope {
                val eventsFlow = events.testIn(subscriptionScope)
                val sessionFlow = session.testIn(subscriptionScope)
                assertEquals(2, webSocketCore.activeMessages.size)

                // Acknowledge the resubscription under whatever id it is sent with
                var resubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    resubscribeId = id
                    webSocketListener.onMessage(mockConnection, """{"id":$id,"type":"result","success":true,"result":{}}""")
                    true
                }
                closeConnection()
                advanceUntilIdle()
                subscriptionScope.advanceUntilIdle()
                advanceUntilIdle()

                sessionFlow.awaitComplete()
                val newId = checkNotNull(resubscribeId) { "The event subscription should have been restored" }
                verify(exactly = 1) {
                    mockConnection.send(match<String> { it.contains(""""type":"testType"""") })
                }
                assertEquals(1, webSocketCore.activeMessages.size)

                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", eventsFlow.awaitItem().entityId)
                eventsFlow.cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given an Active subscription When the server stays unavailable Then it retries until the server is back and resubscribes`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server becomes unavailable: the auth message cannot be sent anymore
                every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns false
                var connectionAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    connectionAttemptCount++
                    newConnection()
                }
                closeConnection()

                // The first attempt after the delay fails, the subscription is kept and retries continue
                advanceTimeBy(11.seconds)
                runCurrent()
                assertTrue(connectionAttemptCount >= 1, "Should have attempted to reconnect")
                advanceTimeBy(30.seconds)
                runCurrent()
                assertTrue(connectionAttemptCount >= 3, "Should keep retrying while the server is unavailable")
                assertTrue(
                    webSocketCore.activeMessages.any { it.value is ActiveMessage.Subscription },
                    "Subscription should still be tracked while retrying",
                )

                // The server is back, the next retry reconnects and resubscribes with a new ID
                prepareAuthenticationAnswer()
                var resubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    resubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":true,"result":{}}""",
                    )
                    true
                }
                // Advance past the largest possible backoff so the next scheduled attempt is reached
                advanceTimeBy(2.minutes)
                runCurrent()

                val newId = checkNotNull(resubscribeId) { "Subscription should have been re-registered" }
                assertNotEquals(2L, newId)
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
            }
        }

        @Test
        fun `Given a resubscription When the server rejects it on a live connection Then it is retried until restored`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server rejects the first resubscription on the restored connection
                var subscribeAttempts = 0
                var lastSubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    subscribeAttempts++
                    lastSubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":${subscribeAttempts > 1},"result":{}}""",
                    )
                    true
                }
                closeConnection()

                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(1, subscribeAttempts, "First resubscription should have been attempted")
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "The rejected attempt should be dropped and the original kept for a retry",
                )

                // The retry happens on the live connection without another disconnection
                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(2, subscribeAttempts, "The rejected subscription should have been retried")

                val newId = checkNotNull(lastSubscribeId)
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "Only the restored subscription should remain",
                )
            }
        }

        @Test
        fun `Given a resubscription in flight When the subscription is closed Then no orphan entry remains`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The resubscription is sent but stays unanswered, tracked as a reconnecting entry
                // next to the kept original
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } returns true
                closeConnection()
                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "The kept original should stay the only tracked subscription",
                )
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Reconnecting },
                    "The in flight attempt should be tracked as reconnecting",
                )

                cancelAndIgnoreRemainingEvents()
            }

            // Closing the subscription removes every entry tracked for the message, and the
            // possibly-accepted in-flight attempt is unsubscribed server-side rather than left
            // to linger. Nothing answers the unsubscribes, which wait for their timeout in the background
            advanceTimeBy(2.minutes)
            runCurrent()
            assertEquals(
                0,
                webSocketCore.activeMessages.count {
                    it.value is ActiveMessage.Subscription || it.value is ActiveMessage.Reconnecting
                },
                "No orphan entry should remain after the flow is closed",
            )
            verify(atLeast = 2) {
                mockConnection.send(match<String> { it.contains(""""type":"unsubscribe_events"""") })
            }
        }

        @Test
        fun `Given a subscription When the server keeps rejecting it Then it is retried with backoff and never abandoned`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server rejects every resubscription on the restored connection until accept flips
                var subscribeAttempts = 0
                var lastSubscribeId: Long? = null
                var accept = false
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    subscribeAttempts++
                    lastSubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":$accept,"result":{}}""",
                    )
                    true
                }
                closeConnection()

                // Rejections are retried with a growing backoff: attempts at ~10s, ~20s, ~40s
                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(1, subscribeAttempts)
                advanceTimeBy(10.seconds)
                runCurrent()
                assertEquals(2, subscribeAttempts)
                advanceTimeBy(10.seconds)
                runCurrent()
                assertEquals(2, subscribeAttempts, "Rejection retries should back off instead of hammering")
                advanceTimeBy(10.seconds)
                runCurrent()
                assertEquals(3, subscribeAttempts)
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "A rejected subscription must never be abandoned while it is still collected",
                )

                // Once the server accepts, the subscription is restored and events flow again
                accept = true
                advanceTimeBy(41.seconds)
                runCurrent()
                assertEquals(4, subscribeAttempts)

                val newId = checkNotNull(lastSubscribeId)
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "Only the restored subscription should remain",
                )

                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given duplicate close callbacks When both arrive before cleanup runs Then exactly one restore loop starts`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                var connectionAttempts = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    connectionAttempts++
                    newConnection()
                }

                // Both terminal callbacks of the same closing arrive before the launched cleanup
                // coroutines get to run; the second one must neither suppress the reconnect
                // decision of the first nor start a second restore loop
                webSocketListener.onClosing(mockConnection, 1000, "test")
                webSocketListener.onClosed(mockConnection, 1000, "test")

                advanceTimeBy(11.seconds)
                runCurrent()

                assertEquals(1, connectionAttempts, "Exactly one restore loop should reconnect")
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given an Active connection When the server closes it Then the close frame is answered once with 1000`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = checkNotNull(
                webSocketCore.subscribeTo<StateChangedEvent>(
                    SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                    mapOf("event_type" to "state_changed"),
                ),
            )

            subscription.test {
                every { mockConnection.close(1000, null) } returns true

                // A close frame without a code is reported as 1005, which close() would reject
                webSocketListener.onClosing(mockConnection, 1005, "")
                runCurrent()

                assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())

                // Once the answer is written, OkHttp completes the closing with onClosed
                webSocketListener.onClosed(mockConnection, 1000, "")
                runCurrent()

                assertEquals(WebSocketState.Inactive, webSocketCore.getConnectionState())
                verify(exactly = 1) { mockConnection.close(1000, null) }
                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a restore loop retrying When shutdown is invoked Then no further reconnection is attempted`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server becomes unavailable: the auth message cannot be sent anymore
                every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns false
                var connectionAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    connectionAttemptCount++
                    newConnection()
                }
                closeConnection()

                // The restore loop is retrying while the server stays unreachable
                advanceTimeBy(11.seconds)
                runCurrent()
                assertTrue(connectionAttemptCount >= 1, "The restore loop should be retrying")

                webSocketCore.shutdown()
                runCurrent()
                val attemptsAtShutdown = connectionAttemptCount

                // Shutting down cancels the restore loop, no further attempt is made
                advanceTimeBy(10.minutes)
                runCurrent()
                assertEquals(
                    attemptsAtShutdown,
                    connectionAttemptCount,
                    "Shutdown should stop the restore loop",
                )

                cancelAndIgnoreRemainingEvents()
            }
        }

        @Test
        fun `Given a resubscription without acknowledgement When reconnecting again Then the subscription is restored`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // First reconnection: the subscribe request is sent but never acknowledged, and
                // cancelling the ambiguous socket reports the failure as OkHttp would
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } returns true
                mockCancelTriggersOnFailure()
                closeConnection()
                advanceTimeBy(11.seconds)
                runCurrent()

                // Once the answer times out the subscription must be kept for the next reconnection,
                // and the ambiguous socket (the subscribe may have been accepted with the answer
                // lost) must be cancelled so restoration resumes on a clean connection
                advanceTimeBy(31.seconds)
                runCurrent()
                assertTrue(
                    webSocketCore.activeMessages.any { it.value is ActiveMessage.Subscription },
                    "Subscription should be kept when the resubscription is not acknowledged",
                )
                verify(atLeast = 1) { mockConnection.cancel() }

                // The reported failure alone must drive the second reconnection: once the subscribe
                // request is acknowledged, events flow again
                var resubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    resubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":true,"result":{}}""",
                    )
                    true
                }
                advanceTimeBy(11.seconds)
                runCurrent()

                val newId = checkNotNull(resubscribeId) { "Subscription should have been re-registered" }
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
                assertEquals(
                    1,
                    webSocketCore.activeMessages.count { it.value is ActiveMessage.Subscription },
                    "Only the acknowledged subscription should remain",
                )
                // Only the ambiguous socket was cancelled, never the replacement that restored
                // the subscription
                verify(exactly = 1) { mockConnection.cancel() }
            }
        }

        @Test
        fun `Given the restore loop ended by an auth failure When a later connect succeeds Then the subscription is restored`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            mockCancelTriggersOnFailure()
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server starts rejecting authentication: the restore loop gives up
                prepareAuthenticationAnswer(successfulAuth = false)
                closeConnection()
                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(WebSocketState.Unauthorized, webSocketCore.getConnectionState())

                // The loop stays ended, the subscription stays tracked but is not registered anywhere
                advanceTimeBy(5.minutes)
                runCurrent()
                assertTrue(
                    webSocketCore.activeMessages.any { it.value is ActiveMessage.Subscription },
                    "Subscription should stay tracked after the restore loop gave up",
                )

                // Authentication works again (for instance a new token) and an unrelated caller
                // reconnects: the leftover subscription must be restored on the new connection
                prepareAuthenticationAnswer(successfulAuth = true)
                var resubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    resubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":true,"result":{}}""",
                    )
                    true
                }
                assertTrue(webSocketCore.connect())
                // advanceTimeBy rather than advanceUntilIdle: the restore job hands the subscribe
                // request to the send consumer on backgroundScope, whose tasks only run when
                // virtual time advances
                advanceTimeBy(1.seconds)
                runCurrent()

                val newId = checkNotNull(resubscribeId) { "Subscription should have been re-registered after the reconnection" }
                assertNotEquals(2L, newId)
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
            }
        }

        @Test
        fun `Given an Active subscription When the server stays unavailable Then attempts back off up to a cap`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server becomes unavailable: the auth message cannot be sent anymore
                every { mockConnection.send(match<String> { it.contains(""""type":"auth"""") }) } returns false
                var connectionAttemptCount = 0
                every { mockOkHttpClient.newWebSocket(any(), any()) } answers {
                    connectionAttemptCount++
                    newConnection()
                }
                closeConnection()

                // Attempts follow the backoff schedule: first after 10s, then spaced by
                // 10s, 20s, 40s, 80s and finally capped at 120s
                advanceTimeBy(11.seconds)
                runCurrent()
                assertEquals(1, connectionAttemptCount)
                advanceTimeBy(10.seconds) // t=21s
                runCurrent()
                assertEquals(2, connectionAttemptCount)
                advanceTimeBy(20.seconds) // t=41s
                runCurrent()
                assertEquals(3, connectionAttemptCount)
                advanceTimeBy(40.seconds) // t=81s
                runCurrent()
                assertEquals(4, connectionAttemptCount)
                advanceTimeBy(80.seconds) // t=161s
                runCurrent()
                assertEquals(5, connectionAttemptCount)
                advanceTimeBy(120.seconds) // t=281s
                runCurrent()
                assertEquals(6, connectionAttemptCount)
                advanceTimeBy(120.seconds) // t=401s, the delay no longer grows
                runCurrent()
                assertEquals(7, connectionAttemptCount)

                cancelAndIgnoreRemainingEvents()
            }
        }
    }

    @Nested
    inner class Ping {
        @Test
        fun `Given an established connection When a ping is answered Then the connection is kept`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            every { mockConnection.send(match<String> { it.contains(""""type":"ping"""") }) } answers {
                val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                webSocketListener.onMessage(mockConnection, """{"id":$id,"type":"pong"}""")
                true
            }

            assertTrue(webSocketCore.ping())
            verify(exactly = 0) { mockConnection.cancel() }
        }

        @Test
        fun `Given an established connection When a ping goes unanswered Then it is cancelled and restored`() = runTest {
            setupServer(backgroundScope = backgroundScope)
            prepareAuthenticationAnswer()
            assertTrue(webSocketCore.connect())

            mockResultSuccessForId(2)
            val subscription = webSocketCore.subscribeTo<StateChangedEvent>(
                SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS,
                mapOf("event_type" to "state_changed"),
            )

            subscription.test {
                establishSubscription()
                // The server went away without the TCP connection being reset (e.g. it restarted and
                // its address moved): writes are still accepted but nothing ever answers
                every { mockConnection.send(match<String> { it.contains(""""type":"ping"""") }) } returns true
                mockCancelTriggersOnFailure()

                val ping = async { webSocketCore.ping() }
                advanceTimeBy(31.seconds)
                runCurrent()
                assertFalse(ping.await())
                verify { mockConnection.cancel() }

                // The close handling restores the subscription once the server answers again
                prepareAuthenticationAnswer()
                var resubscribeId: Long? = null
                every {
                    mockConnection.send(match<String> { it.contains(""""type":"$SUBSCRIBE_TYPE_SUBSCRIBE_EVENTS"""") })
                } answers {
                    val id = checkNotNull(Regex(""""id":(\d+)""").find(firstArg<String>())?.groupValues?.get(1)?.toLong())
                    resubscribeId = id
                    webSocketListener.onMessage(
                        mockConnection,
                        """{"id":$id,"type":"result","success":true,"result":{}}""",
                    )
                    true
                }
                advanceTimeBy(11.seconds)
                runCurrent()

                val newId = checkNotNull(resubscribeId) { "Subscription should have been re-registered" }
                webSocketListener.onMessage(
                    mockConnection,
                    """{"id":$newId, "type":"event", "event":{"event_type":"state_changed", "time_fired":"2016-11-26T01:37:24.265429+00:00", "data": {"entity_id":"light.bed_light"}}}""",
                )
                assertEquals("light.bed_light", awaitItem().entityId)
            }
        }

        @Test
        fun `Given a failed ping When no connection was established Then nothing is cancelled`() = runTest {
            setupServer(backgroundScope = backgroundScope)

            // Never connected and the socket cannot even be created, so connecting fails without
            // producing a connection for the failed ping to cancel
            every { mockOkHttpClient.newWebSocket(any(), any()) } throws IllegalStateException()

            assertFalse(webSocketCore.ping())
            verify(exactly = 0) { mockConnection.cancel() }
        }
    }
}
