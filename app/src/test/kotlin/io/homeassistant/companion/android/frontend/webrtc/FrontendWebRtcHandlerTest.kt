package io.homeassistant.companion.android.frontend.webrtc

import android.media.AudioManager
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.frontend.externalbus.FrontendExternalBusRepository
import io.homeassistant.companion.android.frontend.externalbus.frontendExternalBusJson
import io.homeassistant.companion.android.frontend.externalbus.incoming.WebRtcStreamType
import io.homeassistant.companion.android.frontend.externalbus.outgoing.OutgoingExternalBusMessage
import io.homeassistant.companion.android.frontend.permissions.PermissionManager
import io.homeassistant.companion.android.webrtc.core.AudioReceiver
import io.homeassistant.companion.android.webrtc.core.AudioSender
import io.homeassistant.companion.android.webrtc.core.ConnectionState
import io.homeassistant.companion.android.webrtc.core.MediaOptions
import io.homeassistant.companion.android.webrtc.core.RtcStatsSnapshot
import io.homeassistant.companion.android.webrtc.core.SessionFailure
import io.homeassistant.companion.android.webrtc.core.VideoReceiver
import io.homeassistant.companion.android.webrtc.core.WebRtcSession
import io.homeassistant.companion.android.webrtc.core.WebRtcSessionFactory
import io.homeassistant.companion.android.webrtc.core.signaling.SignalingClient
import io.homeassistant.companion.android.webrtc.signaling.HaSignalingClient
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private const val SERVER_ID = 1

private class FakeWebRtcSession : WebRtcSession {
    val stateFlow = MutableStateFlow<ConnectionState>(ConnectionState.Idle)
    override val state: StateFlow<ConnectionState> = stateFlow
    override val videoIn: VideoReceiver? = null
    override val audioIn: AudioReceiver? = null
    override val audioOut: AudioSender? = null
    var started = false
    var released = false
    var releaseGate: CompletableDeferred<Unit>? = null

    override fun observeStats(interval: Duration): Flow<RtcStatsSnapshot> = emptyFlow()
    override suspend fun start() {
        started = true
    }
    override suspend fun stop() {}
    override suspend fun release() {
        releaseGate?.await()
        released = true
    }
}

private class FakeWebRtcSessionFactory : WebRtcSessionFactory {
    val created = mutableListOf<FakeWebRtcSession>()
    var lastSignalingClient: SignalingClient? = null
    var lastMediaOptions: MediaOptions? = null

    /** When set, [create] suspends on it so a test can act while a session is being created. */
    var createGate: CompletableDeferred<Unit>? = null

    /** When set, [create] throws it instead of returning a session, to simulate a factory failure. */
    var createError: Throwable? = null

