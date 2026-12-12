package io.homeassistant.companion.android.assist

import android.content.Context
import android.media.AudioManager
import app.cash.turbine.turbineScope
import io.homeassistant.companion.android.assist.service.WakeWordCommand
import io.homeassistant.companion.android.assist.service.WakeWordListeningUseCase
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerFactory
import io.homeassistant.companion.android.assist.wakeword.WakeWordListenerStopReason
import io.homeassistant.companion.android.common.assist.DefaultAssistAudioStrategy
import io.homeassistant.companion.android.common.util.VoiceAudioRecorder
import io.homeassistant.companion.android.settings.assist.AssistConfigManager
import io.homeassistant.companion.android.util.microWakeWordModelConfigs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class AssistAudioStrategyFactoryTest {

    private lateinit var voiceAudioRecorder: VoiceAudioRecorder
    private lateinit var wakeWordListenerFactory: WakeWordListenerFactory
    private lateinit var assistConfigManager: AssistConfigManager
    private val wakeWordListeningUseCase = WakeWordListeningUseCase()
    private lateinit var context: Context
    private lateinit var factory: AssistAudioStrategyFactory

    @BeforeEach
    fun setUp() {
        voiceAudioRecorder = mockk(relaxed = true)
        wakeWordListenerFactory = mockk(relaxed = true)
        assistConfigManager = mockk(relaxed = true) {
            coEvery { isWakeWordEnabled() } returns true
        }
        context = mockk(relaxed = true) {
            every { getSystemService(AudioManager::class.java) } returns mockk<AudioManager>()
        }
        factory = AssistAudioStrategyFactory(
            voiceAudioRecorder = voiceAudioRecorder,
            wakeWordListenerFactory = wakeWordListenerFactory,
            assistConfigManager = assistConfigManager,
            wakeWordListeningUseCase = wakeWordListeningUseCase,
        )
    }

    @Test
    fun `Given no wake word phrase When create called Then returns DefaultAssistAudioStrategy`() {
        val strategy = factory.create(context = context, wakeWordPhrase = null)

        assertInstanceOf(DefaultAssistAudioStrategy::class.java, strategy)
    }

    @Test
    fun `Given wake word phrase provided When create called Then returns WakeWordAssistAudioStrategy`() {
        val strategy = factory.create(context = context, wakeWordPhrase = "hey_jarvis")

        assertInstanceOf(WakeWordAssistAudioStrategy::class.java, strategy)
    }

    @Test
    fun `Given wake word strategy When its listener starts Then stop the background wake word listener`() = runTest {
        coEvery { assistConfigManager.getAvailableModels() } returns microWakeWordModelConfigs
        val strategy = factory.create(context = context, wakeWordPhrase = microWakeWordModelConfigs[0].wakeWord)

        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(this)
            // Collecting creates and starts the listener
            val detections = strategy.wakeWordDetected.testIn(this)

            assertEquals(WakeWordCommand.Stop, commands.awaitItem())
            commands.cancelAndConsumeRemainingEvents()
            detections.cancelAndConsumeRemainingEvents()
        }
    }

    @Test
    fun `Given wake word strategy When its listener stops Then resume the background wake word listener`() = runTest {
        val onListenerStopped = slot<(WakeWordListenerStopReason) -> Unit>()
        every { wakeWordListenerFactory.create(any(), any(), capture(onListenerStopped)) } returns mockk(relaxed = true)
        coEvery { assistConfigManager.getAvailableModels() } returns microWakeWordModelConfigs
        val strategy = factory.create(context = context, wakeWordPhrase = microWakeWordModelConfigs[0].wakeWord)

        turbineScope {
            val commands = wakeWordListeningUseCase.commands.testIn(this)
            // Collecting creates and starts the listener
            val detections = strategy.wakeWordDetected.testIn(this)

            assertEquals(WakeWordCommand.Stop, commands.awaitItem())
            onListenerStopped.captured(WakeWordListenerStopReason.Stopped)

            assertEquals(WakeWordCommand.Resume, commands.awaitItem())
            commands.cancelAndConsumeRemainingEvents()
            detections.cancelAndConsumeRemainingEvents()
        }
    }
}
