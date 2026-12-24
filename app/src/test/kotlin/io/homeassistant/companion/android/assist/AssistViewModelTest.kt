package io.homeassistant.companion.android.assist

import android.app.Application
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import app.cash.turbine.test
import io.homeassistant.companion.android.assist.service.WakeWordCommand
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.common.R as commonR
import io.homeassistant.companion.android.common.assist.AssistAudioStrategy
import io.homeassistant.companion.android.common.assist.AssistChimeUseCase
import io.homeassistant.companion.android.common.assist.AssistViewModelBase
import io.homeassistant.companion.android.common.data.integration.IntegrationRepository
import io.homeassistant.companion.android.common.data.servers.ServerConnectionStateProvider
import io.homeassistant.companion.android.common.data.servers.ServerManager
import io.homeassistant.companion.android.common.data.servers.UrlState
import io.homeassistant.companion.android.common.data.websocket.WebSocketRepository
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistChatLogDelta
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineError
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEvent
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineEventType
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineIntentProgress
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineListResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunStart
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineRunnerData
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineSttOutput
import io.homeassistant.companion.android.common.data.websocket.impl.entities.AssistPipelineTtsEnd
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ConversationResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ConversationSpeechPlainResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.ConversationSpeechResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.GetConfigResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.StreamTtsOutputResponse
import io.homeassistant.companion.android.common.data.websocket.impl.entities.TtsOutputResponse
import io.homeassistant.companion.android.common.util.AudioUrlPlayer
import io.homeassistant.companion.android.common.util.PlaybackState
import io.homeassistant.companion.android.testing.unit.MainDispatcherJUnit5Extension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.unmockkAll
import io.mockk.verify
import java.net.URL
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

private const val CHIME = "chime"
private const val CAPTURE = "capture"

@OptIn(ExperimentalCoroutinesApi::class)
@ExtendWith(MainDispatcherJUnit5Extension::class)
class AssistViewModelTest {

    private val serverManager: ServerManager = mockk(relaxed = true)
    private val audioUrlPlayer: AudioUrlPlayer = mockk(relaxed = true)
    private val application: Application = mockk(relaxed = true)
    private val packageManager: PackageManager = mockk()
    private val audioManager: AudioManager = mockk()
    private val webSocketRepository: WebSocketRepository = mockk(relaxed = true)
    private val integrationRepository: IntegrationRepository = mockk(relaxed = true)
    private val chimeUseCase: AssistChimeUseCase = mockk(relaxed = true)
    private val wakeWordListeningUseCase = WakeWordListeningUseCase()

    private lateinit var viewModel: AssistViewModel

