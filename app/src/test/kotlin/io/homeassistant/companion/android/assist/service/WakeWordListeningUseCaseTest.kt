package io.homeassistant.companion.android.assist.service

import app.cash.turbine.test
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class WakeWordListeningUseCaseTest {

    private val useCase = WakeWordListeningUseCase()

    @Test
    fun `Given collector when commands sent then receive them in order`() = runTest {
        useCase.commands.test {
            useCase.resumeListening()
            useCase.stopListening()
            useCase.startListening()

            assertEquals(WakeWordCommand.Resume(), awaitItem())
            assertTrue(awaitItem() is WakeWordCommand.Stop)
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
    fun `Given a listener when stopping and waiting then suspend until it has stopped`() = runTest {
        useCase.commands.test {
            val stop = launch { useCase.stopListeningAndWait() }
            val command = awaitItem() as WakeWordCommand.Stop
            runCurrent()
            assertFalse(stop.isCompleted)

            command.stopped.complete(Unit)
            runCurrent()

            assertTrue(stop.isCompleted)
            assertEquals(0, currentTime)
        }
    }

    @Test
    fun `Given nobody handling commands when stopping and waiting then stop waiting after the timeout`() = runTest {
        useCase.stopListeningAndWait()

        assertEquals(STOP_TIMEOUT.inWholeMilliseconds, currentTime)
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

    @Test
    fun `Given collector when Assist opens then emit monotonic session token`() = runTest {
        useCase.assistOpened.test {
            val first = useCase.notifyAssistOpened()
            assertEquals(first, awaitItem())

            val second = useCase.notifyAssistOpened()
            assertEquals(second, awaitItem())
            assertTrue(second > first)
        }
    }

    @Test
    fun `Given no collector when Assist opens then drop it`() = runTest {
        useCase.notifyAssistOpened()

        useCase.assistOpened.test {
            expectNoEvents()
        }
    }
}