    override suspend fun create(signalingClient: SignalingClient, mediaOptions: MediaOptions): WebRtcSession {
        createGate?.await()
        createError?.let { throw it }
        lastSignalingClient = signalingClient
        lastMediaOptions = mediaOptions
        return FakeWebRtcSession().also { created += it }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class FrontendWebRtcHandlerTest {

    private val factory = FakeWebRtcSessionFactory()
    private val serverManager: ServerManager = mockk(relaxed = true)
    private val permissionManager: PermissionManager = mockk()
    private val externalBus: FrontendExternalBusRepository = mockk(relaxed = true)
    private val audioManager: AudioManager = mockk(relaxed = true)
    private val sent = mutableListOf<OutgoingExternalBusMessage>()

    private fun createHandler(): FrontendWebRtcHandler {
        coEvery { externalBus.send(capture(sent)) } returns Unit
        return FrontendWebRtcHandler(
            webRtcSessionFactory = factory,
            serverManager = serverManager,
            permissionManager = permissionManager,
            externalBusRepository = externalBus,
            audioManager = audioManager,
        )
    }

    private fun OutgoingExternalBusMessage.asJson(): JsonObject = frontendExternalBusJson.encodeToJsonElement<OutgoingExternalBusMessage>(this).jsonObject

    private fun OutgoingExternalBusMessage.errorCode(): String = asJson().getValue("error").jsonObject.getValue("code").jsonPrimitive.content

    private fun OutgoingExternalBusMessage.stoppedCode(): String = asJson().getValue("payload").jsonObject.getValue("code").jsonPrimitive.content

    private fun OutgoingExternalBusMessage.command(): String = asJson().getValue("command").jsonPrimitive.content

    private fun factorySessionId(index: Int): String {
        val sessionIds = sent.mapNotNull {
            it.asJson()["result"]?.jsonObject?.get("session_id")?.jsonPrimitive?.content
        }
        return sessionIds[index]
    }

    @Test
    fun `Given a start When the session connects Then a mic-only session is created and a session id is replied`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()

        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()

        assertEquals(1, factory.created.size)
        assertTrue(factory.lastSignalingClient is HaSignalingClient)
        assertEquals(MediaOptions(videoIn = false, audioIn = false, audioOut = true), factory.lastMediaOptions)
        assertTrue(factory.created.single().started)

        factory.created.single().stateFlow.value = ConnectionState.Connected
        runCurrent()

        val result = sent.single().asJson()
        assertTrue(result.getValue("success").jsonPrimitive.boolean)
        assertTrue("session_id" in result.getValue("result").jsonObject)
    }

    @Test
    fun `Given a connected session When it later fails Then stopped with the failure code is sent, not a second result`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()
        val session = factory.created.single()
        session.stateFlow.value = ConnectionState.Connected
        runCurrent()

        session.stateFlow.value = ConnectionState.Failed(SessionFailure.ConnectionLost)
        runCurrent()

        assertEquals(2, sent.size)
        assertTrue(sent[0].asJson().getValue("success").jsonPrimitive.boolean)
        assertEquals("webrtc/stream/stopped", sent[1].command())
        assertEquals("connection_failed", sent[1].stoppedCode())
        assertTrue(session.released)
    }

    @Test
    fun `Given a start When it fails before connecting Then a signaling_failed error result is sent`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()

        factory.created.single().stateFlow.value =
            ConnectionState.Failed(SessionFailure.Signaling("nope"))
        runCurrent()