    @BeforeEach
    fun setUp() {
        every { application.packageManager } returns packageManager
        every { packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) } returns true
        every { application.getSystemService(AudioManager::class.java) } returns audioManager
        every { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) } returns emptyArray()

        coEvery { serverManager.isRegistered() } returns true
        coEvery { serverManager.webSocketRepository(any()) } returns webSocketRepository
        coEvery { serverManager.integrationRepository(any()) } returns integrationRepository
        coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } returns true
        coEvery { webSocketRepository.getConfig() } returns GetConfigResponse(
            latitude = 0.0,
            longitude = 0.0,
            elevation = 0.0,
            unitSystem = emptyMap(),
            locationName = "Test",
            timeZone = "UTC",
            components = listOf("assist_pipeline"),
            version = "2025.1.0",
        )
        coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns AssistPipelineResponse(
            id = "test-pipeline",
            name = "Test Pipeline",
            language = "en",
            conversationEngine = "conversation",
            conversationLanguage = "en",
            sttEngine = "stt",
            sttLanguage = "en",
            ttsEngine = "tts",
            ttsLanguage = "en",
            ttsVoice = null,
        )
        coEvery { webSocketRepository.getAssistPipelines() } returns AssistPipelineListResponse(
            pipelines = listOf(),
            preferredPipeline = "test-pipeline",
        )
        coEvery { integrationRepository.getLastUsedPipelineId() } returns null
        coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns false
        coEvery { integrationRepository.setLastUsedPipeline(any(), any()) } returns Unit
        coEvery { serverManager.getServer(any<Int>()) } returns mockk(relaxed = true)
        coEvery { serverManager.servers() } returns listOf()
    }

    private fun createViewModel(
        audioStrategy: AssistAudioStrategy = object : AssistAudioStrategy {
            override val audioData: Flow<ShortArray> = emptyFlow()

            override val wakeWordDetected: Flow<String> = emptyFlow()

            override fun requestFocus() {
                // No-op for testing
            }

            override fun abandonFocus() {
                // No-op for testing
            }
        },
        // Shares the scheduler of the main test dispatcher so runCurrent() also runs the audio coroutines.
        audioDispatcher: CoroutineDispatcher = StandardTestDispatcher(),
    ): AssistViewModel {
        return AssistViewModel(
            serverManager = serverManager,
            audioUrlPlayer = audioUrlPlayer,
            chimeUseCase = chimeUseCase,
            wakeWordListeningUseCase = wakeWordListeningUseCase,
            application = application,
            initialAudioStrategy = audioStrategy,
            audioDispatcher = audioDispatcher,
        )
    }

    private fun createAndInitialize(
        hasPermission: Boolean = false,
        startedWithWakeWord: Boolean = false,
        fromSystemAssistant: Boolean = false,
        audioStrategy: AssistAudioStrategy? = null,
    ): AssistViewModel {
        val vm = audioStrategy?.let { createViewModel(it) } ?: createViewModel()
        vm.initialize(
            hasPermission = hasPermission,
            serverId = null,
            pipelineId = null,
            startListening = null,
            launchTrigger = when {
                startedWithWakeWord -> AssistTrigger.WakeWord("Okay Nabu")
                fromSystemAssistant -> AssistTrigger.SystemAssistant
                else -> AssistTrigger.ScreenUi
            },
        )
        // The activity is shown right after it was created
        vm.onStart()
        vm.onResume()
        return vm
    }

    @AfterEach
    fun tearDown() {
        unmockkAll()
    }

    @Test
    fun `Given a screen without its own wake word listener when it is hidden then resume the background listener`() = runTest {
        viewModel = createAndInitialize()
        runCurrent()

        wakeWordListeningUseCase.commands.test {
            viewModel.onStop()

            assertEquals(WakeWordCommand.Resume, awaitItem())
        }
    }

    @Test
    fun `Given a screen with a wake word listener still stopping when it is hidden then the background listener waits for it`() = runTest {
        val listenerStopped = CompletableDeferred<Unit>()
        viewModel = createAndInitialize(audioStrategy = slowToStopStrategy(listenerStopped))
        runCurrent()

        wakeWordListeningUseCase.commands.test {
            viewModel.onStop()
            runCurrent()
            expectNoEvents()

            listenerStopped.complete(Unit)

            assertEquals(WakeWordCommand.Resume, awaitItem())
        }
    }

    @Test
    fun `Given a hidden screen with a wake word listener still stopping when it is shown again then the background listener is not resumed`() = runTest {
        val listenerStopped = CompletableDeferred<Unit>()
        viewModel = createAndInitialize(audioStrategy = slowToStopStrategy(listenerStopped))
        runCurrent()

        wakeWordListeningUseCase.commands.test {
            viewModel.onStop()
            runCurrent()
            viewModel.onStart()
            listenerStopped.complete(Unit)
            runCurrent()

            expectNoEvents()
        }
    }

    /** A strategy whose wake word listener only finishes stopping once [stopped] completes. */
    private fun slowToStopStrategy(stopped: CompletableDeferred<Unit>) = object : AssistAudioStrategy {
        override val audioData: Flow<ShortArray> = emptyFlow()

        override val wakeWordDetected: Flow<String> = flow {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { stopped.await() }
            }
        }

        override fun requestFocus() {
            // No-op for testing
        }

        override fun abandonFocus() {
            // No-op for testing
        }
    }

    @Test
    fun `Given Assist when it is destroyed then resume the background listener`() = runTest {
        viewModel = createAndInitialize()
        runCurrent()

        wakeWordListeningUseCase.commands.test {
            viewModel.onDestroy()

            assertEquals(WakeWordCommand.Resume, awaitItem())
        }
    }

    @Nested
    inner class InactivityTimerTest {

        private val pipelineEvents = MutableSharedFlow<AssistPipelineEvent>()

        /**
         * Sets up mocks for a voice pipeline backed by [pipelineEvents].
         *
         * Configures the audio recorder to start successfully and wires
         * [pipelineEvents] as the pipeline event source for voice input.
         */
        private fun setupVoicePipeline() {
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns pipelineEvents
        }

        /**
         * Sets up mocks for a voice pipeline that supports TTS playback.
         *
         * Extends [setupVoicePipeline] with connection state and [AudioUrlPlayer]
         * mocks so that emitting [AssistPipelineEventType.TTS_END] triggers audio
         * playback through [playbackStates].
         */
        private fun setupVoicePipelineWithTts(playbackStates: MutableSharedFlow<PlaybackState>) {
            setupVoicePipeline()

            val connectionStateProvider = mockk<ServerConnectionStateProvider>()
            coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
            every { connectionStateProvider.urlFlow(anyNullable()) } returns flowOf(
                UrlState.HasUrl(URL("http://test-ha.local")),
            )
            every { audioUrlPlayer.playAudio(any(), any(), any()) } returns playbackStates
        }

        /** Only the first run gets [pipelineEvents], the next one does not receive any event. */
        private fun setupVoicePipelineWithNextRun() {
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns pipelineEvents andThen MutableSharedFlow()
        }

        private fun TestScope.hideAndReopenWithWakeWord() {
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            runCurrent()
            viewModel.onStart() // Android starts a stopped activity before giving it the new intent
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            viewModel.onResume()
            runCurrent()
        }

        private suspend fun emitDuplicateWakeWord() {
            pipelineEvents.emit(
                AssistPipelineEvent(
                    AssistPipelineEventType.ERROR,
                    AssistPipelineError(code = "duplicate_wake_up_detected", message = null),
                ),
            )
        }

        private suspend fun emitSttEnd() {
            pipelineEvents.emit(
                AssistPipelineEvent(AssistPipelineEventType.STT_END, AssistPipelineSttEnd(AssistPipelineSttOutput(text = "Hi"))),
            )
        }

        private suspend fun emitChunk(chunk: String) {
            pipelineEvents.emit(
                AssistPipelineEvent(
                    AssistPipelineEventType.INTENT_PROGRESS,
                    AssistPipelineIntentProgress(AssistChatLogDelta(chunk)),
                ),
            )
        }

        private suspend fun emitIntentEnd() {
            pipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.INTENT_END,
                    data = AssistPipelineIntentEnd(
                        intentOutput = ConversationResponse(
                            response = ConversationSpeechResponse(
                                speech = ConversationSpeechPlainResponse(
                                    plain = mapOf("speech" to "Hello there"),
                                ),
                            ),
                            conversationId = "test-conv",
                        ),
                    ),
                ),
            )
        }

        private suspend fun emitTtsEnd() {
            pipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.TTS_END,
                    data = AssistPipelineTtsEnd(
                        ttsOutput = TtsOutputResponse(
                            mimeType = "audio/mpeg",
                            url = "/api/tts_proxy/test.mp3",
                        ),
                    ),
                ),
            )
        }

        @Test
        fun `Given started with wake word and voice inactive mode and non-placeholder message when CLOSE_INACTIVE elapses then shouldFinish is true`() = runTest {
            viewModel = createAndInitialize(startedWithWakeWord = true)
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE)
            runCurrent()

            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice inactive mode and non-placeholder message when less than CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given text input mode when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns AssistPipelineResponse(
                id = "test-pipeline",
                name = "Test Pipeline",
                language = "en",
                conversationEngine = "conversation",
                conversationLanguage = "en",
                sttEngine = null,
                sttLanguage = null,
                ttsEngine = null,
                ttsLanguage = null,
                ttsVoice = null,
            )
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given blocked input mode when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            coEvery { serverManager.isRegistered() } returns false
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice inactive mode when onPause is called then timer is cancelled`() = runTest {
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(1.seconds)
            runCurrent()

            viewModel.onPause()
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice inactive mode when onDestroy is called then timer is cancelled`() = runTest {
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(1.seconds)
            runCurrent()

            viewModel.onDestroy()
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice inactive mode when input mode changes to TEXT then timer is cancelled`() = runTest {
            viewModel = createAndInitialize()
            runCurrent()

            advanceTimeBy(1.seconds)
            runCurrent()

            viewModel.onChangeInput() // VOICE_INACTIVE -> TEXT
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given started with wake word and TEXT mode when switching back to VOICE_INACTIVE then timer restarts`() = runTest {
            viewModel = createAndInitialize(startedWithWakeWord = true)
            runCurrent()

            viewModel.onChangeInput() // VOICE_INACTIVE -> TEXT
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            viewModel.onChangeInput() // TEXT -> VOICE_INACTIVE
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice active mode when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            setupVoicePipeline()
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns flow { awaitCancellation() }

            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given started with wake word and voice active mode when recording stops and response arrives then timer fires and shouldFinish is true`() = runTest {
            setupVoicePipeline()

            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()

            // VM is now VOICE_ACTIVE. Stop recording to transition to VOICE_INACTIVE.
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            // Last message is still a placeholder, so the timer should not start yet.
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Pipeline emits a response, replacing the placeholder with a real message.
            emitIntentEnd()
            runCurrent()

            // Timer is now running. Verify it hasn't fired yet just before expiry.
            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Timer fires.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given a wake word turn running when the screen is hidden then its response is kept until the screen is shown again`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()

            viewModel.onPause()
            viewModel.onStop()
            runCurrent()
            emitIntentEnd()
            runCurrent()
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertEquals("Hello there", viewModel.conversation.last().message)
            assertFalse(viewModel.shouldFinish)

            viewModel.onStart()
            viewModel.onResume()
            advanceTimeBy(CLOSE_INACTIVE)
            runCurrent()

            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given a response arriving after the screen was paused when it is hidden then it is not closed`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()

            viewModel.onPause()
            runCurrent()
            emitIntentEnd() // Restarts the inactivity timer, the screen is not hidden yet
            runCurrent()
            viewModel.onStop()
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given a hidden session when a wake word shows it again then the wake word is sent with the request`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            runCurrent()

            viewModel.onStart()
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            viewModel.onResume()
            runCurrent()

            coVerify {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), "Okay Nabu")
            }
        }

        @Test
        fun `Given a wake word reported as duplicate while the screen was hidden when a new one shows it then it listens`() = runTest {
            setupVoicePipelineWithNextRun()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            emitDuplicateWakeWord()
            runCurrent()

            hideAndReopenWithWakeWord()

            assertFalse(viewModel.shouldFinish)
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a wake word reported as duplicate while the screen was hidden when the user returns to it then it stays open`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            emitDuplicateWakeWord()
            runCurrent()

            viewModel.onStart() // From the recent apps, without a new intent
            viewModel.onResume()
            runCurrent()

            assertFalse(viewModel.shouldFinish)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a wake word reported as duplicate while the screen was hidden when the user returns to it then it still closes once inactive`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            emitDuplicateWakeWord()
            runCurrent()

            viewModel.onStart()
            viewModel.onResume()
            advanceTimeBy(CLOSE_INACTIVE)
            runCurrent()

            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given Assist hidden before its wake word is confirmed when the user returns to it then it is shown`() = runTest {
            setupVoicePipeline()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()
            assertTrue(viewModel.pendingWakeWordConfirmation)

            viewModel.onPause()
            viewModel.onStop()
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()

            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a hidden session the user returned to when a wake word opens it again then it stays visible`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()

            viewModel.onPause() // Always called before a new intent
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a hidden session when a wake word reopens it then it is only shown once the server confirms the wake word`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            hideAndReopenWithWakeWord()
            assertTrue(viewModel.pendingWakeWordConfirmation)

            emitSttEnd()
            runCurrent()
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a hidden session when the wake word that reopens it is a duplicate then it closes without being shown`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            hideAndReopenWithWakeWord()

            emitDuplicateWakeWord()
            runCurrent()

            assertTrue(viewModel.shouldFinish)
            assertTrue(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a hidden session that cannot listen when a wake word reopens it then it is shown right away`() = runTest {
            val pipeline = checkNotNull(webSocketRepository.getAssistPipeline(null))
            coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns pipeline.copy(sttEngine = null)
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            hideAndReopenWithWakeWord()

            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a kept session when a wake word shows it across the lock screen then its conversation is not continued`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitIntentEnd() // The server gives the conversation its id
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            runCurrent()

            viewModel.onStart()
            viewModel.onNewIntent(
                clearConversation = true,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            viewModel.onResume()
            runCurrent()

            coVerify {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), null, "Okay Nabu")
            }
        }

        @Test
        fun `Given a kept session when a shortcut opens it for another server and pipeline then they replace the session`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            runCurrent()

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = 2,
                pipelineId = "other",
                startListening = true,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()

            coVerify {
                serverManager.webSocketRepository(2)
                webSocketRepository.getAssistPipeline("other")
            }
            assertEquals(2, viewModel.currentPipeline?.serverId)
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a session when one that cannot be set up replaces it then the previous pipeline is not shown`() = runTest {
            coEvery {
                integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any())
            } returns true andThen false
            viewModel = createAndInitialize()
            runCurrent()
            assertEquals("test-pipeline", viewModel.currentPipeline?.id)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = 2,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            assertNull(viewModel.currentPipeline)
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)
            assertNull(viewModel.currentPipeline)
        }

        @Test
        fun `Given a listening session when a shortcut that does not listen opens it then it stops listening`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = false,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)
        }

        @Test
        fun `Given a wake word launch hidden while Assist is loading when the microphone is used later then the wake word is not sent`() = runTest {
            setupVoicePipeline()
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                true
            }
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()
            loading.complete(Unit)
            runCurrent()

            viewModel.onStart()
            viewModel.onResume()
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            coVerify {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), null)
            }
        }

        @Test
        fun `Given a wake word launch when Assist cannot be set up then the screen does not wait for a confirmation`() = runTest {
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            coEvery { webSocketRepository.getConfig() } returns null
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given Assist still setting up without listening when a wake word intent arrives then it listens once ready`() = runTest {
            setupVoicePipeline()
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                true
            }
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = null,
                startListening = false,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            loading.complete(Unit)
            runCurrent()

            coVerify {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), "Okay Nabu")
            }
        }

        @Test
        fun `Given a response still streaming when a hidden wake word session is shown again then it is not closed until the response ends`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()
            pipelineEvents.emit(
                AssistPipelineEvent(AssistPipelineEventType.STT_END, AssistPipelineSttEnd(AssistPipelineSttOutput(text = "Hello"))),
            )
            pipelineEvents.emit(
                AssistPipelineEvent(
                    AssistPipelineEventType.INTENT_PROGRESS,
                    AssistPipelineIntentProgress(AssistChatLogDelta("Hello")),
                ),
            )
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()

            viewModel.onStart()
            viewModel.onResume()
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            emitIntentEnd()
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given Assist stuck setting up when a shortcut opens it for another server then it does not wait for the setup`() = runTest {
            setupVoicePipeline()
            // Only the first server never answers
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                awaitCancellation()
            } andThen true
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            assertNull(viewModel.inputMode)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = 2,
                pipelineId = "other",
                startListening = true,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()

            assertEquals(2, viewModel.currentPipeline?.serverId)
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            // The interrupted setup must not report its server as unsupported
            verify(exactly = 0) { application.getString(commonR.string.no_assist_support, *anyVararg()) }
        }

        @Test
        fun `Given a response still streaming when a shortcut replaces the session then the response does not reach the new conversation`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            pipelineEvents.emit(
                AssistPipelineEvent(AssistPipelineEventType.STT_END, AssistPipelineSttEnd(AssistPipelineSttOutput(text = "Hello"))),
            )
            pipelineEvents.emit(
                AssistPipelineEvent(
                    AssistPipelineEventType.INTENT_PROGRESS,
                    AssistPipelineIntentProgress(AssistChatLogDelta("First")),
                ),
            )
            runCurrent()
            assertEquals("First", viewModel.conversation.last().message)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = false,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()
            val replaced = viewModel.conversation.toList()
            pipelineEvents.emit(
                AssistPipelineEvent(
                    AssistPipelineEventType.INTENT_PROGRESS,
                    AssistPipelineIntentProgress(AssistChatLogDelta(" second")),
                ),
            )
            runCurrent()

            assertEquals(1, replaced.size)
            assertEquals(replaced, viewModel.conversation)
        }

        @Test
        fun `Given Assist that could not be set up when a wake word intent arrives then it is set up again and listens`() = runTest {
            setupVoicePipeline()
            coEvery {
                integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any())
            } returns false andThen true
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            coVerify {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), "Okay Nabu")
            }
        }

        @Test
        fun `Given a run still going when a shortcut replaces the session then its end does not stop the new recording`() = runTest {
            val newRunEvents = MutableSharedFlow<AssistPipelineEvent>()
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns pipelineEvents andThen newRunEvents
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = true,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            pipelineEvents.emit(AssistPipelineEvent(AssistPipelineEventType.RUN_END, null))
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a response still streaming when a wake word shows the hidden session again then it does not affect the new turn`() = runTest {
            setupVoicePipelineWithNextRun()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitSttEnd()
            emitChunk("First")
            hideAndReopenWithWakeWord()
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)

            emitChunk(" late")
            pipelineEvents.emit(AssistPipelineEvent(AssistPipelineEventType.RUN_END, null))
            runCurrent()

            assertEquals("First", viewModel.conversation.last().message)
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a run still going when a wake word shows the hidden session again then the new turn continues its conversation`() = runTest {
            setupVoicePipelineWithNextRun()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitIntentEnd() // The server gives the conversation its id

            hideAndReopenWithWakeWord()

            coVerify(exactly = 1) {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), "test-conv", "Okay Nabu")
            }
        }

        @Test
        fun `Given a turn without a response yet when a wake word starts a new one then nothing waits for that response`() = runTest {
            setupVoicePipelineWithNextRun()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitSttEnd()
            runCurrent()
            assertTrue(viewModel.conversation.last().isPlaceholder)

            hideAndReopenWithWakeWord()

            assertEquals("Hi", viewModel.conversation.last().message)
        }

        @Test
        fun `Given a pipeline still being selected when a shortcut replaces the session then the selection is dropped`() = runTest {
            setupVoicePipeline()
            val selection = CompletableDeferred<Unit>()
            val pipeline = checkNotNull(webSocketRepository.getAssistPipeline(null))
            coEvery { webSocketRepository.getAssistPipeline("slow") } coAnswers {
                selection.await()
                pipeline.copy(id = "slow")
            }
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            viewModel.changePipeline(serverId = 1, id = "slow")
            runCurrent()

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = 2,
                pipelineId = null,
                startListening = false,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()
            selection.complete(Unit)
            runCurrent()

            assertEquals("test-pipeline", viewModel.currentPipeline?.id)
            assertEquals(2, viewModel.currentPipeline?.serverId)
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)
        }

        @Test
        fun `Given a session on the active server when another server becomes active then the session stays on its server`() = runTest {
            setupVoicePipelineWithNextRun()
            coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns mockk(relaxed = true) {
                every { id } returns 1
            }
            coEvery { webSocketRepository.getAssistPipelines() } returns AssistPipelineListResponse(
                pipelines = listOf(checkNotNull(webSocketRepository.getAssistPipeline(null))),
                preferredPipeline = "test-pipeline",
            )
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = ServerManager.SERVER_ID_ACTIVE,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()

            coEvery { serverManager.getServer(ServerManager.SERVER_ID_ACTIVE) } returns mockk(relaxed = true) {
                every { id } returns 2
            }
            hideAndReopenWithWakeWord()

            assertEquals(1, viewModel.currentPipeline?.serverId)
            assertEquals(listOf(1), viewModel.pipelines.map { it.serverId })
            coVerify(exactly = 2) {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            }
            // The active server can change between two lookups, so it is never used directly
            coVerify(exactly = 0) {
                serverManager.webSocketRepository(ServerManager.SERVER_ID_ACTIVE)
                serverManager.integrationRepository(ServerManager.SERVER_ID_ACTIVE)
            }
        }

        @Test
        fun `Given a response arriving late when the conversation was cleared for the lock screen then it is not continued`() = runTest {
            coEvery {
                integrationRepository.getAssistResponse(any(), anyNullable(), anyNullable())
            } returns pipelineEvents andThen MutableSharedFlow()
            viewModel = createAndInitialize(hasPermission = false)
            runCurrent()
            viewModel.onPermissionResult(granted = false)
            viewModel.onTextInput("hello")
            runCurrent()

            viewModel.onPause() // Always called before a new intent
            // Without the permission the wake word does not listen, so no new run replaces the previous one
            viewModel.onNewIntent(
                clearConversation = true,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()
            emitIntentEnd() // The previous run would give the conversation its id
            runCurrent()
            viewModel.onTextInput("hello again")
            runCurrent()

            coVerify(exactly = 1) { integrationRepository.getAssistResponse("hello again", anyNullable(), null) }
            coVerify(exactly = 0) { integrationRepository.getAssistResponse(any(), anyNullable(), "test-conv") }
        }

        @Test
        fun `Given a wake word launch recording early when the pipeline cannot listen then the screen does not wait for a confirmation`() = runTest {
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns AssistPipelineResponse(
                id = "test-pipeline",
                name = "Test Pipeline",
                language = "en",
                conversationEngine = "conversation",
                conversationLanguage = "en",
                sttEngine = null,
                sttLanguage = null,
                ttsEngine = null,
                ttsLanguage = null,
                ttsVoice = null,
            )
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a wake word launch hidden while Assist is loading when it cannot be set up then the screen does not wait for a confirmation`() = runTest {
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                false
            }
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            viewModel.onStart()
            viewModel.onResume()
            runCurrent()
            assertTrue(viewModel.pendingWakeWordConfirmation)
            viewModel.onPause()
            viewModel.onStop()

            loading.complete(Unit)
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a session in text mode when a wake word intent arrives then it listens`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            viewModel.onChangeInput() // Switches to the keyboard
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a session in text mode without permission when the system assistant opens it then the keyboard is kept`() = runTest {
            viewModel = createAndInitialize(hasPermission = false)
            runCurrent()
            viewModel.onPermissionResult(granted = false)
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)

            viewModel.onPause() // Always called before a new intent
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.SystemAssistant,
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)
        }

        @Test
        fun `Given a session in text mode without permission when it is granted in the settings and the system assistant opens it then it listens`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = false)
            runCurrent()
            viewModel.onPermissionResult(granted = false)
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT, viewModel.inputMode)

            viewModel.onPause() // Always called before a new intent
            viewModel.updatePermission(granted = true)
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.SystemAssistant,
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given the permission denied when a shortcut asks to listen then the permission is requested again`() = runTest {
            var permissionRequests = 0
            viewModel = createAndInitialize(hasPermission = false)
            viewModel.setPermissionInfo(hasPermission = false) { permissionRequests++ }
            runCurrent()
            viewModel.onPermissionResult(granted = false)
            assertEquals(1, permissionRequests)

            viewModel.onPause() // Always called before a new intent
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = true,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            viewModel.setPermissionInfo(hasPermission = false) { permissionRequests++ } // Resumed
            runCurrent()

            assertEquals(2, permissionRequests)
        }

        @Test
        fun `Given screen UI session reused with a wake word intent when recording stops and response arrives then timer fires`() = runTest {
            setupVoicePipeline()

            // The session starts from the screen, so the inactivity timer is disabled.
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            // A new wake-word intent reaches the running (singleTask) activity, reclassifying the session.
            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            // Reusing the active session stops recording and moves to VOICE_INACTIVE, but the last
            // message is still a placeholder so the timer does not start yet.
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Pipeline emits a response, replacing the placeholder with a real message.
            emitIntentEnd()
            runCurrent()

            // The wake-word classification survived the reuse, so the timer now closes the dialog.
            advanceTimeBy(CLOSE_INACTIVE)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given a turn without a response yet when the microphone starts a new one then nothing waits for that response`() = runTest {
            setupVoicePipelineWithNextRun()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitSttEnd()
            runCurrent()
            assertTrue(viewModel.conversation.last().isPlaceholder)

            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            assertEquals("Hi", viewModel.conversation.last().message)
        }

        @Test
        fun `Given a streamed response when a chunk is empty then the next chunks are still added`() = runTest {
            setupVoicePipeline()
            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()
            emitSttEnd()
            listOf("Hello", "", " world").forEach { emitChunk(it) }
            runCurrent()

            assertEquals("Hello world", viewModel.conversation.last().message)
        }

        @Test
        fun `Given voice inactive mode with placeholder message when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            setupVoicePipeline()
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns flow { awaitCancellation() }

            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            // Stop recording: transitions to VOICE_INACTIVE while last message is still a placeholder
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given voice inactive mode and audio playing when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            val playbackStates = MutableSharedFlow<PlaybackState>()
            setupVoicePipelineWithTts(playbackStates)

            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            // Stop recording to transition to VOICE_INACTIVE
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            // Emit INTENT_END to replace placeholder with a real message
            emitIntentEnd()
            runCurrent()

            // Emit TTS_END which triggers audio playback
            emitTtsEnd()
            runCurrent()

            // Audio starts playing
            playbackStates.emit(PlaybackState.PLAYING)
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }

        @Test
        fun `Given streaming TTS when run starts with a pipeline timeout then playback uses that timeout`() = runTest {
            val playbackStates = MutableSharedFlow<PlaybackState>()
            setupVoicePipelineWithTts(playbackStates)

            viewModel = createAndInitialize(hasPermission = true)
            runCurrent()

            pipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.RUN_START,
                    data = AssistPipelineRunStart(
                        pipeline = "test-pipeline",
                        language = "en",
                        runnerData = AssistPipelineRunnerData(sttBinaryHandlerId = 42, timeout = 300.seconds),
                        ttsOutput = StreamTtsOutputResponse(
                            mimeType = "audio/mpeg",
                            url = "/api/tts_proxy/test.mp3",
                            streamResponse = true,
                        ),
                    ),
                ),
            )
            runCurrent()

            verify {
                audioUrlPlayer.playAudio(
                    "http://test-ha.local/api/tts_proxy/test.mp3",
                    true,
                    300.seconds,
                )
            }
        }

        @Test
        fun `Given started with wake word and voice inactive mode and audio playing when playback stops then timer starts`() = runTest {
            val playbackStates = MutableSharedFlow<PlaybackState>()
            setupVoicePipelineWithTts(playbackStates)

            viewModel = createAndInitialize(hasPermission = true, startedWithWakeWord = true)
            runCurrent()

            // Stop recording to transition to VOICE_INACTIVE
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi)
            runCurrent()

            // Emit INTENT_END to replace placeholder with a real message
            emitIntentEnd()
            runCurrent()

            // Emit TTS_END and start playback
            emitTtsEnd()
            runCurrent()
            playbackStates.emit(PlaybackState.PLAYING)
            runCurrent()

            // Timer should not fire while audio is playing
            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Audio playback finishes → triggers PlaybackFinished → restartInactivityTimer()
            playbackStates.emit(PlaybackState.STOP_PLAYING)
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE - 1.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given started with wake word and voice inactive mode when text input triggers a response then timer restarts`() = runTest {
            val textPipelineEvents = MutableSharedFlow<AssistPipelineEvent>()
            coEvery {
                integrationRepository.getAssistResponse(any(), anyNullable(), anyNullable())
            } returns textPipelineEvents

            viewModel = createAndInitialize(startedWithWakeWord = true)
            runCurrent()

            // Timer is running. Advance partway through.
            advanceTimeBy(CLOSE_INACTIVE - 5.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Send text input which starts a pipeline run
            viewModel.onTextInput("hello")
            runCurrent()

            // Emit a response message from the pipeline, which calls restartInactivityTimer()
            textPipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.INTENT_END,
                    data = AssistPipelineIntentEnd(
                        intentOutput = ConversationResponse(
                            response = ConversationSpeechResponse(
                                speech = ConversationSpeechPlainResponse(
                                    plain = mapOf("speech" to "Hello there"),
                                ),
                            ),
                            conversationId = "test-conv",
                        ),
                    ),
                ),
            )
            runCurrent()

            // Original CLOSE_INACTIVE has now elapsed since initialization, but timer was restarted
            advanceTimeBy(5.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Wait for the restarted timer to almost expire
            advanceTimeBy(CLOSE_INACTIVE - 6.seconds)
            runCurrent()
            assertFalse(viewModel.shouldFinish)

            // Now the restarted timer expires
            advanceTimeBy(1.seconds)
            runCurrent()
            assertTrue(viewModel.shouldFinish)
        }

        @Test
        fun `Given not a wake word session when CLOSE_INACTIVE elapses then shouldFinish is false`() = runTest {
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()

            advanceTimeBy(CLOSE_INACTIVE + 1.seconds)
            runCurrent()

            assertFalse(viewModel.shouldFinish)
        }
    }

    @Nested
    inner class MicrophoneDetectionTest {

        private fun givenNoMicrophoneFeature(vararg inputDeviceTypes: Int) {
            every { packageManager.hasSystemFeature(PackageManager.FEATURE_MICROPHONE) } returns false
            every { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS) } returns inputDeviceTypes
                .map { type -> mockk<AudioDeviceInfo> { every { this@mockk.type } returns type } }
                .toTypedArray()
        }

        private fun TestScope.launch(startedWithWakeWord: Boolean) {
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns MutableSharedFlow()
            viewModel = createAndInitialize(
                hasPermission = true,
                startedWithWakeWord = startedWithWakeWord,
                fromSystemAssistant = !startedWithWakeWord,
            )
            runCurrent()
        }

        @ParameterizedTest
        @ValueSource(
            ints = [
                AudioDeviceInfo.TYPE_BUILTIN_MIC,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            ],
        )
        fun `Given no microphone feature but a microphone input device when launched then it listens`(type: Int) = runTest {
            givenNoMicrophoneFeature(type)

            launch(startedWithWakeWord = false)

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @ParameterizedTest
        @ValueSource(ints = [AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_TV_TUNER])
        fun `Given no microphone feature and an input device that is not a microphone when launched then it is text only`(
            type: Int,
        ) = runTest {
            givenNoMicrophoneFeature(type)

            launch(startedWithWakeWord = false)

            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)
        }

        @Test
        fun `Given no microphone feature and no input device when launched by the wake word then it listens`() = runTest {
            givenNoMicrophoneFeature()

            launch(startedWithWakeWord = true)

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given no microphone feature and no input device when launched by the wake word then it records before the pipeline is known`() = runTest {
            givenNoMicrophoneFeature()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            // The setup does not go further than the early recording
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                awaitCancellation()
            }
            viewModel = createViewModel()
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            assertTrue(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given a text only session without a known microphone when the wake word launches it again then it listens`() = runTest {
            givenNoMicrophoneFeature()
            launch(startedWithWakeWord = false)
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a wake word launch without a known microphone when another pipeline is selected then it still listens`() = runTest {
            givenNoMicrophoneFeature()
            launch(startedWithWakeWord = true)

            viewModel.changePipeline(serverId = 1, id = "other")
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a text only session when a microphone is connected and the system assistant launches it again then it listens`() = runTest {
            givenNoMicrophoneFeature()
            launch(startedWithWakeWord = false)
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)
            givenNoMicrophoneFeature(AudioDeviceInfo.TYPE_USB_DEVICE)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.SystemAssistant,
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a text only session for a pipeline that cannot listen when the wake word launches it again then it stays text only`() = runTest {
            coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns AssistPipelineResponse(
                id = "test-pipeline",
                name = "Test Pipeline",
                language = "en",
                conversationEngine = "conversation",
                conversationLanguage = "en",
                sttEngine = null,
                sttLanguage = null,
                ttsEngine = null,
                ttsLanguage = null,
                ttsVoice = null,
            )
            launch(startedWithWakeWord = false)

            viewModel.onNewIntent(
                clearConversation = false,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)
        }
    }

    @Nested
    inner class ListeningChimeTest {

        /** Records the order of chimes and audio captures. */
        private val events = mutableListOf<String>()
        private val wakeWordDetected = MutableSharedFlow<String>()

        private val audioStrategy = object : AssistAudioStrategy {
            override val audioData: Flow<ShortArray> = flow {
                events += CAPTURE
                awaitCancellation()
            }

            override val wakeWordDetected: Flow<String> = this@ListeningChimeTest.wakeWordDetected

            override fun requestFocus() {
                // No-op for testing
            }

            override fun abandonFocus() {
                // No-op for testing
            }
        }

        /** Checks the permission only when the detection starts, like [WakeWordAssistAudioStrategy]. */
        private inner class PermissionCheckingStrategy : AssistAudioStrategy by audioStrategy {
            var isGranted = false
            var listenerStarts = 0

            override val wakeWordDetected: Flow<String> = flow {
                listenerStarts++
                if (isGranted) emitAll(this@ListeningChimeTest.wakeWordDetected) else awaitCancellation()
            }
        }

        @BeforeEach
        fun setUpChime() {
            coEvery { chimeUseCase.playListeningChimeIfEnabled() } coAnswers { events += CHIME }
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns MutableSharedFlow()
        }

        @Test
        fun `Given system assistant launch when listening starts then play the chime before capturing audio`() = runTest {
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = true, audioStrategy = audioStrategy)
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given listening when recording fails then stop listening and show an error from the main dispatcher`() = runTest {
            val failingStrategy = object : AssistAudioStrategy by audioStrategy {
                override val audioData: Flow<ShortArray> = flow { throw IllegalStateException("Microphone busy") }
            }
            // Its own scheduler, so the failure is reported before anything runs on the main dispatcher
            val audioScheduler = TestCoroutineScheduler()
            viewModel = createViewModel(failingStrategy, audioDispatcher = StandardTestDispatcher(audioScheduler))
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = null,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()

            audioScheduler.runCurrent()

            assertFalse(viewModel.conversation.any { it.isError })
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)

            runCurrent()

            assertTrue(viewModel.conversation.last().isError)
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_INACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given a wake word launch recording early when recording fails during its setup then the error is shown`() = runTest {
            val failingStrategy = object : AssistAudioStrategy by audioStrategy {
                override val audioData: Flow<ShortArray> = flow { throw IllegalStateException("Microphone busy") }
            }
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            // The setup does not go further than the early recording
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                awaitCancellation()
            }
            viewModel = createViewModel(failingStrategy)
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()

            assertTrue(viewModel.conversation.last().isError)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given screen UI launch when listening starts then do not play the chime`() = runTest {
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = false, audioStrategy = audioStrategy)
            runCurrent()

            assertEquals(listOf(CAPTURE), events)
        }

        @Test
        fun `Given system assistant session when the user taps the microphone to listen again then do not play the chime`() = runTest {
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = true, audioStrategy = audioStrategy)
            runCurrent()
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // Stops listening
            runCurrent()
            events.clear()

            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // Listens again
            runCurrent()

            assertEquals(listOf(CAPTURE), events)
        }

        @Test
        fun `Given screen UI session when the wake word is detected then play the chime before capturing audio`() = runTest {
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = false, audioStrategy = audioStrategy)
            runCurrent()
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // Stops listening
            runCurrent()
            events.clear()

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given Assist still loading when the wake word is detected then it listens once when ready`() = runTest {
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                true
            }
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = audioStrategy)
            runCurrent()

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()
            assertTrue(events.isEmpty())
            loading.complete(Unit)
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
            coVerify(exactly = 1) {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), "Okay Nabu")
            }
        }

        @Test
        fun `Given a text only pipeline when the wake word is detected then do not capture audio`() = runTest {
            val pipeline = checkNotNull(webSocketRepository.getAssistPipeline(null))
            coEvery { webSocketRepository.getAssistPipeline(anyNullable()) } returns pipeline.copy(sttEngine = null)
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = audioStrategy)
            runCurrent()

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertTrue(events.isEmpty())
            assertEquals(AssistViewModelBase.AssistInputMode.TEXT_ONLY, viewModel.inputMode)
        }

        @Test
        fun `Given Assist that could not be set up when the wake word is detected then it is set up again and listens`() = runTest {
            coEvery {
                integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any())
            } returns false andThen true
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = audioStrategy)
            runCurrent()
            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertEquals("test-pipeline", viewModel.currentPipeline?.id)
            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given the screen hidden when the wake word is detected then only listen once the screen is shown again`() = runTest {
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = false, audioStrategy = audioStrategy)
            runCurrent()
            viewModel.onPause() // Stops listening
            viewModel.onStop()
            runCurrent()
            events.clear()

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()
            assertTrue(events.isEmpty())

            viewModel.onStart()
            viewModel.onResume()
            runCurrent()
            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given the screen already shown when it is started again then its wake word listener keeps running`() = runTest {
            var listenerStarts = 0
            val countingStrategy = object : AssistAudioStrategy by audioStrategy {
                override val wakeWordDetected: Flow<String> = flow {
                    listenerStarts++
                    awaitCancellation()
                }
            }
            viewModel = createAndInitialize(audioStrategy = countingStrategy)
            runCurrent()

            viewModel.onStart() // A configuration change starts the screen again without stopping it
            viewModel.onResume()
            runCurrent()

            assertEquals(1, listenerStarts)
        }

        @Test
        fun `Given the screen hidden while Assist is loading when it is ready then do not capture audio`() = runTest {
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                true
            }
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = audioStrategy)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()

            loading.complete(Unit)
            runCurrent()

            assertTrue(events.isEmpty())
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_INACTIVE, viewModel.inputMode)
        }

        @Test
        fun `Given the screen hidden before listening ahead of the pipeline then do not capture audio`() = runTest {
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } coAnswers {
                loading.await()
                true
            }
            viewModel = createViewModel(audioStrategy)
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()

            loading.complete(Unit)
            runCurrent()

            assertTrue(events.isEmpty())
        }

        @Test
        fun `Given a wake word launch hidden while Assist is loading when it is ready then the screen does not wait for a confirmation`() = runTest {
            val loading = CompletableDeferred<Unit>()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                loading.await()
                true
            }
            viewModel = createViewModel(audioStrategy)
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.WakeWord("Okay Nabu"),
            )
            runCurrent()
            assertTrue(viewModel.pendingWakeWordConfirmation)
            viewModel.onPause()
            viewModel.onStop()

            loading.complete(Unit)
            runCurrent()

            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given Assist opened without permission when it is granted from the prompt then the wake word is detected`() = runTest {
            val permission = PermissionCheckingStrategy()
            viewModel = createAndInitialize(hasPermission = false, audioStrategy = permission)
            runCurrent()

            permission.isGranted = true
            viewModel.onPermissionResult(granted = true)
            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // Stops listening
            runCurrent()
            events.clear()
            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given Assist opened without permission when it is granted from the settings then the wake word is detected`() = runTest {
            val permission = PermissionCheckingStrategy()
            viewModel = createAndInitialize(hasPermission = false, audioStrategy = permission)
            runCurrent()

            permission.isGranted = true
            viewModel.setPermissionInfo(hasPermission = true) {}
            runCurrent()
            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given the screen hidden when the permission is granted then its wake word listener waits for the screen to be shown`() = runTest {
            val permission = PermissionCheckingStrategy()
            viewModel = createAndInitialize(hasPermission = false, audioStrategy = permission)
            runCurrent()
            viewModel.onPause()
            viewModel.onStop()

            permission.isGranted = true
            viewModel.onPermissionResult(granted = true)
            runCurrent()
            assertEquals(1, permission.listenerStarts)

            viewModel.onStart()
            viewModel.onResume()
            runCurrent()
            assertEquals(2, permission.listenerStarts)
        }

        @Test
        fun `Given Assist opened with permission when it is resumed then its wake word listener keeps running`() = runTest {
            val permission = PermissionCheckingStrategy().apply { isGranted = true }
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = permission)
            runCurrent()

            viewModel.setPermissionInfo(hasPermission = true) {}
            runCurrent()

            assertEquals(1, permission.listenerStarts)
        }

        @Test
        fun `Given Assist opened from the screen when the wake word is detected early in its setup then the screen stays visible`() = runTest {
            val loading = CompletableDeferred<Boolean>()
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } coAnswers { loading.await() }
            coEvery { integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any()) } coAnswers {
                awaitCancellation()
            }
            viewModel = createViewModel(audioStrategy)
            viewModel.initialize(
                hasPermission = true,
                serverId = null,
                pipelineId = AssistViewModelBase.PIPELINE_LAST_USED,
                startListening = null,
                launchTrigger = AssistTrigger.ScreenUi,
            )
            runCurrent()

            wakeWordDetected.emit("Okay Nabu")
            loading.complete(true)
            runCurrent()

            // Already listening while the setup is still running
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given the error of a failed setup shown when the wake word sets Assist up again then the screen stays visible`() = runTest {
            coEvery { integrationRepository.getLastUsedPipelineSttSupport() } returns true
            coEvery {
                integrationRepository.isHomeAssistantVersionAtLeast(any(), any(), any())
            } returns false coAndThen { awaitCancellation() }
            viewModel = createAndInitialize(hasPermission = true, audioStrategy = audioStrategy)
            runCurrent()
            assertEquals(AssistViewModelBase.AssistInputMode.BLOCKED, viewModel.inputMode)

            wakeWordDetected.emit("Okay Nabu")
            runCurrent()

            // Already listening while the new setup is still running
            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_ACTIVE, viewModel.inputMode)
            assertFalse(viewModel.pendingWakeWordConfirmation)
        }

        @Test
        fun `Given chime playing when listening stops then do not capture audio`() = runTest {
            coEvery { chimeUseCase.playListeningChimeIfEnabled() } coAnswers {
                events += CHIME
                awaitCancellation()
            }
            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = true, audioStrategy = audioStrategy)
            runCurrent()

            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // Stops listening while the chime is playing
            runCurrent()

            assertEquals(listOf(CHIME), events)
        }

        @Test
        fun `Given hands-free launch without permission when permission is granted then play the chime before capturing audio`() = runTest {
            viewModel = createAndInitialize(hasPermission = false, fromSystemAssistant = true, audioStrategy = audioStrategy)
            runCurrent()
            // Listening cannot start until the microphone permission is granted.
            assertTrue(events.isEmpty())

            viewModel.onPermissionResult(granted = true)
            runCurrent()

            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given hands-free launch without permission when the user taps the microphone and grants permission then do not play the chime`() = runTest {
            viewModel = createAndInitialize(hasPermission = false, fromSystemAssistant = true, audioStrategy = audioStrategy)
            runCurrent()
            // The hands-free request is still waiting on the permission prompt.
            assertTrue(events.isEmpty())

            viewModel.onMicrophoneInput(AssistTrigger.ScreenUi) // User taps the microphone, re-requesting permission.
            runCurrent()
            viewModel.onPermissionResult(granted = true)
            runCurrent()

            // The grant resumes the screen tap, not the hands-free launch, so no chime plays.
            assertEquals(listOf(CAPTURE), events)
        }

        @Test
        fun `Given screen UI session when the conversation continues then play the chime before capturing audio`() = runTest {
            finishTurnAskingToContinue()

            // The continued turn is hands-free, so it chimes even though the session started from the screen.
            assertEquals(listOf(CHIME, CAPTURE), events)
        }

        @Test
        fun `Given the screen hidden when the conversation continues then do not capture audio`() = runTest {
            finishTurnAskingToContinue(beforeResponse = {
                viewModel.onPause()
                viewModel.onStop()
            })

            assertTrue(events.isEmpty())
        }

        @Test
        fun `Given the conversation continuing after the screen was paused when it is hidden then stop capturing audio`() = runTest {
            finishTurnAskingToContinue(beforeResponse = { viewModel.onPause() })
            // Paused is not hidden yet, so the microphone was opened again
            assertEquals(listOf(CHIME, CAPTURE), events)

            viewModel.onStop()
            runCurrent()

            assertEquals(AssistViewModelBase.AssistInputMode.VOICE_INACTIVE, viewModel.inputMode)
        }

        /** Starts a screen UI voice turn, runs [beforeResponse], then ends the turn asking to continue. */
        private suspend fun TestScope.finishTurnAskingToContinue(beforeResponse: () -> Unit = {}) {
            val pipelineEvents = MutableSharedFlow<AssistPipelineEvent>()
            coEvery {
                webSocketRepository.runAssistPipelineForVoice(any(), any(), anyNullable(), anyNullable(), anyNullable())
            } returns pipelineEvents
            val connectionStateProvider = mockk<ServerConnectionStateProvider>()
            coEvery { serverManager.connectionStateProvider(any()) } returns connectionStateProvider
            every { connectionStateProvider.urlFlow(anyNullable()) } returns flowOf(
                UrlState.HasUrl(URL("http://test-ha.local")),
            )
            val playbackStates = MutableSharedFlow<PlaybackState>()
            every { audioUrlPlayer.playAudio(any(), any(), any()) } returns playbackStates

            viewModel = createAndInitialize(hasPermission = true, fromSystemAssistant = false, audioStrategy = audioStrategy)
            runCurrent()
            // Screen UI launch captures audio without a chime.
            assertEquals(listOf(CAPTURE), events)
            events.clear()
            beforeResponse()
            runCurrent()

            // The turn finishes asking to continue the conversation, which reopens the microphone hands-free.
            pipelineEvents.emit(AssistPipelineEvent(AssistPipelineEventType.STT_END, null))
            runCurrent()
            pipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.INTENT_END,
                    data = AssistPipelineIntentEnd(
                        intentOutput = ConversationResponse(
                            response = ConversationSpeechResponse(
                                speech = ConversationSpeechPlainResponse(plain = mapOf("speech" to "Anything else?")),
                            ),
                            conversationId = "test-conv",
                            continueConversation = true,
                        ),
                    ),
                ),
            )
            runCurrent()
            pipelineEvents.emit(
                AssistPipelineEvent(
                    type = AssistPipelineEventType.TTS_END,
                    data = AssistPipelineTtsEnd(
                        ttsOutput = TtsOutputResponse(mimeType = "audio/mpeg", url = "/api/tts_proxy/test.mp3"),
                    ),
                ),
            )
            runCurrent()
            playbackStates.emit(PlaybackState.PLAYING)
            playbackStates.emit(PlaybackState.STOP_PLAYING)
            runCurrent()
        }
    }
}
