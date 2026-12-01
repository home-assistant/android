package io.homeassistant.companion.android.common.util

import android.media.AudioRecord
import app.cash.turbine.test
import app.cash.turbine.turbineScope
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceAudioRecorderTest {

    @Nested
    inner class `Audio recording lifecycle` {

        @Test
        fun `Given all collectors cancelled When WhileSubscribed stops Then recorder is stopped and released`() = runTest {
            val cleanupComplete = CompletableDeferred<Unit>()
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    // Simulate the blocking nature of a real AudioRecord.read() call.
                    // Without this, the mock returns instantly creating a tight
                    // non-suspending loop that prevents cancellation from propagating.
                    Thread.sleep(1)
                    val buffer = firstArg<ShortArray>()
                    shortArrayOf(42).copyInto(buffer)
                    1
                }
                every { release() } answers {
                    cleanupComplete.complete(Unit)
                }
            }
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
                sharingScope = backgroundScope,
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine1 = flow.testIn(this)
                val turbine2 = flow.testIn(this)

                // Both receive data — upstream is active
                turbine1.awaitItem()
                turbine2.awaitItem()

                // Cancel first collector — recorder should still be active
                turbine1.cancelAndConsumeRemainingEvents()
                verify(exactly = 0) { recorder.stop() }

                // Cancel second (last) collector — triggers WhileSubscribed cleanup
                turbine2.cancelAndConsumeRemainingEvents()
            }

            cleanupComplete.await()

            verify { recorder.stop() }
            verify { recorder.release() }
        }

        @Test
        fun `Given default sharing scope When last collector cancels Then recorder is stopped and released`() = runTest {
            val released = CompletableDeferred<Unit>()
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    Thread.sleep(1)
                    1
                }
                every { release() } answers { released.complete(Unit) }
            }
            // The default scope runs on the recorder dispatcher, like in production
            val voiceAudioRecorder = VoiceAudioRecorder(audioRecordFactory = { recorder })

            voiceAudioRecorder.audioData().test {
                awaitItem()
                cancelAndConsumeRemainingEvents()
            }

            released.await()
            verify { recorder.stop() }
        }

        @Test
        fun `Given uninitialized recorder When audioData collected Then fails`() = runTest {
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_UNINITIALIZED
            }

            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
                recorderDispatcher = testDispatcher,
                sharingScope = backgroundScope,
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine = flow.testIn(this)

                assertInstanceOf(VoiceRecordingException::class.java, turbine.awaitError())
            }

            verify { recorder.release() }
            verify(exactly = 0) { recorder.startRecording() }
        }

        @Test
        fun `Given 16kHz throws When factory catches and returns 44100Hz recorder Then emits downsampled chunks`() = runTest {
            val fallbackChunk = ShortArray(441) { 500 }
            var threwException = false

            // Simulate createVoiceAudioRecord: internally tries 16kHz which throws
            // IllegalArgumentException, catches it, and returns a 44.1kHz recorder
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = {
                    try {
                        throw IllegalArgumentException("16kHz not supported")
                    } catch (_: IllegalArgumentException) {
                        threwException = true
                    }
                    mockk<AudioRecord>(relaxed = true) {
                        every { state } returns AudioRecord.STATE_INITIALIZED
                        every { sampleRate } returns 44100
                        every { read(any<ShortArray>(), eq(0), any()) } answers {
                            Thread.sleep(1)
                            val buffer = firstArg<ShortArray>()
                            fallbackChunk.copyInto(
                                buffer,
                                endIndex = minOf(fallbackChunk.size, buffer.size),
                            )
                            minOf(fallbackChunk.size, buffer.size)
                        }
                    }
                },
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine = flow.testIn(this)

                val emitted = turbine.awaitItem()
                assertTrue(threwException)
                // 441 samples at 44.1kHz downsampled to 16kHz = 160 samples
                assertEquals(160, emitted.size)
                emitted.forEach { assertEquals(500.toShort(), it) }

                turbine.cancelAndConsumeRemainingEvents()
            }
        }

        @Test
        fun `Given recorder with read error When audioData collected Then fails`() = runTest {
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), any(), any()) } returns AudioRecord.ERROR
            }

            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
                recorderDispatcher = testDispatcher,
                sharingScope = backgroundScope,
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine = flow.testIn(this)

                assertInstanceOf(VoiceRecordingException::class.java, turbine.awaitError())
            }

            advanceUntilIdle()
            runCurrent()

            verify { recorder.stop() }
            verify { recorder.release() }
        }

        @Test
        fun `Given recorder When multiple chunks read Then emits each chunk`() = runTest {
            var callCount = 0
            val chunk1 = shortArrayOf(10, 20)
            val chunk2 = shortArrayOf(30, 40)

            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    val buffer = firstArg<ShortArray>()
                    when (callCount++) {
                        0 -> {
                            chunk1.copyInto(buffer)
                            chunk1.size
                        }

                        1 -> {
                            chunk2.copyInto(buffer)
                            chunk2.size
                        }

                        // The read loop never suspends: on the test dispatcher it has to end by itself
                        else -> AudioRecord.ERROR
                    }
                }
            }
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
                recorderDispatcher = StandardTestDispatcher(testScheduler),
                sharingScope = backgroundScope,
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine = flow.testIn(this)

                assertArrayEquals(chunk1, turbine.awaitItem())
                assertArrayEquals(chunk2, turbine.awaitItem())

                turbine.cancelAndConsumeRemainingEvents()
            }
        }
    }

    @Nested
    inner class `Recording failure` {

        @Test
        fun `Given failed recording When collecting again Then records with a new recorder`() = runTest {
            val chunk = shortArrayOf(7)
            val recorders = ArrayDeque(listOf(uninitializedAudioRecord(), createMockAudioRecordContinuous(chunk)))
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorders.removeFirst() },
                sharingScope = backgroundScope,
            )
            val flow = voiceAudioRecorder.audioData()

            flow.test { assertInstanceOf(VoiceRecordingException::class.java, awaitError()) }
            flow.test {
                assertArrayEquals(chunk, awaitItem())
                cancelAndConsumeRemainingEvents()
            }
        }
    }

    @Nested
    inner class `Shared flow behavior` {

        @Test
        fun `Given recorder When audioData called multiple times Then returns same flow instance`() = runTest {
            val recorder = createMockAudioRecordContinuous(shortArrayOf(1))
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
            )

            val flow1 = voiceAudioRecorder.audioData()
            val flow2 = voiceAudioRecorder.audioData()

            assertSame(flow1, flow2, "Multiple audioData() calls should return the same shared flow")
        }

        @Test
        fun `Given two collectors When both collect Then both receive same audio data`() = runTest {
            val data = shortArrayOf(42, 84)
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    // Simulate blocking read so both turbine subscribers have time
                    // to register with shareIn before the first emission
                    Thread.sleep(1)
                    val buffer = firstArg<ShortArray>()
                    data.copyInto(buffer)
                    data.size
                }
            }
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine1 = flow.testIn(this)
                val turbine2 = flow.testIn(this)

                assertArrayEquals(data, turbine1.awaitItem())
                assertArrayEquals(data, turbine2.awaitItem())

                turbine1.cancelAndConsumeRemainingEvents()
                turbine2.cancelAndConsumeRemainingEvents()
            }

            // Only one AudioRecord should have been created
            verify(exactly = 1) { recorder.startRecording() }
        }

        @Test
        fun `Given one collector stalled When audio keeps coming Then other collector keeps receiving`() = runTest {
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns VOICE_SAMPLE_RATE
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    // Simulate the blocking nature of a real AudioRecord.read() call
                    Thread.sleep(1)
                    val buffer = firstArg<ShortArray>()
                    shortArrayOf(42).copyInto(buffer)
                    1
                }
            }
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
                sharingScope = backgroundScope,
            )
            val flow = voiceAudioRecorder.audioData()

            // A collector that takes one chunk and then never consumes again
            val stalledCollectorStarted = CompletableDeferred<Unit>()
            val stalledCollector = backgroundScope.launch {
                flow.collect {
                    stalledCollectorStarted.complete(Unit)
                    awaitCancellation()
                }
            }

            turbineScope {
                val turbine = flow.testIn(this)
                stalledCollectorStarted.await()

                // Far more than the shared buffer can hold: the read loop must not have been blocked
                repeat(SHARED_BUFFER_CHUNKS * 3) {
                    turbine.awaitItem()
                }

                turbine.cancelAndConsumeRemainingEvents()
            }
            stalledCollector.cancel()
        }
    }

    @Nested
    inner class Downsampling {

        @Test
        fun `Given 44100Hz input When downsampled to 16000Hz Then output size is correct`() {
            val inputSize = 441 // 10ms at 44.1kHz
            val input = ShortArray(inputSize) { it.toShort() }

            val result = downsample(input, fromRate = 44100, toRate = 16000)

            // 441 * (16000 / 44100) = 160
            assertEquals(160, result.size)
        }

        @Test
        fun `Given constant signal When downsampled Then output preserves constant value`() {
            val input = ShortArray(441) { 1000 }

            val result = downsample(input, fromRate = 44100, toRate = 16000)

            result.forEach { sample ->
                assertEquals(1000.toShort(), sample)
            }
        }

        @Test
        fun `Given empty input When downsampled Then returns empty array`() {
            val result = downsample(shortArrayOf(), fromRate = 44100, toRate = 16000)

            assertEquals(0, result.size)
        }

        @Test
        fun `Given linear ramp When downsampled Then interpolates between samples`() {
            // Create a linear ramp from 0 to 440 over 441 samples (10ms at 44.1kHz)
            val input = ShortArray(441) { it.toShort() }

            val result = downsample(input, fromRate = 44100, toRate = 16000)

            // First sample should be 0 (maps to index 0 of input)
            assertEquals(0.toShort(), result[0])
            // Last sample should be close to the end of the ramp
            assertTrue(result.last() > 400)
        }

        @Test
        fun `Given recorder at fallback rate When audioData collected Then emits downsampled chunks`() = runTest {
            val fallbackChunk = ShortArray(441) { 1000 } // 10ms at 44.1kHz, constant signal
            val recorder = mockk<AudioRecord>(relaxed = true) {
                every { state } returns AudioRecord.STATE_INITIALIZED
                every { sampleRate } returns 44100
                every { read(any<ShortArray>(), eq(0), any()) } answers {
                    Thread.sleep(1)
                    val buffer = firstArg<ShortArray>()
                    fallbackChunk.copyInto(buffer, endIndex = minOf(fallbackChunk.size, buffer.size))
                    minOf(fallbackChunk.size, buffer.size)
                }
            }
            val voiceAudioRecorder = VoiceAudioRecorder(
                audioRecordFactory = { recorder },
            )

            val flow = voiceAudioRecorder.audioData()

            turbineScope {
                val turbine = flow.testIn(this)

                val emitted = turbine.awaitItem()
                // 441 samples at 44.1kHz downsampled to 16kHz should be ~160 samples
                assertEquals(160, emitted.size)
                // Constant signal should be preserved after downsampling
                emitted.forEach { assertEquals(1000.toShort(), it) }

                turbine.cancelAndConsumeRemainingEvents()
            }
        }
    }

    @Nested
    inner class `toAudioBytes conversion` {

        @Test
        fun `Given ShortArray When toAudioBytes called Then converts to little-endian ByteArray`() {
            // 0x0100 = 256 -> low byte = 0x00, high byte = 0x01
            val input = shortArrayOf(256)
            val result = input.toAudioBytes()

            assertEquals(2, result.size)
            assertEquals(0x00.toByte(), result[0]) // Low byte
            assertEquals(0x01.toByte(), result[1]) // High byte
        }

        @Test
        fun `Given ShortArray with negative values When toAudioBytes called Then converts correctly`() {
            // -1 as short = 0xFFFF -> low byte = 0xFF, high byte = 0xFF
            val input = shortArrayOf(-1)
            val result = input.toAudioBytes()

            assertEquals(2, result.size)
            assertEquals(0xFF.toByte(), result[0])
            assertEquals(0xFF.toByte(), result[1])
        }

        @Test
        fun `Given empty ShortArray When toAudioBytes called Then returns empty ByteArray`() {
            val result = shortArrayOf().toAudioBytes()
            assertEquals(0, result.size)
        }

        @Test
        fun `Given multiple samples When toAudioBytes called Then converts all correctly`() {
            // 0x0102 = 258 -> low = 0x02, high = 0x01
            // 0x0304 = 772 -> low = 0x04, high = 0x03
            val input = shortArrayOf(0x0102, 0x0304)
            val result = input.toAudioBytes()

            assertEquals(4, result.size)
            assertEquals(0x02.toByte(), result[0])
            assertEquals(0x01.toByte(), result[1])
            assertEquals(0x04.toByte(), result[2])
            assertEquals(0x03.toByte(), result[3])
        }
    }

    private fun uninitializedAudioRecord(): AudioRecord = mockk(relaxed = true) {
        every { state } returns AudioRecord.STATE_UNINITIALIZED
    }

    /**
     * Creates a mock [AudioRecord] that continuously returns [data] on every read.
     * Suitable for shared flow tests where the upstream must keep emitting.
     */
    private fun createMockAudioRecordContinuous(data: ShortArray): AudioRecord = mockk(relaxed = true) {
        every { state } returns AudioRecord.STATE_INITIALIZED
        every { sampleRate } returns VOICE_SAMPLE_RATE
        every { read(any<ShortArray>(), eq(0), any()) } answers {
            val buffer = firstArg<ShortArray>()
            data.copyInto(buffer)
            data.size
        }
    }
}
