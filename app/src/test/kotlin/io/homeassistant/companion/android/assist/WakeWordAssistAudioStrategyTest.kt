package io.homeassistant.companion.android.assist

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import app.cash.turbine.test
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.MicroWakeWordModelConfig
import io.homeassistant.companion.android.assist.wakeword.WakeWordListener
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerStopReason
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import io.homeassistant.companion.android.settings.assist.DefaultAssistantManager
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordAssistAudioStrategyTest {

    private lateinit var voiceAudioRecorder: VoiceAudioRecorder
    private lateinit var wakeWordListenerFactory: WakeWordListenerFactory
    private lateinit var assistConfigManager: AssistConfigManager
    private lateinit var listener: WakeWordListener
    private val context: Context = mockk(relaxed = true) {
        every { getSystemService(AudioManager::class.java) } returns null
        every { checkPermission(Manifest.permission.RECORD_AUDIO, any(), any()) } returns
            PackageManager.PERMISSION_GRANTED
    }
    private val defaultAssistantManager: DefaultAssistantManager = mockk {
        every { isDefaultAssistant() } returns true
    }
    private val wakeWordListeningUseCase: WakeWordListeningUseCase = mockk(relaxUnitFun = true) {
        every { latestAssistSessionToken } returns 0L
    }
    private lateinit var strategy: WakeWordAssistAudioStrategy
    private lateinit var audioFlow: MutableSharedFlow<ShortArray>

    private val onWakeWordDetectedSlot = slot<(MicroWakeWordModelConfig) -> Unit>()
    private val onListenerStoppedSlot = slot<(WakeWordListenerStopReason) -> Unit>()

    private val availableModels = microWakeWordModelConfigs

    @BeforeEach
    fun setUp() {
        audioFlow = MutableSharedFlow()
        voiceAudioRecorder = mockk {
            coEvery { audioData } returns audioFlow
        }
        listener = mockk(relaxed = true)
        wakeWordListenerFactory = mockk {
            every {
                create(
                    onWakeWordDetected = capture(onWakeWordDetectedSlot),
                    onListenerReady = any(),
                    onListenerStopped = capture(onListenerStoppedSlot),
                )
            } returns listener
        }
        assistConfigManager = mockk {
            coEvery { isWakeWordEnabled() } returns true
            coEvery { getSelectedWakeWordModel() } returns null
        }

        strategy = WakeWordAssistAudioStrategy(
            context = context,
            voiceAudioRecorder = voiceAudioRecorder,
            wakeWordListenerFactory = wakeWordListenerFactory,
            assistConfigManager = assistConfigManager,
            defaultAssistantManager = defaultAssistantManager,
            wakeWordListeningUseCase = wakeWordListeningUseCase,
        )
    }

    @Test
    fun `Given recorder emitting audio When audioData collected Then emits ShortArray directly`() = runTest {
        val expected = shortArrayOf(1, 2, 3)

        val collected = mutableListOf<ShortArray>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            strategy.audioData.toList(collected)
        }

        audioFlow.emit(expected)
        job.cancel()

        assertTrue(collected.size == 1, "Expected exactly one emission")
        assertArrayEquals(expected, collected[0])
    }

    @Test
    fun `Given no audio manager When requestFocus called Then does not throw`() {
        // AudioFocusHelper with null audioManager is a safe no-op.
        // Full focus behavior is tested in AudioFocusHelperTest.
        strategy.requestFocus()
    }

    @Test
    fun `Given no audio manager When abandonFocus called Then does not throw`() {
        // AudioFocusHelper with null audioManager is a safe no-op.
        // Full focus behavior is tested in AudioFocusHelperTest.
        strategy.abandonFocus()
    }

    @Test
    fun `Given no model selected When wakeWordDetected collected Then listener starts with first available model`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels

        strategy.wakeWordDetected.test {
            coVerify { listener.start(coroutineScope = any(), modelConfig = availableModels[0]) }
        }
    }

    @Test
    fun `Given the selected model changed When wakeWordDetected collected again Then listener starts with the new model`() = runTest {
        coEvery { assistConfigManager.getSelectedWakeWordModel() } returns availableModels[0] andThen availableModels[1]

        strategy.wakeWordDetected.test {
            coVerify(exactly = 1) { listener.start(coroutineScope = any(), modelConfig = availableModels[0]) }
            cancelAndConsumeRemainingEvents()
        }
        strategy.wakeWordDetected.test {
            coVerify(exactly = 1) { listener.start(coroutineScope = any(), modelConfig = availableModels[1]) }
        }
    }

    @Test
    fun `Given no model available When wakeWordDetected collected Then listener does not start`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns emptyList()

        strategy.wakeWordDetected.test {
            expectNoEvents()
        }

        coVerify(exactly = 0) { listener.start(any(), any(), any()) }
    }

    @Test
    fun `Given listener running When wake word detected Then flow emits wake word phrase`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels

        strategy.wakeWordDetected.test {
            // Simulate the listener detecting a wake word
            onWakeWordDetectedSlot.captured.invoke(availableModels[0])
            val emittedPhrase = awaitItem()
            assertEquals(availableModels[0].wakeWord, emittedPhrase)
        }
    }

    @Test
    fun `Given a cancelled collection When wakeWordDetected collected again Then listener starts again and detections are emitted`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels
        strategy.wakeWordDetected.test {
            cancelAndConsumeRemainingEvents()
        }

        strategy.wakeWordDetected.test {
            onWakeWordDetectedSlot.captured.invoke(availableModels[0])

            assertEquals(availableModels[0].wakeWord, awaitItem())
        }
        coVerify(exactly = 2) { listener.start(any(), any(), any()) }
    }

    @Test
    fun `Given a wake word detected while nothing collects When wakeWordDetected collected again Then it is not emitted`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels
        strategy.wakeWordDetected.test {
            cancelAndConsumeRemainingEvents()
        }
        onWakeWordDetectedSlot.captured.invoke(availableModels[0])

        strategy.wakeWordDetected.test {
            expectNoEvents()
        }
    }

    @Test
    fun `Given wake word disabled When wakeWordDetected collected Then listener does not start`() = runTest {
        coEvery { assistConfigManager.isWakeWordEnabled() } returns false

        strategy.wakeWordDetected.test {
            expectNoEvents()
        }

        coVerify(exactly = 0) { listener.start(any(), any(), any()) }
    }

    @Test
    fun `Given the app is not the default assistant When wakeWordDetected collected Then nothing listens`() = runTest {
        every { defaultAssistantManager.isDefaultAssistant() } returns false

        assertDoesNotTakeOverFromBackgroundListener()
    }

    @Test
    fun `Given the microphone permission is missing When wakeWordDetected collected Then nothing listens`() = runTest {
        every { context.checkPermission(Manifest.permission.RECORD_AUDIO, any(), any()) } returns
            PackageManager.PERMISSION_DENIED

        assertDoesNotTakeOverFromBackgroundListener()
    }

    @Test
    fun `Given the microphone permission granted later When wakeWordDetected collected again Then listener starts`() = runTest {
        every { context.checkPermission(Manifest.permission.RECORD_AUDIO, any(), any()) } returns
            PackageManager.PERMISSION_DENIED andThen PackageManager.PERMISSION_GRANTED
        assertDoesNotTakeOverFromBackgroundListener()

        strategy.wakeWordDetected.test {
            coVerify(exactly = 1) { listener.start(any(), any(), any()) }
        }
    }

    @Test
    fun `Given a previous listener When wakeWordDetected collected Then the background listener is stopped between its stop and the new start`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels

        strategy.wakeWordDetected.test {
            coVerifyOrder {
                // Stopping first lets a previous collection resume the background listener before it is stopped
                listener.stop()
                wakeWordListeningUseCase.stopListeningAndWait()
                listener.start(any(), any(), any())
            }
        }
    }

    @Test
    fun `Given listener running When it stops Then the background listener is resumed`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels

        strategy.wakeWordDetected.test {
            verify(exactly = 0) { wakeWordListeningUseCase.resumeListening() }

            onListenerStoppedSlot.captured.invoke(WakeWordListenerStopReason.Stopped)

            verify(exactly = 1) { wakeWordListeningUseCase.resumeListening() }
        }
    }

    @Test
    fun `Given active Assist session token when listener stops then resumes with that session token`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels
        every { wakeWordListeningUseCase.latestAssistSessionToken } returns 42L

        strategy.wakeWordDetected.test {
            onListenerStoppedSlot.captured.invoke(WakeWordListenerStopReason.Stopped)

            verify(exactly = 1) { wakeWordListeningUseCase.resumeListening(sessionToken = 42L) }
        }
    }

    @Test
    fun `Given the background listener still stopping When wakeWordDetected collected Then listener waits for it`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels
        val backgroundStopped = CompletableDeferred<Unit>()
        coEvery { wakeWordListeningUseCase.stopListeningAndWait() } coAnswers { backgroundStopped.await() }

        strategy.wakeWordDetected.test {
            coVerify(exactly = 0) { listener.start(any(), any(), any()) }

            backgroundStopped.complete(Unit)

            coVerify(exactly = 1) { listener.start(any(), any(), any()) }
        }
    }

    private suspend fun assertDoesNotTakeOverFromBackgroundListener() {
        coEvery { assistConfigManager.getAvailableModels() } returns availableModels

        strategy.wakeWordDetected.test {
            expectNoEvents()
        }

        coVerify(exactly = 0) { wakeWordListeningUseCase.stopListeningAndWait() }
        coVerify(exactly = 0) { listener.start(any(), any(), any()) }
    }
}
