package io.homeassistant.companion.android.common.assist

import android.app.Application
import android.content.pm.PackageManager
import androidx.lifecycle.viewModelScope
import io.homeassistant.companion.android.common.R
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunnerData
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttOutput
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineTtsEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StreamTtsOutputResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TtsOutputResponse
import io.homeassistant.companion.android.common.util.AudioUrlPlayer
import io.homeassistant.companion.android.common.util.PlaybackState
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.common.util.toAudioBytes
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import java.net.URL
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class AssistViewModelBaseTest {

    private lateinit var serverManager: ServerManager
    private lateinit var voiceAudioRecorder: VoiceAudioRecorder
    private lateinit var audioUrlPlayer: AudioUrlPlayer
    private lateinit var application: Application
    private lateinit var webSocketRepository: WebSocketRepository
    private lateinit var audioDataFlow: MutableSharedFlow<ShortArray>
    private lateinit var pipelineEventsFlow: MutableSharedFlow<AssistPipelineEvent>

    @BeforeEach
    fun setUp() {
        serverManager = mockk(relaxed = true)
        voiceAudioRecorder = mockk(relaxed = true)
        audioUrlPlayer = mockk(relaxed = true)
        application = mockk(relaxed = true)
        webSocketRepository = mockk(relaxed = true)

        audioDataFlow = MutableSharedFlow(extraBufferCapacity = 10)
        pipelineEventsFlow = MutableSharedFlow(extraBufferCapacity = 10)

        val packageManager = mockk<PackageManager>()
        every { application.packageManager } returns packageManager
        every { packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) } returns true

        coEvery { voiceAudioRecorder.audioData } returns audioDataFlow
        coEvery { serverManager.webSocketRepository(any()) } returns webSocketRepository
        coEvery { webSocketRepository.sendVoiceData(any(), any()) } returns true
        coEvery {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), any(), any())
        } returns pipelineEventsFlow
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `Given recorder setup When pipeline sends RUN_START and STT_START Then buffered audio is forwarded as one frame`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val samples1 = shortArrayOf(1, 2, 3)
        val samples2 = shortArrayOf(4, 5, 6)
        val handlerId = 42

        // Setup recorder and start pipeline
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        // Emit audio data (should be buffered)
        audioDataFlow.emit(samples1)
        audioDataFlow.emit(samples2)
        advanceUntilIdle()

        // No data should be sent yet
        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }

        // Send RUN_START event with handler ID
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        advanceUntilIdle()

        // Still no data - waiting for STT_START
        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }

        // Send STT_START event
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // Everything buffered is forwarded in a single frame (converted to bytes via toAudioBytes)
        coVerify(exactly = 1) {
            webSocketRepository.sendVoiceData(handlerId, samples1.toAudioBytes() + samples2.toAudioBytes())
        }
    }

    @Test
    fun `Given pipeline started When new audio arrives after STT_START Then it is forwarded immediately`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val samples = shortArrayOf(1, 2, 3)

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        // Start pipeline with RUN_START and STT_START
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // Emit new audio
        audioDataFlow.emit(samples)
        advanceUntilIdle()

        // Should be forwarded immediately (converted to bytes)
        coVerify { webSocketRepository.sendVoiceData(handlerId, samples.toAudioBytes()) }
    }

    @Test
    fun `Given send in progress When more audio arrives Then queued chunks are sent as one frame`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val samples1 = shortArrayOf(1, 2, 3)
        val samples2 = shortArrayOf(4, 5, 6)
        val samples3 = shortArrayOf(7, 8, 9)
        val sendGate = CompletableDeferred<Boolean>()
        coEvery { webSocketRepository.sendVoiceData(any(), any()) } coAnswers { sendGate.await() }

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // First chunk is picked up and its send blocks
        audioDataFlow.emit(samples1)
        advanceUntilIdle()
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(handlerId, samples1.toAudioBytes()) }

        // Chunks arriving meanwhile queue up
        audioDataFlow.emit(samples2)
        audioDataFlow.emit(samples3)
        advanceUntilIdle()

        sendGate.complete(true)
        advanceUntilIdle()

        coVerifyOrder {
            webSocketRepository.sendVoiceData(handlerId, samples1.toAudioBytes())
            webSocketRepository.sendVoiceData(handlerId, samples2.toAudioBytes() + samples3.toAudioBytes())
        }
    }

    @Test
    fun `Given queued audio larger than a frame When STT starts Then it is split into frames`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val halfFrameSamples = MAX_AUDIO_FRAME_BYTES / 2 / Short.SIZE_BYTES
        val samples1 = ShortArray(halfFrameSamples) { 1 }
        val samples2 = ShortArray(halfFrameSamples) { 2 }
        val samples3 = shortArrayOf(3)

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        audioDataFlow.emit(samples1)
        audioDataFlow.emit(samples2)
        audioDataFlow.emit(samples3)
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        coVerifyOrder {
            webSocketRepository.sendVoiceData(handlerId, samples1.toAudioBytes() + samples2.toAudioBytes())
            webSocketRepository.sendVoiceData(handlerId, samples3.toAudioBytes())
        }
        coVerify(exactly = 2) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given active recording When stopRecording with sendRecorded true Then buffer is drained and empty byte array is sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val samples = shortArrayOf(1, 2, 3)

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        // Buffer some data
        audioDataFlow.emit(samples)
        advanceUntilIdle()

        // Start STT via pipeline events
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // Stop recording
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        // Verify order: buffered data (as bytes), then empty byte array
        coVerifyOrder {
            webSocketRepository.sendVoiceData(handlerId, samples.toAudioBytes())
            webSocketRepository.sendVoiceData(handlerId, byteArrayOf())
        }
    }

    @Test
    fun `Given active recording When stopRecording with sendRecorded false Then no data is sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val samples = shortArrayOf(1, 2, 3)

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        // Buffer some data before STT starts
        audioDataFlow.emit(samples)
        advanceUntilIdle()

        // Send RUN_START to set handler ID but not STT_START (simulating early cancellation)
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        advanceUntilIdle()

        // Stop recording without sending
        viewModel.callStopRecording(sendRecorded = false)
        advanceUntilIdle()

        // No voice data should be sent
        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given audio still queued When STT_END received Then queued audio is dropped and no end marker is sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val samples1 = shortArrayOf(1, 2, 3)
        val sendGate = CompletableDeferred<Boolean>()
        coEvery { webSocketRepository.sendVoiceData(any(), any()) } coAnswers { sendGate.await() }

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // First chunk is picked up and its send blocks while more audio queues up
        audioDataFlow.emit(samples1)
        advanceUntilIdle()
        audioDataFlow.emit(shortArrayOf(4, 5, 6))
        audioDataFlow.emit(shortArrayOf(7, 8, 9))
        advanceUntilIdle()

        // The server finished transcribing
        pipelineEventsFlow.emit(createSttEndEvent())
        advanceUntilIdle()

        sendGate.complete(true)
        advanceUntilIdle()

        // Only the chunk already in flight reached the server
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(any(), any()) }
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(handlerId, samples1.toAudioBytes()) }
    }

    @Test
    fun `Given a stopped recording still sending its audio When a new one starts Then only the new one is sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val newHandlerId = 43
        val newSamples = shortArrayOf(4, 5, 6)
        val sendGate = CompletableDeferred<Boolean>()
        coEvery { webSocketRepository.sendVoiceData(42, any()) } coAnswers { sendGate.await() }
        startRecordingWithBlockedSend(viewModel, handlerId = 42)
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        sendGate.complete(true)
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(newHandlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        audioDataFlow.emit(newSamples)
        advanceUntilIdle()

        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(42, byteArrayOf()) }
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(newHandlerId, newSamples.toAudioBytes()) }
    }

    @Test
    fun `Given a recording still capturing When a new one starts Then only the new one captures audio`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        advanceUntilIdle()

        viewModel.setupRecorder()
        advanceUntilIdle()
        assertEquals(1, audioDataFlow.subscriptionCount.value)

        viewModel.callStopRecording(sendRecorded = false)
        advanceUntilIdle()
        assertEquals(0, audioDataFlow.subscriptionCount.value)
    }

    @Test
    fun `Given a first run without response yet When a new one starts Then it continues the same conversation`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 42, conversationId = "test-conv"))
        advanceUntilIdle()

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), conversationId = "test-conv", any())
        }
    }

    @Test
    fun `Given a recording stopped before STT_START When a new one starts Then nothing is sent for the stopped one`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 42))
        advanceUntilIdle()
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a stopped recording still sending its audio When a text is sent Then the rest of the recording is dropped`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val sendGate = CompletableDeferred<Boolean>()
        coEvery { webSocketRepository.sendVoiceData(42, any()) } coAnswers { sendGate.await() }
        startRecordingWithBlockedSend(viewModel, handlerId = 42)
        audioDataFlow.emit(shortArrayOf(4, 5, 6)) // Queued behind the blocked send
        advanceUntilIdle()
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        viewModel.runTextPipeline("Hello")
        advanceUntilIdle()
        sendGate.complete(true)
        advanceUntilIdle()

        // Only the frame that was already being sent
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given an answer streamed from RUN_START When the pipeline is cleared Then the next answer plays from TTS_END`() = runTest {
        every { audioUrlPlayer.playAudio(any(), any(), any()) } returns flow { awaitCancellation() }
        val connectionStateProvider = mockk<ServerConnectionStateProvider>()
        coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(anyNullable()) } returns
            flowOf(UrlState.HasUrl(URL("http://test-ha.local")))
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 42, ttsUrl = "/streamed.mp3"))
        advanceUntilIdle()

        viewModel.callClearPipelineData()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 43))
        pipelineEventsFlow.emit(
            AssistPipelineEvent(
                type = AssistPipelineEventType.TTS_END,
                data = AssistPipelineTtsEnd(TtsOutputResponse(mimeType = "audio/mpeg", url = "/complete.mp3")),
            ),
        )
        advanceUntilIdle()

        verify(exactly = 1) { audioUrlPlayer.playAudio("http://test-ha.local/complete.mp3", any(), any()) }
    }

    @Test
    fun `Given a stopped recording still sending its audio When the server changes Then its end marker is not sent to the new server`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val newServerRepository = mockk<WebSocketRepository>(relaxed = true)
        coEvery { serverManager.webSocketRepository(2) } returns newServerRepository
        val sendGate = CompletableDeferred<Boolean>()
        coEvery { webSocketRepository.sendVoiceData(any(), any()) } coAnswers { sendGate.await() }
        startRecordingWithBlockedSend(viewModel, handlerId = 42)
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        viewModel.selectServer(2)
        sendGate.complete(true)
        advanceUntilIdle()

        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(42, byteArrayOf()) }
        coVerify(exactly = 0) { newServerRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a recording stopped before RUN_START When the server is ready Then its audio and end marker are sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val samples = shortArrayOf(1, 2, 3)
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        audioDataFlow.emit(samples)
        advanceUntilIdle()

        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()
        audioDataFlow.emit(shortArrayOf(4, 5, 6)) // Said after the stop, must not be captured
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 42))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        coVerifyOrder {
            webSocketRepository.sendVoiceData(42, samples.toAudioBytes())
            webSocketRepository.sendVoiceData(42, byteArrayOf())
        }
        coVerify(exactly = 2) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a recording stopped before RUN_START When a new one replaces it Then nothing of the stopped one is sent`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        audioDataFlow.emit(shortArrayOf(1, 2, 3))
        advanceUntilIdle()
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 43))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a recording stopped before RUN_START When the pipeline ends without starting Then its audio is released`() = runTest {
        val connectionLost = CompletableDeferred<Unit>()
        coEvery {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), any(), any())
        } returns flow { connectionLost.await() }
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        audioDataFlow.emit(shortArrayOf(1, 2, 3))
        advanceUntilIdle()
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        connectionLost.complete(Unit)
        advanceUntilIdle()

        // Nothing is left waiting for the server with the recorded audio
        assertTrue(viewModel.viewModelScope.coroutineContext.job.children.none { it.isActive })
        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a recording started ahead of the pipeline When the pipeline cannot be started Then it can be used again`() = runTest {
        coEvery {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), any(), any())
        } throws IllegalStateException("Not connected")
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.startProactiveRecording()

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        assertEquals(AssistViewModelBase.AssistInputMode.VOICE_INACTIVE, viewModel.getInput())
        assertEquals(0, audioDataFlow.subscriptionCount.value)
    }

    @Test
    fun `Given no binaryHandlerId When stopRecording Then jobs are cancelled without sending`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        advanceUntilIdle()

        audioDataFlow.emit(shortArrayOf(1, 2, 3))
        advanceUntilIdle()

        // Stop without ever receiving RUN_START (no handler ID)
        viewModel.callStopRecording(sendRecorded = true)
        advanceUntilIdle()

        // No voice data should be sent since there's no handler
        coVerify(exactly = 0) { webSocketRepository.sendVoiceData(any(), any()) }
    }

    @Test
    fun `Given a recording failing When the error is reported Then it is delivered from the main dispatcher`() = runTest {
        coEvery { voiceAudioRecorder.audioData } returns flow { throw IllegalStateException("Microphone busy") }
        // Its own scheduler, so the failure happens before anything runs on the main dispatcher
        val audioScheduler = TestCoroutineScheduler()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(audioScheduler))
        viewModel.setupRecorder()

        audioScheduler.runCurrent()
        assertTrue(viewModel.receivedErrors.isEmpty())

        runCurrent()
        assertEquals(1, viewModel.receivedErrors.size)
    }

    @Test
    fun `Given a recording failing When it was replaced by a new one Then its error is not reported`() = runTest {
        var recordings = 0
        coEvery { voiceAudioRecorder.audioData } returns flow {
            if (recordings++ == 0) throw IllegalStateException("Microphone busy")
            awaitCancellation()
        }
        val audioScheduler = TestCoroutineScheduler()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(audioScheduler))
        viewModel.setupRecorder()
        audioScheduler.runCurrent()

        viewModel.setupRecorder()
        audioScheduler.runCurrent()
        runCurrent()

        assertTrue(viewModel.receivedErrors.isEmpty())
    }

    @Test
    fun `Given a recording failing When it was stopped Then its error is not reported`() = runTest {
        coEvery { voiceAudioRecorder.audioData } returns flow { throw IllegalStateException("Microphone busy") }
        val audioScheduler = TestCoroutineScheduler()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(audioScheduler))
        viewModel.setupRecorder()
        audioScheduler.runCurrent()

        viewModel.callStopRecording()
        runCurrent()

        assertTrue(viewModel.receivedErrors.isEmpty())
    }

    @Test
    fun `Given multiple audio chunks When STT starts Then all chunks are forwarded in order`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val chunks = (1..10).map { shortArrayOf(it.toShort()) }

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        // Buffer multiple chunks
        chunks.forEach { audioDataFlow.emit(it) }
        advanceUntilIdle()

        // Start STT via pipeline events
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // All chunks are sent in order within a single frame (converted to bytes)
        val expectedFrame = chunks.fold(byteArrayOf()) { frame, chunk -> frame + chunk.toAudioBytes() }
        coVerify(exactly = 1) { webSocketRepository.sendVoiceData(handlerId, expectedFrame) }
    }

    @Test
    fun `Given voice pipeline When RUN_START received Then PipelineStarted event is emitted`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        advanceUntilIdle()

        assertEquals(listOf(AssistEvent.PipelineStarted), viewModel.receivedEvents)
    }

    @Test
    fun `Given a pipeline that cannot be started When running it Then the error message is emitted`() = runTest {
        every { application.getString(R.string.assist_error) } returns "error"
        // The subscription of a pipeline that cannot be started completes without any event
        coEvery {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), any(), any())
        } returns emptyFlow()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        val event = viewModel.receivedEvents.single() as AssistEvent.Message.Output
        assertEquals("error", event.message)
    }

    @Test
    fun `Given a pipeline completing after its run ended When running it Then no error message is emitted`() = runTest {
        coEvery {
            webSocketRepository.runAssistPipelineForVoice(any(), any(), any(), any(), any())
        } returns flowOf(AssistPipelineEvent(type = AssistPipelineEventType.RUN_END, data = null))
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        assertEquals(listOf(AssistEvent.PipelineEnded), viewModel.receivedEvents)
    }

    @Test
    fun `Given voice pipeline When duplicate wake-up error received Then Dismiss event is emitted`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(createErrorEvent(code = "duplicate_wake_up_detected"))
        advanceUntilIdle()

        assertEquals(listOf(AssistEvent.Dismiss), viewModel.receivedEvents)
    }

    @Test
    fun `Given wake word phrase When voice pipeline started Then phrase is passed to WebSocket`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val wakePhrase = "Hey Jarvis"

        viewModel.setupRecorder()
        viewModel.runVoicePipeline(wakeWordPhrase = wakePhrase)
        advanceUntilIdle()

        coVerify {
            webSocketRepository.runAssistPipelineForVoice(
                sampleRate = any(),
                outputTts = any(),
                pipelineId = any(),
                conversationId = any(),
                wakeWordPhrase = wakePhrase,
            )
        }
    }

    @Test
    fun `Given no wake word phrase When voice pipeline started Then phrase is null in WebSocket call`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        coVerify {
            webSocketRepository.runAssistPipelineForVoice(
                sampleRate = any(),
                outputTts = any(),
                pipelineId = any(),
                conversationId = any(),
                wakeWordPhrase = null,
            )
        }
    }

    @Test
    fun `Given external audio strategy When pipeline runs Then external audio is forwarded`() = runTest {
        val externalAudioFlow = MutableSharedFlow<ShortArray>(extraBufferCapacity = 10)
        val externalStrategy = object : AssistAudioStrategy {
            override val audioData = externalAudioFlow
            override val wakeWordDetected: Flow<String> = emptyFlow()
            override fun requestFocus() {}
            override fun abandonFocus() {}
        }
        val externalVm = TestAssistViewModel(
            audioStrategy = externalStrategy,
            audioDispatcher = StandardTestDispatcher(testScheduler),
        )

        val handlerId = 42
        val samples = shortArrayOf(10, 20, 30)

        externalVm.setupRecorder()
        externalVm.runVoicePipeline()
        advanceUntilIdle()

        // Emit via external audio source
        externalAudioFlow.emit(samples)
        advanceUntilIdle()

        // Start STT
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        // External audio should be forwarded to pipeline (converted to bytes)
        coVerify { webSocketRepository.sendVoiceData(handlerId, samples.toAudioBytes()) }
    }

    @Test
    fun `Given external audio strategy When stopRecording called Then strategy abandonFocus is called`() = runTest {
        var focusAbandoned = false
        val externalStrategy = object : AssistAudioStrategy {
            override val audioData = MutableSharedFlow<ShortArray>()
            override val wakeWordDetected: Flow<String> = emptyFlow()
            override fun requestFocus() {}
            override fun abandonFocus() {
                focusAbandoned = true
            }
        }
        val externalVm = TestAssistViewModel(
            audioStrategy = externalStrategy,
            audioDispatcher = StandardTestDispatcher(testScheduler),
        )

        externalVm.setupRecorder()
        advanceUntilIdle()

        externalVm.callStopRecording(sendRecorded = false)
        advanceUntilIdle()

        // The external strategy's abandonFocus should be called
        assertTrue(focusAbandoned, "External strategy abandonFocus should be called")
    }

    @Test
    fun `Given audio collection fails When recorder is running Then onError is called`() = runTest {
        val audioError = RuntimeException("Microphone access lost")
        val errorStrategy = object : AssistAudioStrategy {
            override val audioData = flow<ShortArray> { throw audioError }
            override val wakeWordDetected: Flow<String> = emptyFlow()
            override fun requestFocus() {}
            override fun abandonFocus() {}
        }
        val viewModel = TestAssistViewModel(
            audioStrategy = errorStrategy,
            audioDispatcher = StandardTestDispatcher(testScheduler),
        )

        viewModel.setupRecorder()
        advanceUntilIdle()

        assertEquals(1, viewModel.receivedErrors.size)
        assertEquals("Microphone access lost", viewModel.receivedErrors.first().message)
    }

    @Test
    fun `Given sending voice data fails When consumer forwards audio Then onError is called`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        val handlerId = 42
        val sendError = RuntimeException("WebSocket disconnected")
        coEvery { webSocketRepository.sendVoiceData(any(), any()) } throws sendError

        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        audioDataFlow.emit(shortArrayOf(1, 2, 3))
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        advanceUntilIdle()

        assertEquals(1, viewModel.receivedErrors.size)
        assertEquals("WebSocket disconnected", viewModel.receivedErrors.first().message)
    }

    @Test
    fun `Given STT_END with transcribed text When event received Then Message Input event is emitted`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(
            createSttEndEvent(
                data = AssistPipelineSttEnd(
                    sttOutput = AssistPipelineSttOutput(text = "Turn off bedroom lamp"),
                ),
            ),
        )
        advanceUntilIdle()

        val inputEvents = viewModel.receivedEvents.filterIsInstance<AssistEvent.Message.Input>()
        assertEquals(listOf("Turn off bedroom lamp"), inputEvents.map { it.message })
    }

    @Test
    fun `Given STT_END with null text When event received Then no Message Input event is emitted`() = runTest {
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(
            createSttEndEvent(
                data = AssistPipelineSttEnd(
                    sttOutput = AssistPipelineSttOutput(text = null),
                ),
            ),
        )
        advanceUntilIdle()

        assertTrue(viewModel.receivedEvents.none { it is AssistEvent.Message.Input })
    }

    @Test
    fun `Given RUN_START with fractional timeout When streaming TTS plays Then audioUrlPlayer receives fractional Duration`() = runTest {
        setupStreamingTtsPlayback()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartWithTtsEvent(timeout = 30.5.seconds))
        advanceUntilIdle()

        verify {
            audioUrlPlayer.playAudio(
                "http://test-ha.local/api/tts_proxy/test.mp3",
                timeout = 30.5.seconds,
            )
        }
    }

    @ParameterizedTest
    @ValueSource(doubles = [0.0, -5.0, Double.POSITIVE_INFINITY])
    fun `Given RUN_START with invalid timeout When streaming TTS plays Then audioUrlPlayer receives null timeout`(
        timeout: Double,
    ) = runTest {
        setupStreamingTtsPlayback()
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))

        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartWithTtsEvent(timeout = timeout.seconds))
        advanceUntilIdle()

        verify {
            audioUrlPlayer.playAudio(
                "http://test-ha.local/api/tts_proxy/test.mp3",
                timeout = null,
            )
        }
    }

    private fun setupStreamingTtsPlayback() {
        val connectionStateProvider = mockk<ServerConnectionStateProvider>()
        coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow() } returns flowOf(UrlState.HasUrl(URL("http://test-ha.local")))
        every { audioUrlPlayer.playAudio(any(), any(), any()) } returns flowOf(PlaybackState.STOP_PLAYING)
    }

    private fun createRunStartWithTtsEvent(timeout: Duration?): AssistPipelineEvent {
        return AssistPipelineEvent(
            type = AssistPipelineEventType.RUN_START,
            data = AssistPipelineRunStart(
                pipeline = "test-pipeline",
                language = "en",
                runnerData = AssistPipelineRunnerData(sttBinaryHandlerId = 1, timeout = timeout),
                ttsOutput = StreamTtsOutputResponse(
                    mimeType = "audio/mpeg",
                    url = "/api/tts_proxy/test.mp3",
                    streamResponse = true,
                ),
            ),
        )
    }

    @Test
    fun `Given an answer streamed from RUN_START When it has been played Then the player is released`() = runTest {
        val answerEnd = CompletableDeferred<Unit>()
        var isPlayerReleased = false
        every { audioUrlPlayer.playAudio(any(), any(), any()) } returns flow {
            emit(PlaybackState.PLAYING)
            answerEnd.await()
            emit(PlaybackState.STOP_PLAYING)
            awaitCancellation() // The player is kept until the collection is cancelled
        }.onCompletion { isPlayerReleased = true }
        val connectionStateProvider = mockk<ServerConnectionStateProvider>()
        coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(anyNullable()) } returns
            MutableStateFlow(UrlState.HasUrl(URL("http://test-ha.local")))
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 1, ttsUrl = "/api/tts_proxy/test.mp3"))
        advanceUntilIdle()
        assertFalse(isPlayerReleased)

        answerEnd.complete(Unit)
        advanceUntilIdle()

        assertTrue(isPlayerReleased)
        assertEquals(1, viewModel.receivedEvents.count { it is AssistEvent.PlaybackFinished })
    }

    @Test
    fun `Given an answer that cannot be played When RUN_START is received Then the playback is not reported as finished`() = runTest {
        every { audioUrlPlayer.playAudio(any(), any(), any()) } returns emptyFlow()
        val connectionStateProvider = mockk<ServerConnectionStateProvider>()
        coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
        every { connectionStateProvider.urlFlow(anyNullable()) } returns
            flowOf(UrlState.HasUrl(URL("http://test-ha.local")))
        val viewModel = TestAssistViewModel(audioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.runVoicePipeline()
        advanceUntilIdle()

        pipelineEventsFlow.emit(createRunStartEvent(handlerId = 1, ttsUrl = "/api/tts_proxy/test.mp3"))
        advanceUntilIdle()

        assertEquals(0, viewModel.receivedEvents.count { it is AssistEvent.PlaybackFinished })
    }

    private fun createRunStartEvent(
        handlerId: Int,
        conversationId: String? = null,
        ttsUrl: String? = null,
    ): AssistPipelineEvent {
        return AssistPipelineEvent(
            type = AssistPipelineEventType.RUN_START,
            data = AssistPipelineRunStart(
                pipeline = "test-pipeline",
                language = "en",
                runnerData = AssistPipelineRunnerData(sttBinaryHandlerId = handlerId),
                conversationId = conversationId,
                ttsOutput = ttsUrl?.let {
                    StreamTtsOutputResponse(mimeType = "audio/mpeg", url = it, streamResponse = true)
                },
            ),
        )
    }

    /** Starts a recording whose first audio is being sent, which the test keeps from completing. */
    private suspend fun TestScope.startRecordingWithBlockedSend(viewModel: TestAssistViewModel, handlerId: Int) {
        viewModel.setupRecorder()
        viewModel.runVoicePipeline()
        advanceUntilIdle()
        pipelineEventsFlow.emit(createRunStartEvent(handlerId))
        pipelineEventsFlow.emit(createSttStartEvent())
        audioDataFlow.emit(shortArrayOf(1, 2, 3))
        advanceUntilIdle()
    }

    private fun createSttStartEvent(): AssistPipelineEvent {
        return AssistPipelineEvent(
            type = AssistPipelineEventType.STT_START,
            data = null,
        )
    }

    private fun createSttEndEvent(data: AssistPipelineSttEnd? = null): AssistPipelineEvent {
        return AssistPipelineEvent(
            type = AssistPipelineEventType.STT_END,
            data = data,
        )
    }

    private fun createErrorEvent(code: String, message: String? = null): AssistPipelineEvent {
        return AssistPipelineEvent(
            type = AssistPipelineEventType.ERROR,
            data = AssistPipelineError(code = code, message = message),
        )
    }

    /**
     * Test implementation of AssistViewModelBase for testing purposes.
     */
    private inner class TestAssistViewModel(
        audioStrategy: AssistAudioStrategy = DefaultAssistAudioStrategy(voiceAudioRecorder),
        audioDispatcher: CoroutineDispatcher,
    ) : AssistViewModelBase(serverManager, audioStrategy, audioUrlPlayer, application, audioDispatcher) {

        private var inputMode: AssistInputMode? = null

        override fun getInput(): AssistInputMode? = inputMode

        override fun setInput(inputMode: AssistInputMode) {
            this.inputMode = inputMode
        }

        val receivedEvents = mutableListOf<AssistEvent>()
        val receivedErrors = mutableListOf<Throwable>()

        fun setupRecorder() {
            setupRecorder(onError = { receivedErrors += it })
        }

        fun runVoicePipeline(
            pipeline: AssistPipelineResponse? = null,
            wakeWordPhrase: String? = null,
        ) {
            runAssistPipelineInternal(
                text = null, // null means voice pipeline
                pipeline = pipeline,
                wakeWordPhrase = wakeWordPhrase,
                onEvent = { receivedEvents += it },
            )
        }

        fun startProactiveRecording() {
            setupRecorder()
            inputMode = AssistInputMode.VOICE_ACTIVE
            recorderProactive = true
        }

        fun runTextPipeline(text: String) {
            runAssistPipelineInternal(text = text, pipeline = null, onEvent = { receivedEvents += it })
        }

        fun callClearPipelineData() {
            clearPipelineData()
        }

        fun selectServer(serverId: Int) {
            selectedServerId = serverId
        }

        fun callStopRecording(sendRecorded: Boolean = true) {
            stopRecording(sendRecorded)
        }
    }
}
