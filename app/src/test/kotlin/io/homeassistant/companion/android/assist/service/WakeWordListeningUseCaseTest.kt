package io.homeassistant.companion.android.assist.service

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WakeWordListeningUseCaseTest {

    private val useCase = WakeWordListeningUseCase()

    @Test
    fun `Given collector when commands sent then receive them in order`() = runTest {
        useCase.commands.test {
            useCase.resumeListening()
            useCase.stopListening()
            useCase.startListening()

            assertEquals(WakeWordCommand.Resume, awaitItem())
            assertEquals(WakeWordCommand.Stop, awaitItem())
            assertEquals(WakeWordCommand.Start, awaitItem())
        }
    }

    @Test
    fun `Given no collector when command sent then drop it`() = runTest {
        useCase.startListening()

        useCase.commands.test {
            expectNoEvents()
        }
    }

    @Test
    fun `Given collector when wake word detected then emit a detection`() = runTest {
        useCase.detections.test {
            useCase.notifyWakeWordDetected()

            awaitItem()
        }
    }

    @Test
    fun `Given no collector when wake word detected then drop it`() = runTest {
        useCase.notifyWakeWordDetected()

        useCase.detections.test {
            expectNoEvents()
        }
    }
}
