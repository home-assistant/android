package io.homeassistant.companion.android.assist.service

import app.cash.turbine.test
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WakeWordMediatorTest {

    private val mediator = WakeWordMediator()

    @Test
    fun `Given collector when commands sent then receive them in order`() = runTest {
        mediator.commands.test {
            mediator.resumeListening()
            mediator.stopListening()
            mediator.startListening()

            assertEquals(WakeWordCommand.Resume, awaitItem())
            assertEquals(WakeWordCommand.Stop, awaitItem())
            assertEquals(WakeWordCommand.Start, awaitItem())
        }
    }

    @Test
    fun `Given no collector when command sent then drop it`() = runTest {
        mediator.startListening()

        mediator.commands.test {
            expectNoEvents()
        }
    }

    @Test
    fun `Given collector when wake word detected then emit a detection`() = runTest {
        mediator.detections.test {
            mediator.notifyWakeWordDetected()

            awaitItem()
        }
    }

    @Test
    fun `Given no collector when wake word detected then drop it`() = runTest {
        mediator.notifyWakeWordDetected()

        mediator.detections.test {
            expectNoEvents()
        }
    }
}
