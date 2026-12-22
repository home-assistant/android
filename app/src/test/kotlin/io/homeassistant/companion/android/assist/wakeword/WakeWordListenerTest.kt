package io.homeassistant.companion.android.assist.wakeword

import android.content.Context
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.common.util.VoiceRecordingException
import io.homeassistant.companion.android.microwakeword.MicroWakeWord
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.FileNotFoundException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordListenerTest {

    private lateinit var context: Context
    private lateinit var microWakeWord: MicroWakeWord
    private lateinit var voiceAudioRecorder: VoiceAudioRecorder
    private lateinit var audioFlow: MutableSharedFlow<ShortArray>

    private val testModelConfig = microWakeWordModelConfigs[0]

    @BeforeEach
    fun setup() {
        context = mockk(relaxed = true)
        microWakeWord = mockk(relaxed = true)
        audioFlow = MutableSharedFlow()
        voiceAudioRecorder = mockk {
            coEvery { audioData } returns audioFlow
        }
    }

    private fun createListener(
        onListenerReady: (MicroWakeWordModelConfig) -> Unit = {},
        onWakeWordDetected: (MicroWakeWordModelConfig) -> Unit = {},
        onListenerStopped: (WakeWordListenerStopReason) -> Unit = {},
    ): WakeWordListener {
        return WakeWordListener(
            context = context,
            voiceAudioRecorder = voiceAudioRecorder,
            onListenerReady = onListenerReady,
            onWakeWordDetected = onWakeWordDetected,
            onListenerStopped = onListenerStopped,
            microWakeWordFactory = { microWakeWord },
        )
    }

    @Nested
    inner class StartTests {

        @Test
        fun `Given start called then creates detector with model config`() = runTest {
            var factoryCalledWithModel: MicroWakeWordModelConfig? = null
            val listener = WakeWordListener(
                context = context,
                voiceAudioRecorder = voiceAudioRecorder,
                onWakeWordDetected = {},
                microWakeWordFactory = { model ->
                    factoryCalledWithModel = model
                    microWakeWord
                },
            )

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            assertEquals(testModelConfig, factoryCalledWithModel)
        }

        @Test
        fun `Given start called then invokes onListenerReady callback`() = runTest {
            var readyModel: MicroWakeWordModelConfig? = null
            val listener = createListener(
                onListenerReady = { readyModel = it },
            )

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            assertEquals(testModelConfig, readyModel)
        }

        @Test
        fun `Given already listening then start cancels previous and starts new`() = runTest {
            var factoryCallCount = 0
            val listener = WakeWordListener(
                context = context,
                voiceAudioRecorder = voiceAudioRecorder,
                onWakeWordDetected = {},
                microWakeWordFactory = {
                    factoryCallCount++
                    microWakeWord
                },
            )

            // First start
            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            assertEquals(1, factoryCallCount, "Factory should be called for first start")

            // Second start should cancel first and start new
            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            assertEquals(2, factoryCallCount, "Factory should be called again for second start")
        }

        @Test
        fun `Given already listening when started again then the previous detection is stopped before the new one is ready`() = runTest {
            val events = mutableListOf<String>()
            val listener = createListener(
                onListenerReady = { events += "ready" },
                onListenerStopped = { events += "stopped" },
            )
            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            // The new detection starts eagerly, so it would be ready first if the previous one was not awaited
            val eagerDispatcher = UnconfinedTestDispatcher(testScheduler)
            listener.start(backgroundScope + eagerDispatcher, testModelConfig, eagerDispatcher)

            assertEquals(listOf("ready", "stopped", "ready"), events)
        }

        @Test
        fun `Given listener not started then it is not listening`() = runTest {
            val listener = createListener()

            assertFalse(listener.isListening)
        }

        @Test
        fun `Given start called then it is listening until stop is called`() = runTest {
            val listener = createListener()

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()
            assertTrue(listener.isListening)

            listener.stop()
            runCurrent()
            assertFalse(listener.isListening)
        }

        @Test
        fun `Given recording fails once then it records again after the retry delay`() = runTest {
            var attempts = 0
            coEvery { voiceAudioRecorder.audioData } returns flow {
                if (attempts++ == 0) throw VoiceRecordingException("No microphone")
                emitAll(audioFlow)
            }
            val stopReasons = mutableListOf<WakeWordListenerStopReason>()
            val listener = createListener(onListenerStopped = { stopReasons += it })

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()
            assertEquals(1, attempts)

            advanceTimeBy(RECORDING_RETRY_DELAY)
            runCurrent()

            assertEquals(2, attempts)
            assertTrue(listener.isListening)
            assertTrue(stopReasons.isEmpty())
        }

        @Test
        fun `Given recording keeps failing then it stops after one retry and reports the failure`() = runTest {
            var attempts = 0
            coEvery { voiceAudioRecorder.audioData } returns flow {
                attempts++
                throw VoiceRecordingException("No microphone")
            }
            val stopReasons = mutableListOf<WakeWordListenerStopReason>()
            val listener = createListener(onListenerStopped = { stopReasons += it })

            listener.start(backgroundScope, testModelConfig, testScheduler)
            advanceTimeBy(RECORDING_RETRY_DELAY)
            runCurrent()

            assertEquals(2, attempts)
            assertFalse(listener.isListening)
            assertEquals(listOf<WakeWordListenerStopReason>(WakeWordListenerStopReason.RecordingFailed), stopReasons)
        }

        @Test
        fun `Given recording failed when stopped before the failure is reported then it reports stopped`() = runTest {
            val secondFailure = CompletableDeferred<Unit>()
            var attempts = 0
            coEvery { voiceAudioRecorder.audioData } returns flow {
                if (attempts++ > 0) secondFailure.await()
                throw VoiceRecordingException("No microphone")
            }
            val stopReasons = mutableListOf<WakeWordListenerStopReason>()
            val listener = createListener(onListenerStopped = { stopReasons += it })

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            advanceTimeBy(RECORDING_RETRY_DELAY)
            runCurrent()
            // The failure is handled on the detection dispatcher, the job completes later on its own dispatcher
            secondFailure.complete(Unit)
            listener.stop()
            runCurrent()

            assertEquals(2, attempts)
            assertEquals(listOf<WakeWordListenerStopReason>(WakeWordListenerStopReason.Stopped), stopReasons)
        }

        @Test
        fun `Given audio received after a retry then the next failure is retried too`() = runTest {
            var attempts = 0
            coEvery { voiceAudioRecorder.audioData } returns flow {
                when (attempts++) {
                    0 -> throw VoiceRecordingException("No microphone")

                    1 -> {
                        emit(ShortArray(WARM_UP_CHUNK_SAMPLES))
                        throw VoiceRecordingException("Read error")
                    }

                    else -> emitAll(audioFlow)
                }
            }
            val stopReasons = mutableListOf<WakeWordListenerStopReason>()
            val listener = createListener(onListenerStopped = { stopReasons += it })

            listener.start(backgroundScope, testModelConfig, testScheduler)
            advanceTimeBy(RECORDING_RETRY_DELAY * 2)
            runCurrent()

            assertEquals(3, attempts)
            assertTrue(listener.isListening)
            assertTrue(stopReasons.isEmpty())
        }

        @Test
        fun `Given the model file was removed when start then it stops listening without crashing`() = runTest {
            val stopReasons = mutableListOf<WakeWordListenerStopReason>()
            val listener = WakeWordListener(
                context = context,
                voiceAudioRecorder = voiceAudioRecorder,
                onWakeWordDetected = {},
                onListenerStopped = { stopReasons += it },
                microWakeWordFactory = { throw FileNotFoundException("model.tflite") },
            )

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()

            assertFalse(listener.isListening)
            assertEquals(listOf<WakeWordListenerStopReason>(WakeWordListenerStopReason.Stopped), stopReasons)
        }
    }

    @Nested
    inner class StopTests {

        @Test
        fun `Given listening when stop returns then onListenerStopped was invoked and the detector is closed`() = runTest {
            var stoppedCalled = false
            val listener = createListener(
                onListenerStopped = { stoppedCalled = true },
            )

            listener.start(backgroundScope, testModelConfig, testScheduler)
            runCurrent()
            listener.stop()

            assertTrue(stoppedCalled)
            verify { microWakeWord.close() }
        }

        @Test
        fun `Given a detection ending on its own when stop is called while its stop is reported then stop returns after the report`() = runTest {
            coEvery { voiceAudioRecorder.audioData } returns flow { throw VoiceRecordingException("No microphone") }
            val events = mutableListOf<String>()
            lateinit var listener: WakeWordListener
            listener = createListener(
                onListenerStopped = {
                    // The detection job is already completed at this point, only its report is still running
                    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                        listener.stop()
                        events += "stop returned"
                    }
                    events += "stop reported"
                },
            )

            listener.start(backgroundScope, testModelConfig, testScheduler)
            advanceTimeBy(RECORDING_RETRY_DELAY)
            runCurrent()

            assertEquals(listOf("stop reported", "stop returned"), events)
        }

        @Test
        fun `Given stop called when not listening then does nothing`() = runTest {
            var stoppedCalled = false
            val listener = createListener(
                onListenerStopped = { stoppedCalled = true },
            )

            listener.stop()

            assertFalse(stoppedCalled)
        }
    }

    @Nested
    inner class DetectionTests {

        @Test
        fun `Given wake word detected then invokes onWakeWordDetected callback`() = runTest {
            var detectedModel: MicroWakeWordModelConfig? = null
            val listener = createListener(
                onWakeWordDetected = { detectedModel = it },
            )

            every { microWakeWord.processAudio(any()) } returns true

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            audioFlow.emit(shortArrayOf(1, 2, 3))
            runCurrent()

            assertTrue(detectedModel === testModelConfig)
        }

        @Test
        fun `Given wake word detected then resets detector`() = runTest {
            val listener = createListener()

            every { microWakeWord.processAudio(any()) } returns true

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            audioFlow.emit(shortArrayOf(1, 2, 3))
            runCurrent()

            verify { microWakeWord.reset() }
        }

        @Test
        fun `Given no wake word detected then does not invoke callback`() = runTest {
            var detectedCalled = false
            val listener = createListener(
                onWakeWordDetected = { detectedCalled = true },
            )

            every { microWakeWord.processAudio(any()) } returns false

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            audioFlow.emit(shortArrayOf(1, 2, 3))
            runCurrent()

            assertFalse(detectedCalled)
        }
    }

    @Nested
    inner class CooldownTests {

        @Test
        fun `Given wake word detected then skips processing during cooldown period`() = runTest {
            var detectionCount = 0
            val listener = createListener(
                onWakeWordDetected = { detectionCount++ },
            )

            every { microWakeWord.processAudio(any()) } returns true

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            // First chunk triggers detection
            audioFlow.emit(shortArrayOf(1))
            runCurrent()
            assertEquals(1, detectionCount, "First chunk should trigger detection")

            // All chunks during cooldown should be skipped (processAudio not called again)
            repeat(POST_DETECTION_COOLDOWN_CHUNKS) {
                audioFlow.emit(shortArrayOf(1))
                runCurrent()
            }
            assertEquals(
                1,
                detectionCount,
                "No additional detections should occur during cooldown",
            )
            // processAudio called once for the initial detection, not during cooldown
            verify(exactly = 1) { microWakeWord.processAudio(any()) }
        }

        @Test
        fun `Given cooldown expired then resumes processing audio`() = runTest {
            var detectionCount = 0
            val listener = createListener(
                onWakeWordDetected = { detectionCount++ },
            )

            every { microWakeWord.processAudio(any()) } returns true

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            // First detection
            audioFlow.emit(shortArrayOf(1))
            runCurrent()
            assertEquals(1, detectionCount)

            // Exhaust cooldown
            repeat(POST_DETECTION_COOLDOWN_CHUNKS) {
                audioFlow.emit(shortArrayOf(1))
                runCurrent()
            }

            // Next chunk after cooldown should trigger detection again
            audioFlow.emit(shortArrayOf(1))
            runCurrent()
            assertEquals(2, detectionCount, "Detection should resume after cooldown expires")
        }

        @Test
        fun `Given cooldown active when no detection in audio then still skips processing`() = runTest {
            var detectionCount = 0
            var processAudioCallCount = 0
            val listener = createListener(
                onWakeWordDetected = { detectionCount++ },
            )

            every { microWakeWord.processAudio(any()) } answers {
                processAudioCallCount++
                true
            }

            listener.start(backgroundScope, testModelConfig, UnconfinedTestDispatcher(testScheduler))
            runCurrent()

            // Trigger first detection
            audioFlow.emit(shortArrayOf(1))
            runCurrent()
            assertEquals(1, processAudioCallCount, "processAudio called for first chunk")

            // Emit a few chunks during cooldown — processAudio should not be called
            for (i in 1..5) {
                audioFlow.emit(shortArrayOf(1))
                runCurrent()
            }
            assertEquals(
                1,
                processAudioCallCount,
                "processAudio should not be called during cooldown",
            )
        }
    }

    @Nested
    inner class ErrorHandlingTests {

        @Test
        fun `Given detector creation fails then throws`() = runTest {
            val expectedException = RuntimeException("Init failed")

            val listener = WakeWordListener(
                context = context,
                voiceAudioRecorder = voiceAudioRecorder,
                onWakeWordDetected = {},
                microWakeWordFactory = { throw expectedException },
            )

            try {
                listener.start(backgroundScope, testModelConfig)
            } catch (e: RuntimeException) {
                assertEquals(expectedException, e)
            }
        }
    }

    @Nested
    inner class WarmUpTests {

        @Test
        fun `Given an engine when warming it up then it processes low level noise and ignores the result`() = runTest {
            val processed = mutableListOf<ShortArray>()
            val engine = mockk<MicroWakeWord> {
                // The same buffer is reused between calls, so keep a copy of each one
                every { processAudio(any()) } answers {
                    processed += firstArg<ShortArray>().copyOf()
                    true
                }
            }

            engine.warmedUp()

            assertEquals(WARM_UP_CHUNKS, processed.size)
            assertTrue(processed.all { it.size == WARM_UP_CHUNK_SAMPLES })
            // Background noise only: far below the level of speech (a few thousand)
            assertTrue(processed.all { chunk -> chunk.all { kotlin.math.abs(it.toInt()) < 500 } })
            assertTrue(processed.any { chunk -> chunk.any { it.toInt() != 0 } })
            verify(exactly = 0) { engine.close() }
        }

        @Test
        fun `Given warm up is cancelled then the engine is closed`() = runTest {
            val engine = mockk<MicroWakeWord>(relaxed = true)
            lateinit var job: Job
            every { engine.processAudio(any()) } answers {
                job.cancel()
                false
            }

            job = launch { engine.warmedUp() }
            runCurrent()

            assertTrue(job.isCancelled)
            // Cancellation is noticed at the next chunk, long before the whole warm-up ran
            verify(atMost = 1) { engine.processAudio(any()) }
            verify(exactly = 1) { engine.close() }
        }
    }
}