        val result = sent.single().asJson()
        assertFalse(result.getValue("success").jsonPrimitive.boolean)
        // The HA code is not a frontend error code, so the fixed "signaling_failed" is sent instead.
        assertEquals("signaling_failed", sent.single().errorCode())
    }

    @Test
    fun `Given a session that never connects When the connect timeout elapses Then a timeout error is replied and the session released`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()
        // Session created but still stuck before connecting: no reply yet.
        assertEquals(1, factory.created.size)
        assertTrue(sent.isEmpty())

        advanceTimeBy(26.seconds)
        runCurrent()

        assertEquals("timeout", sent.single().errorCode())
        assertTrue(factory.created.single().released)
    }

    @Test
    fun `Given microphone permission denied When starting Then an error is replied and no session is created`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns false
        val handler = createHandler()

        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()

        assertEquals(0, factory.created.size)
        assertEquals("microphone_denied", sent.single().errorCode())
    }

    @Test
    fun `Given no API for the server When starting Then a server_unavailable error is replied and no session is created`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        coEvery { serverManager.webSocketRepository(SERVER_ID) } throws IllegalStateException("no server")
        val handler = createHandler()

        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()

        assertEquals(0, factory.created.size)
        assertEquals("server_unavailable", sent.single().errorCode())
    }

    @Test
    fun `Given an unsupported stream type When starting Then an error is replied and no session is created`() = runTest {
        val handler = createHandler()

        handler.start(
            scope = backgroundScope,
            serverId = SERVER_ID,
            messageId = 5,
            streamType = WebRtcStreamType.UNKNOWN,
            entityId = "camera.front_door",
        )
        runCurrent()

        assertEquals(0, factory.created.size)
        assertEquals("unsupported_stream_type", sent.single().errorCode())
    }

    @Test
    fun `Given an unknown session When stopping Then nothing happens`() = runTest {
        val handler = createHandler()
        handler.stop("does-not-exist")
    }

    @Test
    fun `Given two connected sessions When they stop one after the other Then communication mode is restored after the last`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        coEvery { audioManager.mode } returns AudioManager.MODE_NORMAL
        val modes = mutableListOf<Int>()
        every { audioManager.mode = capture(modes) } returns Unit
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 1, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.a")
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 2, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.b")
        factory.created.forEach { it.stateFlow.value = ConnectionState.Connected }
        runCurrent()

        handler.stop(factorySessionId(0))
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION), modes)

        handler.stop(factorySessionId(1))
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL), modes)
    }

    @ParameterizedTest
    @ValueSource(ints = [0, 1])
    fun `Given two streams when one release suspends on a page switch then the other stops and audio stays in communication mode`(slowIndex: Int) = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        every { audioManager.mode } returns AudioManager.MODE_NORMAL
        val modes = mutableListOf<Int>()
        every { audioManager.mode = capture(modes) } returns Unit
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 1, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.a")
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 2, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.b")
        factory.created.forEach { it.stateFlow.value = ConnectionState.Connected }
        runCurrent()
        sent.clear()

        val slow = factory.created[slowIndex]
        val gate = CompletableDeferred<Unit>()
        slow.releaseGate = gate
        val stop = launch { handler.stopAll() }
        runCurrent()

        try {
            assertTrue(factory.created.single { it !== slow }.released)
            assertFalse(slow.released)
            assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION), modes)
        } finally {
            gate.complete(Unit)
        }
        stop.join()
        assertTrue(slow.released)
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL), modes)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Given a connected session When the frontend stops it Then it is released silently without a stopped notification`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()
        factory.created.single().stateFlow.value = ConnectionState.Connected
        runCurrent()
        val sessionId = factorySessionId(0)
        sent.clear()

        handler.stop(sessionId)
        runCurrent()

        // A frontend-requested stop is silent: stopped is only for ends the frontend did not ask for.
        assertTrue(sent.isEmpty())
        assertTrue(factory.created.single().released)
    }

    @Test
    fun `Given active sessions When stopAll notifies the frontend Then an interrupted stopped is sent for each`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 1, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.a")
        runCurrent()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 2, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.b")
        runCurrent()
        factory.created.forEach { it.stateFlow.value = ConnectionState.Connected }
        runCurrent()
        sent.clear()

        handler.stopAll(notifyFrontend = true)
        runCurrent()

        assertEquals(2, sent.size)
        assertTrue(sent.all { it.command() == "webrtc/stream/stopped" })
        assertTrue(sent.all { it.stoppedCode() == "interrupted" })
        assertTrue(factory.created.all { it.released })
    }

    @Test
    fun `Given active sessions When stopAll without notifying Then no stopped is sent`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 1, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.a")
        runCurrent()
        factory.created.single().stateFlow.value = ConnectionState.Connected
        runCurrent()
        sent.clear()

        handler.stopAll()
        runCurrent()

        assertTrue(sent.isEmpty())
        assertTrue(factory.created.single().released)
    }

    @Test
    fun `Given a start awaiting the permission When a silent stopAll runs Then nothing is opened and no reply is sent`() = runTest {
        val permissionGate = CompletableDeferred<Boolean>()
        coEvery { permissionManager.checkMicrophonePermission() } coAnswers { permissionGate.await() }
        val modes = mutableListOf<Int>()
        every { audioManager.mode = capture(modes) } returns Unit
        val handler = createHandler()
        // The start suspends in the permission request, so it runs in the background
        backgroundScope.launch {
            handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        }
        runCurrent()

        // The page went away while the permission dialog was up (a silent, page-gone teardown).
        handler.stopAll()
        permissionGate.complete(true)
        runCurrent()

        assertEquals(0, factory.created.size)
        assertTrue(modes.isEmpty(), "The audio mode must not be touched for an abandoned start")
        // No reply: the request's id belongs to the gone page and could collide with the next one.
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Given a start creating its session When a silent stopAll runs Then the session is released and no reply is sent`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        coEvery { audioManager.mode } returns AudioManager.MODE_NORMAL
        val modes = mutableListOf<Int>()
        every { audioManager.mode = capture(modes) } returns Unit
        factory.createGate = CompletableDeferred()
        val handler = createHandler()
        // The start suspends in the session creation, so it runs in the background
        backgroundScope.launch {
            handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        }
        runCurrent()

        handler.stopAll()
        factory.createGate?.complete(Unit)
        runCurrent()

        val session = factory.created.single()
        assertFalse(session.started)
        assertTrue(session.released)
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL), modes)
        // Silent teardown of a page-gone start: released, but no reply to the stale request.
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Given a start creating its session When a notifying stopAll runs Then the request fails interrupted`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        factory.createGate = CompletableDeferred()
        val handler = createHandler()
        backgroundScope.launch {
            handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        }
        runCurrent()

        // The page survives (e.g. backgrounding), so the still-open start request is failed.
        handler.stopAll(notifyFrontend = true)
        factory.createGate?.complete(Unit)
        runCurrent()

        assertEquals("interrupted", sent.single().errorCode())
        assertTrue(factory.created.single().released)
    }

    @Test
    fun `Given a connected session and a start creating its session When the first stops and the second is cancelled Then communication mode is entered once and restored once`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        coEvery { audioManager.mode } returns AudioManager.MODE_NORMAL
        val modes = mutableListOf<Int>()
        every { audioManager.mode = capture(modes) } returns Unit
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 1, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.a")
        runCurrent()
        factory.created.single().stateFlow.value = ConnectionState.Connected
        runCurrent()
        val connectedSessionId = factorySessionId(0)
        sent.clear()
        factory.createGate = CompletableDeferred()
        val startJob = backgroundScope.launch {
            handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 2, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.b")
        }
        runCurrent()
        // Entered communication mode once (on the first session), not again for the second
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION), modes)

        handler.stop(connectedSessionId)
        runCurrent()
        // Still in communication mode while the second start is in progress
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION), modes)

        // The ViewModel is cleared while the session factory is still initialising
        startJob.cancel()
        runCurrent()

        // Restored to the previous mode once, only after the last session is gone
        assertEquals(listOf(AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_NORMAL), modes)
        assertEquals(1, factory.created.size)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Given a session still connecting When stopAll notifies the frontend Then the start request fails instead of a stopped notification`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()
        assertTrue(sent.isEmpty())

        handler.stopAll(notifyFrontend = true)
        runCurrent()

        // The frontend still awaits the reply to its start, so that is where the interruption goes
        val reply = sent.single().asJson()
        assertEquals("result", reply.getValue("type").jsonPrimitive.content)
        assertEquals("interrupted", sent.single().errorCode())
        assertTrue(factory.created.single().released)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given a stream being released When the next page reuses the message id Then only the new start gets a reply`(cancelCaller: Boolean) = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        val previous = factory.created.single()
        val gate = CompletableDeferred<Unit>()
        previous.releaseGate = gate
        val stop = launch { handler.stopAll(notifyFrontend = true) }
        runCurrent()

        if (cancelCaller) stop.cancel()
        handler.stopAll()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        gate.complete(Unit)
        stop.join()

        assertTrue(previous.released)
        assertTrue(sent.isEmpty())
        factory.created.last().stateFlow.value = ConnectionState.Connected
        runCurrent()
        assertTrue(sent.single().asJson().getValue("success").jsonPrimitive.boolean)
    }

    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `Given a page is replaced during server lookup When it completes Then no session is created and no reply is sent`(available: Boolean) = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val gate = CompletableDeferred<Unit>()
        coEvery { serverManager.webSocketRepository(SERVER_ID) } coAnswers {
            gate.await()
            check(available) { "no server" }
            mockk()
        }
        val handler = createHandler()
        val start = launch {
            handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        }
        runCurrent()

        handler.stopAll()
        gate.complete(Unit)
        start.join()

        assertTrue(factory.created.isEmpty())
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `Given the factory fails to create the session When starting Then an unknown error is replied and nothing crashes`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        factory.createError = IllegalStateException("native init failed")
        val handler = createHandler()

        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()

        assertEquals("unknown", sent.single().errorCode())
        assertTrue(factory.created.isEmpty())
    }

    @Test
    fun `Given a session still connecting When stopAll without notifying Then it is released silently`() = runTest {
        coEvery { permissionManager.checkMicrophonePermission() } returns true
        val handler = createHandler()
        handler.start(scope = backgroundScope, serverId = SERVER_ID, messageId = 5, streamType = WebRtcStreamType.MICROPHONE, entityId = "camera.front_door")
        runCurrent()
        assertTrue(sent.isEmpty())

        handler.stopAll()
        runCurrent()

        // The page is gone (no notify), so the still-open start request is dropped without a reply.
        assertTrue(sent.isEmpty())
        assertTrue(factory.created.single().released)
    }
}
